package com.example.conversationtitle.agent;

import com.example.conversationtitle.config.TitleAgentProperties;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The title sub-agent: a self-contained {@link ChatClient} with its own system
 * prompt and call options, separate from the main agent's model calls.
 *
 * <p>
 * It is a pure function of the conversation handed to it — no database, no
 * trigger policy. Given the messages, it returns one short title in the
 * conversation's language. Persistence and the "when to call" policy live in
 * {@code ConversationTitleService}.
 */
@Component
public class ConversationTitleAgent {

    /** Column width of conversation_title.title. */
    private static final int TITLE_COLUMN_WIDTH = 255;

    /** Column width of conversation_title.model. */
    private static final int MODEL_COLUMN_WIDTH = 100;

    private final ChatClient chatClient;

    private final TitleAgentProperties properties;

    public ConversationTitleAgent(ChatClient.Builder chatClientBuilder, TitleAgentProperties properties) {
        this.properties = properties;
        // clone(): never mutate the injected builder, whatever its scope.
        this.chatClient = chatClientBuilder.clone().defaultOptions(chatOptions(properties)).build();
    }

    /**
     * Summarizes a conversation into one title.
     * @throws IllegalArgumentException when the conversation has no text to summarize
     * @throws TitleGenerationException when the model returns no usable title
     * @throws RuntimeException when the model call itself fails (network, relay, auth)
     */
    public TitleGeneration generate(List<Message> conversation) {
        if (!Transcript.hasText(conversation)) {
            throw new IllegalArgumentException("对话中没有可归纳的文本消息");
        }

        // One Han character is about as wide as two Latin characters, so a
        // Latin-script title gets twice the length budget.
        int maxLength = properties.getMaxLength();
        int latinMaxLength = Math.min(maxLength * 2, TITLE_COLUMN_WIDTH);
        TitlePrompt prompt = Transcript.promptFor(conversation, maxLength, latinMaxLength);
        String transcript = Transcript.render(conversation, properties.getMaxMessages(),
                properties.getMaxCharsPerMessage(), prompt);

        ChatResponse response = chatClient.prompt().system(prompt.systemPrompt())
                .user(prompt.ask() + "\n\n" + transcript).call().chatResponse();
        String raw = text(response);
        String title = TitleSanitizer.clean(raw, TitleSanitizer.containsHan(raw) ? maxLength : latinMaxLength);
        if (title.isEmpty() || !TitleSanitizer.isMeaningful(title)) {
            throw new TitleGenerationException("模型没有返回可用的标题");
        }
        return new TitleGeneration(title, model(response));
    }

    /**
     * A sub-agent can run on a smaller, faster model than the main agent.
     * A blank model leaves the choice to the application-wide default.
     *
     * <p>
     * Without extra body parameters the agent uses plain {@link ChatOptions},
     * which keeps it independent of the model provider. Such parameters are
     * provider-specific by nature and only the OpenAI protocol client has a
     * slot for them, so that is the one case that builds
     * {@link OpenAiChatOptions}.
     */
    private static ChatOptions chatOptions(TitleAgentProperties properties) {
        boolean hasModel = properties.getModel() != null && !properties.getModel().isBlank();
        String model = hasModel ? properties.getModel().strip() : null;
        Map<String, Object> extraBody = extraBody(properties);

        if (extraBody.isEmpty()) {
            return withModel(ChatOptions.builder().temperature(properties.getTemperature()), model).build();
        }
        return withModel(
                OpenAiChatOptions.builder().temperature(properties.getTemperature()).extraBody(extraBody), model)
                .build();
    }

    /** What the properties ask for on top of the standard request body fields. */
    private static Map<String, Object> extraBody(TitleAgentProperties properties) {
        Map<String, Object> extraBody = new LinkedHashMap<>();
        if (properties.getExtraBody() != null) {
            extraBody.putAll(properties.getExtraBody());
        }
        // An explicit "thinking" entry from extra-body wins over the switch.
        if (properties.isDisableThinking()) {
            extraBody.putIfAbsent("thinking", Map.of("type", "disabled"));
        }
        return extraBody;
    }

    private static ChatOptions.Builder withModel(ChatOptions.Builder builder, String model) {
        return model == null ? builder : builder.model(model);
    }

    private static OpenAiChatOptions.Builder withModel(OpenAiChatOptions.Builder builder, String model) {
        return model == null ? builder : builder.model(model);
    }

    private static @Nullable String text(@Nullable ChatResponse response) {
        if (response == null) {
            return null;
        }
        for (Generation generation : response.getResults()) {
            if (generation != null && generation.getOutput() != null) {
                return generation.getOutput().getText();
            }
        }
        return null;
    }

    private static @Nullable String model(@Nullable ChatResponse response) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getModel() == null) {
            return null;
        }
        String model = response.getMetadata().getModel().strip();
        return model.length() > MODEL_COLUMN_WIDTH ? model.substring(0, MODEL_COLUMN_WIDTH) : model;
    }

}
