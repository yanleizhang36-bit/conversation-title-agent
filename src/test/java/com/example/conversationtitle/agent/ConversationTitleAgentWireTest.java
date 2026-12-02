package com.example.conversationtitle.agent;

import com.example.conversationtitle.config.AppConfig;
import com.example.conversationtitle.config.TitleAgentProperties;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.retry.support.RetryTemplate;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * The real {@code OpenAiChatModel} behind the sub-agent, with the HTTP layer
 * replaced by a mock server. Checks what actually goes over the wire: the
 * sub-agent's options end up in the request, and only the title comes back.
 */
class ConversationTitleAgentWireTest {

    private static final String CHAT_COMPLETIONS = "http://relay.test/v1/chat/completions";

    private static final String MAIN_MODEL = "glm-5.3";

    private static final List<Message> CONVERSATION = List.of(new UserMessage("帮我排查 400"),
            new AssistantMessage("好的，先看请求头。"));

    private MockRestServiceServer server;

    private final AtomicReference<String> requestBody = new AtomicReference<>();

    private final AtomicReference<Long> contentLength = new AtomicReference<>();

    @Test
    void sendsTheSubAgentsModelAndTemperatureAndNoTools() {
        ConversationTitleAgent agent = agent("glm-4-flash");
        expectSuccess(completion("排查 400 报错", "glm-4-flash"));

        TitleGeneration result = agent.generate(CONVERSATION);

        String body = requestBody.get();
        assertThat(JsonPath.<String>read(body, "$.model")).isEqualTo("glm-4-flash");
        assertThat(JsonPath.<Double>read(body, "$.temperature")).isEqualTo(0.2);
        assertThat(JsonPath.<List<String>>read(body, "$.messages[*].role")).containsExactly("system", "user");
        assertThat(JsonPath.<String>read(body, "$.messages[0].content")).contains("对话标题归纳助手");
        assertThat(JsonPath.<String>read(body, "$.messages[1].content")).contains("[用户] 帮我排查 400");
        // Spring AI omits the field entirely when there are no tools.
        // Spring AI omits "tools" entirely when there are none: the sub-agent calls no tools.
        assertThat((Map<String, Object>) JsonPath.read(body, "$")).containsOnlyKeys("messages", "model", "stream",
                "temperature");
        // The transport fix from AppConfig: a declared Content-Length, so the body is not chunked.
        assertThat(contentLength.get()).isEqualTo((long) body.getBytes(StandardCharsets.UTF_8).length);

        assertThat(result.title()).isEqualTo("排查 400 报错");
        assertThat(result.model()).isEqualTo("glm-4-flash");
        server.verify();
    }

    @Test
    void fallsBackToTheApplicationWideModelWhenNoSubAgentModelIsConfigured() {
        ConversationTitleAgent agent = agent("");
        expectSuccess(completion("排查 400", MAIN_MODEL));

        agent.generate(CONVERSATION);

        String body = requestBody.get();
        // 0.1 is the model's own default; the sub-agent's 0.2 must win.
        assertThat(JsonPath.<String>read(body, "$.model")).isEqualTo(MAIN_MODEL);
        assertThat(JsonPath.<Double>read(body, "$.temperature")).isEqualTo(0.2);
        server.verify();
    }

    @Test
    void sendsExtraBodyParametersOnTopOfTheStandardFields() {
        ConversationTitleAgent agent = agent(properties -> properties.setDisableThinking(true));
        expectSuccess(completion("排查 400", MAIN_MODEL));

        agent.generate(CONVERSATION);

        String body = requestBody.get();
        assertThat(JsonPath.<String>read(body, "$.model")).isEqualTo(MAIN_MODEL);
        assertThat(JsonPath.<Double>read(body, "$.temperature")).isEqualTo(0.2);
        assertThat(JsonPath.<String>read(body, "$.thinking.type")).isEqualTo("disabled");
        // Building OpenAiChatOptions must not drag any other default field into the request.
        assertThat((Map<String, Object>) JsonPath.read(body, "$"))
                .containsOnlyKeys("messages", "model", "stream", "temperature", "thinking");
        server.verify();
    }

    @Test
    void cleansAReasoningModelThatInlinesItsThinking() {
        ConversationTitleAgent agent = agent("");
        expectSuccess(completion("<think>用户想排查 400。</think>标题：排查 400 报错", MAIN_MODEL));

        assertThat(agent.generate(CONVERSATION).title()).isEqualTo("排查 400 报错");
    }

    @Test
    void rejectsACompletionWithoutContent() {
        ConversationTitleAgent agent = agent("");
        expectSuccess(completion("", MAIN_MODEL));

        assertThatThrownBy(() -> agent.generate(CONVERSATION)).isInstanceOf(TitleGenerationException.class);
        server.verify();
    }

    @Test
    void surfacesRelayErrorsWithoutRetrying() {
        ConversationTitleAgent agent = agent("");
        server.expect(requestTo(CHAT_COMPLETIONS)).andExpect(method(HttpMethod.POST))
                .andRespond(withBadRequest().contentType(MediaType.APPLICATION_JSON).body(
                        "{\"error\":{\"message\":\"invalid JSON request body\",\"type\":\"invalid_request_error\"}}"));

        // A 4xx from the relay is a RuntimeException for the caller, which then falls back to a
        // non-model title. Exactly one request: 4xx answers are not retried.
        assertThatThrownBy(() -> agent.generate(CONVERSATION)).isInstanceOf(NonTransientAiException.class)
                .hasMessageContaining("invalid JSON request body");
        server.verify();
    }

    private void expectSuccess(String completionJson) {
        server.expect(requestTo(CHAT_COMPLETIONS)).andExpect(method(HttpMethod.POST)).andExpect(captureRequest())
                .andRespond(withSuccess(completionJson, MediaType.APPLICATION_JSON));
    }

    /**
     * Records the request instead of asserting inside the matcher: an
     * assertion that failed there would be swallowed by the model's retry loop.
     */
    private RequestMatcher captureRequest() {
        return request -> {
            requestBody.set(((MockClientHttpRequest) request).getBodyAsString());
            contentLength.set(request.getHeaders().getContentLength());
        };
    }

    private ConversationTitleAgent agent(String titleModel) {
        return agent(properties -> properties.setModel(titleModel));
    }

    private ConversationTitleAgent agent(Consumer<TitleAgentProperties> settings) {
        // The application's RestClient customizations, with the HTTP layer swapped for a mock.
        RestClient.Builder restClient = new AppConfig().restClientBuilder();
        server = MockRestServiceServer.bindTo(restClient).build();
        OpenAiApi api = OpenAiApi.builder().baseUrl("http://relay.test").apiKey("test-key")
                .restClientBuilder(restClient).build();
        OpenAiChatModel model = OpenAiChatModel.builder().openAiApi(api)
                .defaultOptions(OpenAiChatOptions.builder().model(MAIN_MODEL).temperature(0.1).build())
                .retryTemplate(RetryTemplate.builder().maxAttempts(1).build())
                .build();

        TitleAgentProperties properties = new TitleAgentProperties();
        settings.accept(properties);
        return new ConversationTitleAgent(ChatClient.builder(model), properties);
    }

    private static String completion(String content, String model) {
        return """
                {"id":"chatcmpl-1","object":"chat.completion","created":1700000000,"model":"%s",
                 "choices":[{"index":0,"message":{"role":"assistant","content":"%s"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}
                """.formatted(model, content);
    }

}
