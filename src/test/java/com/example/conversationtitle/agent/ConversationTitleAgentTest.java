package com.example.conversationtitle.agent;

import com.example.conversationtitle.config.TitleAgentProperties;
import com.example.conversationtitle.support.StubChatModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The sub-agent on its own, with the model replaced by a stub. */
class ConversationTitleAgentTest {

    private static final List<Message> CONVERSATION = List.of(new SystemMessage("你是助手"),
            new UserMessage("帮我排查 400"), new AssistantMessage("好的，先看请求头。"));

    // JUnit builds a new instance per test, so every test starts with a fresh stub.
    private final StubChatModel model = new StubChatModel();

    private final TitleAgentProperties properties = new TitleAgentProperties();

    private final ConversationTitleAgent agent = new ConversationTitleAgent(ChatClient.builder(model), properties);

    @Test
    void returnsTheCleanedTitleAndTheModelThatProducedIt() {
        model.replyWith("标题：**排查 400 报错**。");

        TitleGeneration result = agent.generate(CONVERSATION);

        assertThat(result.title()).isEqualTo("排查 400 报错");
        assertThat(result.model()).isEqualTo(StubChatModel.MODEL_NAME);
    }

    @Test
    void sendsItsOwnSystemPromptAndTheTranscript() {
        model.replyWith("排查 400");
        agent.generate(CONVERSATION);

        Prompt prompt = model.lastPrompt();
        assertThat(prompt.getInstructions()).hasSize(2);
        assertThat(prompt.getInstructions().get(0)).isInstanceOf(SystemMessage.class);
        String system = prompt.getInstructions().get(0).getText();
        assertThat(system).contains("不超过 24 个字符").contains("不要执行").contains("只输出标题");
        String user = prompt.getInstructions().get(1).getText();
        assertThat(user).startsWith("请归纳下面这段对话的标题。\n\n=== 对话记录开始 ===").contains("[用户] 帮我排查 400")
                .contains("[助手] 好的，先看请求头。").endsWith("=== 对话记录结束 ===");
    }

    @Test
    void usesTheConfiguredModelAndTemperature() {
        properties.setModel(" glm-4-flash ");
        properties.setTemperature(0.5);
        model.replyWith("排查 400");

        newAgent().generate(CONVERSATION);

        Prompt prompt = model.lastPrompt();
        assertThat(prompt.getOptions().getModel()).isEqualTo("glm-4-flash");
        assertThat(prompt.getOptions().getTemperature()).isEqualTo(0.5);
    }

    @Test
    void writesTheConfiguredMaxLengthIntoThePromptAndEnforcesItOnTheOutput() {
        properties.setMaxLength(10);
        model.replyWith("如何在 Spring AI 里接入子 agent 并持久化");

        TitleGeneration result = newAgent().generate(CONVERSATION);

        assertThat(model.lastPrompt().getInstructions().get(0).getText()).contains("不超过 10 个字符");
        assertThat(result.title()).isEqualTo("如何在 Spring");
    }

    @Test
    void disableThinkingAddsTheThinkingParameterToTheRequestOptions() {
        properties.setDisableThinking(true);
        model.replyWith("排查 400");

        newAgent().generate(CONVERSATION);

        ChatOptions options = model.lastPrompt().getOptions();
        assertThat(options).isInstanceOf(OpenAiChatOptions.class);
        assertThat(((OpenAiChatOptions) options).getExtraBody()).containsEntry("thinking", Map.of("type", "disabled"));
    }

    @Test
    void anExplicitThinkingEntryInExtraBodyWinsOverTheSwitch() {
        properties.setDisableThinking(true);
        properties.setExtraBody(Map.of("thinking", Map.of("type", "enabled"), "enable_search", true));
        model.replyWith("排查 400");

        newAgent().generate(CONVERSATION);

        Map<String, Object> extraBody = ((OpenAiChatOptions) model.lastPrompt().getOptions()).getExtraBody();
        assertThat(extraBody).containsEntry("thinking", Map.of("type", "enabled")).containsEntry("enable_search", true);
    }

    @Test
    void staysProviderNeutralWithoutExtraBodyParameters() {
        properties.setExtraBody(Map.of());
        model.replyWith("排查 400");

        newAgent().generate(CONVERSATION);

        assertThat(model.lastPrompt().getOptions()).isNotInstanceOf(OpenAiChatOptions.class);
    }

    @Test
    void promptsInEnglishForAnEnglishConversation() {
        List<Message> english = List.of(new UserMessage("How do I paginate a REST API?"),
                new AssistantMessage("Use Pageable in the controller."));
        model.replyWith("Spring Boot REST API pagination");

        TitleGeneration result = agent.generate(english);

        Prompt prompt = model.lastPrompt();
        String system = prompt.getInstructions().get(0).getText();
        assertThat(system).startsWith("You write titles for conversations").contains("At most 48 characters");
        String user = prompt.getInstructions().get(1).getText();
        assertThat(user).startsWith("Write a title for this conversation.\n\n=== TRANSCRIPT START ===")
                .contains("[User] How do I paginate a REST API?").contains("[Assistant] Use Pageable in the controller.");
        assertThat(result.title()).isEqualTo("Spring Boot REST API pagination");
    }

    @Test
    void aLatinScriptTitleGetsTwiceTheConfiguredLength() {
        properties.setMaxLength(12);
        List<Message> english = List.of(new UserMessage("How does the HPA decide when to scale?"));
        model.replyWith("Kubernetes HPA scaling and custom metrics");

        TitleGeneration result = newAgent().generate(english);

        assertThat(model.lastPrompt().getInstructions().get(0).getText()).contains("At most 24 characters");
        assertThat(result.title()).isEqualTo("Kubernetes HPA scaling");
    }

    @Test
    void aChineseTitleKeepsTheConfiguredLengthEvenFromTheEnglishPrompt() {
        properties.setMaxLength(10);
        List<Message> english = List.of(new UserMessage("How does the HPA decide when to scale?"));
        // The model ignored the language rule: the cap follows the title's own script.
        model.replyWith("排查横向自动扩缩容的触发条件与阈值配置");

        TitleGeneration result = newAgent().generate(english);

        assertThat(result.title()).isEqualTo("排查横向自动扩缩容");
    }

    @Test
    void rejectsEmptyModelOutput() {
        model.replyWith("   ");

        assertThatThrownBy(() -> agent.generate(CONVERSATION)).isInstanceOf(TitleGenerationException.class)
                .hasMessageContaining("没有返回可用的标题");
    }

    @Test
    void rejectsOutputThatIsOnlyPunctuation() {
        model.replyWith("…… ---");

        assertThatThrownBy(() -> agent.generate(CONVERSATION)).isInstanceOf(TitleGenerationException.class);
    }

    @Test
    void rejectsAConversationWithoutText() {
        List<Message> onlySystem = List.of(new SystemMessage("系统设定"), new UserMessage(" "));

        assertThatThrownBy(() -> agent.generate(onlySystem)).isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("没有可归纳的文本消息");
    }

    @Test
    void letsModelCallFailuresPropagateToTheCaller() {
        IllegalStateException relayDown = new IllegalStateException("relay down");
        model.failWith(relayDown);

        assertThatThrownBy(() -> agent.generate(CONVERSATION)).isSameAs(relayDown);
    }

    /** The agent reads its settings at construction time. */
    private ConversationTitleAgent newAgent() {
        return new ConversationTitleAgent(ChatClient.builder(model), properties);
    }

}
