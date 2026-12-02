package com.example.conversationtitle.api;

import com.example.conversationtitle.support.IsolatedDatabaseTest;
import com.example.conversationtitle.support.MutableClock;
import com.example.conversationtitle.support.StubChatModel;
import com.example.conversationtitle.support.StubModelConfiguration;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP interface end to end (apart from the socket), with the model replaced by a stub. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(StubModelConfiguration.class)
class ConversationTitleControllerTest extends IsolatedDatabaseTest {

    private static final String PROBLEM = "application/problem+json";

    private static final String TOO_LONG_ID = "0123456789012345678901234567890123456";

    @Autowired
    private MockMvc mvc;

    /** The application's mapper, so the case-insensitive role setting is the real one. */
    @Autowired
    private ObjectMapper json;

    @Autowired
    private StubChatModel model;

    @Autowired
    private ChatMemoryRepository chatMemory;

    @Autowired
    private MutableClock clock;

    // The context, its database and its stub model are shared between the tests.
    @BeforeEach
    void resetStub() {
        model.reset();
    }

    // ----- POST /api/titles: transcript in the body -----

    @Test
    void titlesATranscriptWithoutStoringItWhenThereIsNoConversationId() throws Exception {
        model.replyWith("标题：**排查 400**");

        postJson("/api/titles", transcript(null, 4)).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.conversationId").doesNotExist())
                .andExpect(jsonPath("$.title").value("排查 400"))
                .andExpect(jsonPath("$.source").value("MODEL"))
                .andExpect(jsonPath("$.model").value(StubChatModel.MODEL_NAME))
                .andExpect(jsonPath("$.messageCount").value(4))
                .andExpect(jsonPath("$.createdAt").isString());

        mvc.perform(get("/api/titles/" + UUID.randomUUID())).andExpect(status().isNotFound());
    }

