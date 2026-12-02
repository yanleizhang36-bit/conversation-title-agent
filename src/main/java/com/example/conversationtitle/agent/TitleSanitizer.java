package com.example.conversationtitle.agent;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.lang.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Normalizes what the title model returns into a clean single-line title, and
 * derives a deterministic fallback title when the model cannot be used.
 */
public final class TitleSanitizer {

    public static final String DEFAULT_TITLE = "新对话";

    /** Reasoning models sometimes inline their chain of thought in the content. */
    private static final Pattern THINKING_BLOCK = Pattern.compile("(?is)<think>.*?</think>");

    private static final Pattern UNCLOSSED_THINKING = Pattern.compile("(?is)<think>.*\\z");

    /** Bullets, heading marks and numbering: "- 标题", "## 标题", "1. 标题", "① 标题". */
    private static final Pattern LEADING_MARKERS = Pattern
            .compile("^(?:[#>•·]+\\s*|[-*]+\\s+|\\d+[.、)）]\\s*|[(（]\\d+[)）]\\s*|[①-⑳]\\s*)");

    /** The model was told to answer with the title only; some prefix a label anyway. */
    private static final Pattern LABEL_PREFIX = Pattern
            .compile("(?i)^(?:对话标题|标题|主题|title|topic)\\s*(?:是|为)?\\s*[:：]\\s*");

    /** A lead-in line such as "好的，标题如下：" or "Title:" when the title follows on the next line. */
    private static final Pattern LEAD_IN_LINE = Pattern.compile("(?i).*[:：]\\s*");

    private static final Pattern ONLY_PUNCTUATION_OR_SYMBOLS = Pattern.compile("^[\\p{P}\\p{S}\\s]*$");

    private static final Pattern WHITESPACE = Pattern.compile("[\\s\\u00A0\\u3000]+");

    private static final String TRAILING_PUNCTUATION = "。．.；;，,、…·:：";

    /** Characters that join two clauses in Chinese: a cut just before one leaves both clauses whole. */
    private static final String CJK_CLAUSE_JOINERS = "与和及或";

    /** English words that only point at what follows, so they must go when a cut removes what follows. */
    private static final Set<String> DANGLING_ENGLISH_WORDS = Set.of("a", "an", "and", "at", "by", "for", "from", "in",
            "of", "on", "or", "the", "to", "using", "via", "vs", "versus", "with");

    private static final Map<Character, Character> BRACKETS = Map.of('(', ')', '[', ']', '（', '）', '【', '】', '「',
            '」', '《', '》');

    private static final Map<Character, Character> CLOSERS = Map.ofEntries(Map.entry('“', '”'),
            Map.entry('‘', '’'), Map.entry('「', '」'), Map.entry('『', '』'), Map.entry('《', '》'),
            Map.entry('〈', '〉'), Map.entry('"', '"'), Map.entry('\'', '\''), Map.entry('(', ')'),
            Map.entry('（', '）'), Map.entry('[', ']'), Map.entry('【', '】'));

    private TitleSanitizer() {
    }

    /**
     * @return the cleaned title, or an empty string when the model output
     * contains nothing usable
     */
    public static String clean(@Nullable String raw, int maxLength) {
        if (raw == null) {
            return "";
        }
        String withoutThinking = UNCLOSSED_THINKING.matcher(THINKING_BLOCK.matcher(raw).replaceAll(" "))
                .replaceFirst(" ");

        String title = titleLine(withoutThinking);
        // Markdown emphasis and inline code are formatting, not part of the title.
        title = title.replace("**", "").replace("__", "").replace("`", "");

        for (int pass = 0; pass < 5; pass++) {
            String before = title;
            title = LABEL_PREFIX.matcher(title).replaceFirst("");
            title = LEADING_MARKERS.matcher(title).replaceFirst("");
            title = stripTrailingPunctuation(title);
            title = stripWrappingPair(title);
            title = title.strip();
            if (title.equals(before)) {
                break;
            }
        }
        title = WHITESPACE.matcher(title).replaceAll(" ").strip();
        return truncate(title, maxLength);
    }

    /**
     * Title used when the model fails: the first line of the first user
     * message, cut to length. Deterministic, so the same conversation always
     * gets the same fallback.
     */
    public static String fallback(List<Message> messages, int maxLength) {
        String firstLine = messages.stream()
                .filter(message -> message != null && message.getMessageType() == MessageType.USER)
                .map(Message::getText).filter(Objects::nonNull).map(TitleSanitizer::firstLine)
                .filter(line -> !line.isEmpty()).findFirst().orElse("");
        String title = truncate(stripTrailingPunctuation(WHITESPACE.matcher(firstLine).replaceAll(" ")).strip(),
                maxLength);
        return title.isEmpty() ? DEFAULT_TITLE : title;
    }

    /** A title made only of punctuation or symbols (e.g. the model answered "-") is not a title. */
    public static boolean isMeaningful(String title) {
        return !ONLY_PUNCTUATION_OR_SYMBOLS.matcher(title).matches();
    }

