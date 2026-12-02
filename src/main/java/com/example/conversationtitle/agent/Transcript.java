package com.example.conversationtitle.agent;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;

import java.util.List;

/**
 * Turns a list of chat messages into a plain-text transcript for the title
 * model, in the language the prompt will use (see {@link TitlePrompt}).
 *
 * <p>
 * Only user and assistant messages are kept (see {@link #isRenderable}), long
 * messages are cut, and only a bounded window is kept so the prompt stays
 * small no matter how long the conversation gets.
 */
public final class Transcript {

    private static final int HEAD_MESSAGES = 2;

    private Transcript() {
    }

    /** Whether there is anything between the user and the assistant to derive a title from. */
    public static boolean hasText(List<Message> messages) {
        return messages != null && messages.stream().anyMatch(Transcript::isRenderable);
    }

    /**
     * The prompt whose language matches the conversation.
     * @param latinMaxLength length budget for a Latin-script title, normally
     * twice {@code maxLength}: one Han character is about as wide as two Latin
     * characters
     */
    static TitlePrompt promptFor(List<Message> messages, int maxLength, int latinMaxLength) {
        return isChinese(messages) ? TitlePrompt.chinese(maxLength) : TitlePrompt.english(latinMaxLength);
    }

    static String render(List<Message> messages, int maxMessages, int maxCharsPerMessage, TitlePrompt prompt) {
        List<Message> renderable = messages == null ? List.of() : messages.stream().filter(Transcript::isRenderable).toList();
        if (renderable.isEmpty()) {
            return "";
        }

        StringBuilder out = new StringBuilder();
        out.append(prompt.beginMarker()).append('\n');

        int head = Math.min(HEAD_MESSAGES, maxMessages);
        String omittedMiddle = prompt.omittedMiddle();
        String omittedTail = prompt.omittedTail();
        if (renderable.size() <= maxMessages) {
            appendRange(out, renderable, 0, renderable.size(), maxCharsPerMessage, prompt);
        }
        else if (head == maxMessages) {
            appendRange(out, renderable, 0, head, maxCharsPerMessage, prompt);
            out.append(omittedTail.formatted(renderable.size() - maxMessages)).append('\n');
        }
        else {
            appendRange(out, renderable, 0, head, maxCharsPerMessage, prompt);
            out.append(omittedMiddle.formatted(renderable.size() - maxMessages)).append('\n');
            appendRange(out, renderable, renderable.size() - (maxMessages - head), renderable.size(), maxCharsPerMessage,
                    prompt);
        }

        out.append(prompt.endMarker());
        return out.toString();
    }

    /**
     * Only what the user and the assistant said carries a topic. System
     * prompts describe the assistant's persona and would bias the title toward
     * the agent's role; tool results are noise.
     */
    private static boolean isRenderable(Message message) {
        MessageType type = message == null ? null : message.getMessageType();
        return (type == MessageType.USER || type == MessageType.ASSISTANT) && message.getText() != null
                && !message.getText().isBlank();
    }

    /**
     * Chinese when the text holds at least as many Han characters as Latin
     * words. Chinese conversations are full of English technical terms, so
     * counting letters instead of words would classify them as English.
     */
    static boolean isChinese(List<Message> messages) {
        long hanCharacters = 0;
        long latinWords = 0;
        for (Message message : messages == null ? List.<Message>of() : messages) {
            if (message == null || message.getText() == null) {
                continue;
            }
            boolean insideWord = false;
            String text = message.getText();
            for (int i = 0; i < text.length(); ) {
                int codePoint = text.codePointAt(i);
                i += Character.charCount(codePoint);
                if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN) {
                    hanCharacters++;
                    insideWord = false;
                }
                else if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN) {
                    if (!insideWord) {
                        latinWords++;
                        insideWord = true;
                    }
                }
                else {
                    insideWord = false;
                }
            }
        }
        return hanCharacters > 0 && hanCharacters >= latinWords;
    }

    private static void appendRange(StringBuilder out, List<Message> messages, int from, int to, int maxChars,
            TitlePrompt prompt) {
        for (int i = from; i < to; i++) {
            Message message = messages.get(i);
            String label = message.getMessageType() == MessageType.USER ? prompt.userLabel() : prompt.assistantLabel();
            out.append(label).append(' ').append(flatten(message.getText(), maxChars)).append('\n');
        }
    }

    /** One message per line: newlines would blur the boundary between speakers. */
    private static String flatten(String text, int maxChars) {
        String flat = text.replaceAll("\\R+", " ").strip();
        if (flat.codePointCount(0, flat.length()) <= maxChars) {
            return flat;
        }
        int end = flat.offsetByCodePoints(0, maxChars);
        return flat.substring(0, end) + "…";
    }

}