    @Test
    void storesTheTitleWhenTheBodyCarriesAConversationId() throws Exception {
        String conversationId = UUID.randomUUID().toString();
        model.replyWith("排查 400");

        postJson("/api/titles", transcript(conversationId, 2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId));

        mvc.perform(get("/api/titles/" + conversationId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("排查 400"))
                .andExpect(jsonPath("$.source").value("MODEL"));
    }

    @Test
    void acceptsAnyCaseForTheRole() throws Exception {
        model.replyWith("排查 400");

        postJson("/api/titles", Map.of("messages",
                List.of(Map.of("role", "User", "content", "帮我排查 400"),
                        Map.of("role", "ASSISTANT", "content", "好的"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.messageCount").value(2));
    }

    @Test
    void rejectsBodiesThatDoNotMatchTheContract() throws Exception {
        // Missing messages.
        postJson("/api/titles", Map.of()).andExpect(status().isBadRequest())
                .andExpect(content().contentType(PROBLEM)).andExpect(jsonPath("$.errors.messages").exists());
        // Empty messages.
        postJson("/api/titles", Map.of("messages", List.of())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.messages").exists());
        // Missing content.
        postJson("/api/titles", Map.of("messages", List.of(Map.of("role", "user"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['messages[0].content']").exists());
        // Conversation id longer than Spring AI's chat memory column.
        postJson("/api/titles", transcript(TOO_LONG_ID, 2)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.conversationId").exists());
        // A role outside the contract, and plain broken JSON.
        postJson("/api/titles", Map.of("messages", List.of(Map.of("role", "wizard", "content", "x"))))
                .andExpect(status().isBadRequest()).andExpect(content().contentType(PROBLEM))
                .andExpect(jsonPath("$.title").value("请求无法解析"));
        postRaw("/api/titles", "{not json").andExpect(status().isBadRequest());
        postRaw("/api/titles", "").andExpect(status().isBadRequest());
    }

    @Test
    void rejectsATranscriptWithoutAnyText() throws Exception {
        postJson("/api/titles", Map.of("messages", List.of(Map.of("role", "user", "content", "  "))))
                .andExpect(status().isBadRequest()).andExpect(content().contentType(PROBLEM))
                .andExpect(jsonPath("$.detail").value("对话中没有可归纳的文本消息"));

        assertThat(model.callCount()).isZero();
    }

    @Test
    void reportsAFallbackTitleWhenTheModelFails() throws Exception {
        model.failWith(new IllegalStateException("relay down"));

        // The request itself succeeded; the caller can tell the title is a fallback from "source".
        postJson("/api/titles", Map.of("messages", List.of(Map.of("role", "user", "content", "帮我排查 400"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("帮我排查 400"))
                .andExpect(jsonPath("$.source").value("FALLBACK")).andExpect(jsonPath("$.model").doesNotExist());
    }

    // ----- /api/titles/{conversationId}: conversation from the shared chat memory -----

    @Test
    void titlesAConversationStoredInTheSharedChatMemory() throws Exception {
        String conversationId = seed(2);
        model.replyWith("首轮标题", "不该被用到的第二个标题");

        mvc.perform(post("/api/titles/" + conversationId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.title").value("首轮标题"));
        // auto=true applies the after-turn policy: the title is still fresh, so the model is not called again.
        mvc.perform(post("/api/titles/" + conversationId).param("auto", "true")).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("首轮标题"));

        assertThat(model.callCount()).isEqualTo(1);
    }

    @Test
    void rejectsUnknownOrInvalidConversationIds() throws Exception {
        mvc.perform(post("/api/titles/missing")).andExpect(status().isNotFound())
                .andExpect(content().contentType(PROBLEM)).andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.detail").value("会话 missing 不存在，或还没有任何消息"));
        mvc.perform(post("/api/titles/" + TOO_LONG_ID)).andExpect(status().isBadRequest())
                .andExpect(content().contentType(PROBLEM));
        mvc.perform(get("/api/titles/" + TOO_LONG_ID)).andExpect(status().isBadRequest());
        mvc.perform(delete("/api/titles/" + TOO_LONG_ID)).andExpect(status().isBadRequest());

        assertThat(model.callCount()).isZero();
    }

    @Test
    void acceptsAConversationForBackgroundTitling() throws Exception {
        String conversationId = seed(2);
        model.replyWith("后台标题");

        mvc.perform(post("/api/titles/" + conversationId).param("auto", "true").param("async", "true"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.conversationId").value(conversationId))
                .andExpect(jsonPath("$.status").value("ACCEPTED"));
        // The pattern a main agent produces: one fire-and-forget call per turn, back to back.
        // The second call is absorbed while the first is still running.
        mvc.perform(post("/api/titles/" + conversationId).param("auto", "true").param("async", "true"))
                .andExpect(status().isAccepted());

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(model.callCount()).isEqualTo(1));
        mvc.perform(get("/api/titles/" + conversationId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("后台标题"));
    }

    // ----- GET /api/titles, DELETE -----

    @Test
    void listsTheLatestTitlesAndFiltersByKeyword() throws Exception {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        model.replyWith("排查 Spring AI 中转站 400 错误", "MySQL 慢查询优化");
        clock.advance(Duration.ofSeconds(1));
        postJson("/api/titles", transcript(a, 2)).andExpect(status().isOk());
        clock.advance(Duration.ofSeconds(1));
        postJson("/api/titles", transcript(b, 2)).andExpect(status().isOk());

        mvc.perform(get("/api/titles").param("q", "spring ai")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].conversationId").value(a));
        mvc.perform(get("/api/titles").param("q", "慢查询")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].conversationId").value(b));
        // Without a keyword: the latest titles first, at most `limit` of them.
        mvc.perform(get("/api/titles").param("limit", "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].conversationId").value(b))
                .andExpect(jsonPath("$[1].conversationId").value(a))
                .andExpect(jsonPath("$[2]").doesNotExist());
        // limit is clamped to 1..100 instead of being rejected.
        mvc.perform(get("/api/titles").param("limit", "0")).andExpect(status().isOk());
        mvc.perform(get("/api/titles").param("limit", "abc")).andExpect(status().isBadRequest())
                .andExpect(content().contentType(PROBLEM));
    }

    @Test
    void deletesATitle() throws Exception {
        String conversationId = UUID.randomUUID().toString();
        model.replyWith("排查 400");
        postJson("/api/titles", transcript(conversationId, 2)).andExpect(status().isOk());

        mvc.perform(delete("/api/titles/" + conversationId)).andExpect(status().isNoContent());

        mvc.perform(get("/api/titles/" + conversationId)).andExpect(status().isNotFound());
        mvc.perform(delete("/api/titles/" + conversationId)).andExpect(status().isNoContent());
    }

    // ----- helpers -----

    private ResultActions postJson(String path, Object body) throws Exception {
        return postRaw(path, json.writeValueAsString(body));
    }

    private ResultActions postRaw(String path, String body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** Writes a conversation into the shared chat memory, the way the main agent does. */
    private String seed(int messageCount) {
        String conversationId = UUID.randomUUID().toString();
        List<Message> messages = new ArrayList<>();
        for (int i = 1; i <= messageCount; i++) {
            String text = "第 " + i + " 条消息";
            messages.add(i % 2 == 1 ? new UserMessage(text) : new AssistantMessage(text));
        }
        chatMemory.saveAll(conversationId, messages);
        return conversationId;
    }

    private static Map<String, Object> transcript(String conversationId, int messageCount) {
        List<Map<String, String>> messages = new ArrayList<>();
        for (int i = 1; i <= messageCount; i++) {
            messages.add(Map.of("role", i % 2 == 1 ? "user" : "assistant", "content", "第 " + i + " 条消息"));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        if (conversationId != null) {
            body.put("conversationId", conversationId);
        }
        body.put("messages", messages);
        return body;
    }

}