    /** The first non-blank line, unless it is just a lead-in and the title follows below. */
    private static String titleLine(String text) {
        List<String> lines = new ArrayList<>();
        for (String line : text.split("\\R")) {
            if (!line.isBlank()) {
                lines.add(line.strip());
            }
        }
        if (lines.isEmpty()) {
            return "";
        }
        if (lines.size() > 1 && LEAD_IN_LINE.matcher(lines.get(0)).matches()) {
            return lines.get(1);
        }
        return lines.get(0);
    }

    private static String firstLine(String text) {
        for (String line : text.split("\\R")) {
            String stripped = line.strip();
            if (!stripped.isEmpty()) {
                return stripped;
            }
        }
        return "";
    }

    private static String stripTrailingPunctuation(String title) {
        String result = title.strip();
        while (!result.isEmpty()) {
            int last = result.codePointBefore(result.length());
            if (TRAILING_PUNCTUATION.indexOf(last) < 0) {
                break;
            }
            result = result.substring(0, result.length() - Character.charCount(last)).strip();
        }
        return result;
    }

    /** Removes quotes or brackets that wrap the whole title: “标题” → 标题. */
    private static String stripWrappingPair(String title) {
        if (title.codePointCount(0, title.length()) < 2) {
            return title;
        }
        char opener = title.charAt(0);
        Character closer = CLOSERS.get(opener);
        if (closer == null || title.charAt(title.length() - 1) != closer) {
            return title;
        }
        String inner = title.substring(1, title.length() - 1);
        // A symmetric quote in the middle means the pair is unbalanced: leave it.
        if (opener == closer && inner.indexOf(opener) >= 0) {
            return title;
        }
        return inner;
    }

    /**
     * Cuts an over-long title at a place where it still reads as a phrase: at
     * a word or clause boundary where possible, and never with a dangling
     * connector, preposition or unclosed bracket at the end.
     */
    static String truncate(String title, int maxLength) {
        int count = title.codePointCount(0, title.length());
        if (count <= maxLength) {
            return title;
        }
        int end = title.offsetByCodePoints(0, maxLength);
        String cut = title.substring(0, end);

        // Cutting through a Latin word, i.e. the cut has a word character on
        // both sides: back up to the space before that word.
        int lastSpace = cut.lastIndexOf(' ');
        if (splitsLatinWord(title, end) && lastSpace > end / 2) {
            cut = cut.substring(0, lastSpace);
        }
        // In the middle of a Chinese clause: back up to the joiner before it,
        // but only in the latter half, so that joiners inside words survive.
        int joiner = lastIndexOfAny(cut, CJK_CLAUSE_JOINERS);
        if (joiner >= cut.length() / 2) {
            cut = cut.substring(0, joiner);
        }
        return stripDanglingTail(cut);
    }

    static boolean containsHan(@Nullable String text) {
        if (text == null) {
            return false;
        }
        return text.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN);
    }

    /** Removes, until nothing changes, what a cut leaves hanging at the end. */
    private static String stripDanglingTail(String cut) {
        String result = cut;
        while (true) {
            String before = result;
            result = stripTrailingPunctuation(result);
            result = dropUnclosedBracket(result);
            result = dropDanglingWord(result);
            if (result.equals(before)) {
                return result;
            }
        }
    }

    /** "OOM kill (exit" becomes "OOM kill": the bracket's content was cut off. */
    private static String dropUnclosedBracket(String title) {
        int cutAt = -1;
        for (char opener : BRACKETS.keySet()) {
            int opened = title.lastIndexOf(opener);
            if (opened > cutAt && title.indexOf(BRACKETS.get(opener), opened) < 0) {
                cutAt = opened;
            }
        }
        return cutAt < 0 ? title : title.substring(0, cutAt);
    }

    /** "scaling and" becomes "scaling"; "排查 400 与" becomes "排查 400". */
    private static String dropDanglingWord(String title) {
        if (title.isEmpty()) {
            return title;
        }
        int last = title.codePointBefore(title.length());
        // "的" only ever points at what follows it, like the joiners do.
        if (CJK_CLAUSE_JOINERS.indexOf(last) >= 0 || last == '的') {
            return title.substring(0, title.length() - Character.charCount(last));
        }
        int wordStart = title.lastIndexOf(' ') + 1;
        if (wordStart > 0 && DANGLING_ENGLISH_WORDS.contains(title.substring(wordStart).toLowerCase(Locale.ROOT))) {
            return title.substring(0, wordStart);
        }
        return title;
    }

    private static boolean splitsLatinWord(String title, int cutIndex) {
        return cutIndex < title.length() && isLatinWordChar(title.codePointBefore(cutIndex))
                && isLatinWordChar(title.codePointAt(cutIndex));
    }

    private static int lastIndexOfAny(String text, String characters) {
        int found = -1;
        for (int i = 0; i < characters.length(); i++) {
            found = Math.max(found, text.lastIndexOf(characters.charAt(i)));
        }
        return found;
    }

    private static boolean isLatinWordChar(int codePoint) {
        return (codePoint >= 'a' && codePoint <= 'z') || (codePoint >= 'A' && codePoint <= 'Z')
                || (codePoint >= '0' && codePoint <= '9');
    }

}
