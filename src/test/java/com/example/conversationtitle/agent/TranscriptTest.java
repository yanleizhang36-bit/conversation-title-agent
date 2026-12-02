package com.example.conversationtitle.agent;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TranscriptTest {

    private static final int MAX_CHARS = 600;

    private static final TitlePrompt ZH = TitlePrompt.chinese(24);

    private static final TitlePrompt EN = TitlePrompt.english(48);

    @Test
    void labelsEachSpeakerAndKeepsOneMessagePerLine() {
        String transcript = Transcript.render(
                List.of(new UserMessage("第一行\n\n第二行"), new AssistantMessage("回答")), 20, MAX_CHARS, ZH);

        assertThat(transcript).isEqualTo("""
                === 对话记录开始 ===
                [用户] 第一行 第二行
                [助手] 回答
                === 对话记录结束 ===""");
    }

    @Test
    void skipsToolResultsSystemPromptsAndMessagesWithoutText() {
        ToolResponseMessage toolResult = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse("call-1", "web_fetch", "{\"ok\":true}")))
                .build();

        String transcript = Transcript.render(
                List.of(toolResult, new SystemMessage("你是投资研究助手"), new UserMessage("   "), new AssistantMessage("你好")),
                20, MAX_CHARS, ZH);

        assertThat(transcript).isEqualTo("""
                === 对话记录开始 ===
                [助手] 你好
                === 对话记录结束 ===""");
    }

    @Test
    void aConversationWithOnlyASystemPromptHasNothingToRender() {
        assertThat(Transcript.render(List.of(new SystemMessage("你是投资研究助手")), 20, MAX_CHARS, ZH)).isEmpty();
    }

    @Test
    void returnsEmptyWhenThereIsNothingToRender() {
        ToolResponseMessage toolResult = ToolResponseMessage.builder()
                .responses(List.of(new ToolResponseMessage.ToolResponse("call-1", "web_fetch", "{}"))).build();

        assertThat(Transcript.render(null, 20, MAX_CHARS, ZH)).isEmpty();
        assertThat(Transcript.render(List.of(), 20, MAX_CHARS, ZH)).isEmpty();
        assertThat(Transcript.render(List.of(toolResult, new UserMessage(" ")), 20, MAX_CHARS, ZH)).isEmpty();
    }

    @Test
    void cutsLongMessages() {
        String line = "很".repeat(700);
        String transcript = Transcript.render(List.of(new UserMessage(line)), 20, MAX_CHARS, ZH);

        String rendered = transcript.lines().filter(l -> l.startsWith("[用户]")).findFirst().orElseThrow();
        assertThat(rendered).startsWith("[用户] " + "很".repeat(600) + "…").doesNotContain("很".repeat(601));
    }

    @Test
    void keepsTheOpeningAndTheMostRecentMessages() {
        String transcript = Transcript.render(conversation(30), 20, MAX_CHARS, ZH);

        assertThat(transcript).containsSubsequence("[用户] m1", "[用户] m2", "…（中间省略 10 条消息）…", "[用户] m13",
                "[用户] m30");
        assertThat(transcript).doesNotContain("m3\n").doesNotContain("[用户] m12").doesNotContain("m31");
        assertThat(transcript.lines().filter(l -> l.startsWith("[用户]")).count()).isEqualTo(20);
    }

    @Test
    void aTinyWindowKeepsOnlyTheOpening() {
        String transcript = Transcript.render(conversation(30), 2, MAX_CHARS, ZH);

        assertThat(transcript).containsSubsequence("[用户] m1", "[用户] m2", "…（后续省略 28 条消息）…")
                .doesNotContain("m3\n");
    }

    @Test
    void aShortConversationIsRenderedInFull() {
        String transcript = Transcript.render(conversation(3), 20, MAX_CHARS, ZH);

        assertThat(transcript).isEqualTo("""
                === 对话记录开始 ===
                [用户] m1
                [用户] m2
                [用户] m3
                === 对话记录结束 ===""");
    }

    @Test
    void truncatesByCodePoints() {
        String transcript = Transcript.render(List.of(new UserMessage("🚀".repeat(10))), 20, 5, ZH);

        assertThat(transcript).contains("[用户] " + "🚀".repeat(5) + "…");
    }

    // ----- language choice -----

    @Test
    void hasTextOnlyForUserOrAssistantMessagesWithContent() {
        assertThat(Transcript.hasText(null)).isFalse();
        assertThat(Transcript.hasText(List.of())).isFalse();
        assertThat(Transcript.hasText(List.of(new SystemMessage("系统设定")))).isFalse();
        assertThat(Transcript.hasText(List.of(new UserMessage("  ")))).isFalse();
        assertThat(Transcript.hasText(List.of(new UserMessage("你好")))).isTrue();
    }

    @Test
    void aChineseConversationGetsTheChinesePrompt() {
        TitlePrompt prompt = Transcript.promptFor(List.of(new UserMessage("你好"), new AssistantMessage("你好！")), 24, 48);

        assertThat(prompt.userLabel()).isEqualTo("[用户]");
        assertThat(prompt.systemPrompt()).contains("不超过 24 个字符");
    }

    @Test
    void anEnglishConversationGetsTheEnglishPromptAndTwiceTheLength() {
        List<Message> conversation = List.of(new UserMessage("How do I paginate a REST API?"),
                new AssistantMessage("Use Pageable."));

        TitlePrompt prompt = Transcript.promptFor(conversation, 24, 48);
        String transcript = Transcript.render(conversation, 20, MAX_CHARS, prompt);

        assertThat(prompt.userLabel()).isEqualTo("[User]");
        assertThat(prompt.systemPrompt()).contains("At most 48 characters");
        assertThat(prompt.ask()).isEqualTo("Write a title for this conversation.");
        assertThat(transcript).isEqualTo("""
                === TRANSCRIPT START ===
                [User] How do I paginate a REST API?
                [Assistant] Use Pageable.
                === TRANSCRIPT END ===""");
    }

    @Test
    void theOmittedMessageMarkerFollowsThePromptLanguage() {
        String transcript = Transcript.render(conversation(5), 3, MAX_CHARS, EN);

        assertThat(transcript).contains("… (2 messages omitted) …").doesNotContain("省略");
    }

    @Test
    void chineseFullOfEnglishTechnicalTermsStillCountsAsChinese() {
        // Han characters are counted against Latin *words*, not letters: counting
        // letters would make this Chinese question look English.
        List<Message> conversation = List.of(new UserMessage(
                "我们的 Spring AI 应用调用中转站一直报 400 invalid JSON request body，用 curl 直接发同样的 JSON 却没问题"));

        assertThat(Transcript.isChinese(conversation)).isTrue();
        assertThat(Transcript.promptFor(conversation, 24, 48).userLabel()).isEqualTo("[用户]");
    }

    @Test
    void englishWithAChineseWordStillCountsAsEnglish() {
        List<Message> conversation = List.of(
                new UserMessage("I got the error 错误 while running the build, what does it mean?"),
                new AssistantMessage("It means the compiler could not find the symbol."));

        assertThat(Transcript.isChinese(conversation)).isFalse();
    }

    @Test
    void textWithoutAnyLettersIsNotTreatedAsChinese() {
        assertThat(Transcript.isChinese(List.of(new UserMessage("123 ?!")))).isFalse();
        assertThat(Transcript.isChinese(null)).isFalse();
    }

    private static List<Message> conversation(int size) {
        List<Message> messages = new ArrayList<>();
        IntStream.rangeClosed(1, size).forEach(i -> messages.add(new UserMessage("m" + i)));
        return messages;
    }

}
