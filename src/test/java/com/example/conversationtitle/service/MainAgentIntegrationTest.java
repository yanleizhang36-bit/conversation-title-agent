package com.example.conversationtitle.service;

import com.example.conversationtitle.support.IsolatedDatabaseTest;
import com.example.conversationtitle.support.StubChatModel;
import com.example.conversationtitle.support.StubModelConfiguration;
import com.example.conversationtitle.store.ConversationTitle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The integration the component exists for: a main agent that keeps its
 * conversations in Spring AI's chat memory over the shared JDBC repository,
 * and asks for a title after each turn. This is the wiring the README
 * documents, run for real (minus the model).
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(StubModelConfiguration.class)
class MainAgentIntegrationTest extends IsolatedDatabaseTest {

    // Retitle as soon as one more turn (two messages) has arrived.
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("title-agent.refresh-interval", () -> 2);
    }

    @Autowired
    private ChatClient.Builder chatClientBuilder;

    /** Spring AI's JdbcChatMemoryRepository, created by its starter. */
    @Autowired
    private ChatMemoryRepository chatMemoryRepository;

    @Autowired
    private ConversationTitleService titleService;

    @Autowired
    private StubChatModel model;

    @BeforeEach
    void resetStub() {
        model.reset();
    }

    @Test
    void aMainAgentOnTheSharedChatMemoryGetsATitleAfterEachTurn() {
        // ----- what the main agent's own configuration would look like -----
        ChatMemory chatMemory = MessageWindowChatMemory.builder()
                .chatMemoryRepository(chatMemoryRepository)
                .maxMessages(20)
                .build();
        ChatClient mainAgent = chatClientBuilder.clone()
                .defaultAdvisors(MessageChatMemoryAdvisor.builder(chatMemory).build())
                .build();
        String conversationId = UUID.randomUUID().toString();

        // The stub answers in order: turn 1, title 1, turn 2, title 2.
        model.replyWith("好的，先看请求头。", "首轮标题", "直连之后几秒就返回。", "更新后的标题");

        // ----- turn 1 -----
        String firstAnswer = chat(mainAgent, conversationId, "帮我排查 400");
        ConversationTitle firstTitle = titleService.titleAfterTurn(conversationId).orElseThrow();

        assertThat(firstAnswer).isEqualTo("好的，先看请求头。");
        assertThat(firstTitle.title()).isEqualTo("首轮标题");
        assertThat(firstTitle.messageCount()).isEqualTo(2);
        // The title service did not touch the conversation itself.
        assertThat(chatMemoryRepository.findByConversationId(conversationId)).hasSize(2);

        // ----- turn 2: the fire-and-forget call a main agent makes after a turn -----
        String secondAnswer = chat(mainAgent, conversationId, "换成直连之后好了");
        titleService.onTurnCompleted(conversationId);

        assertThat(secondAnswer).isEqualTo("直连之后几秒就返回。");
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(titleService.find(conversationId).orElseThrow().title())
                        .isEqualTo("更新后的标题"));
        ConversationTitle secondTitle = titleService.find(conversationId).orElseThrow();
        assertThat(secondTitle.messageCount()).isEqualTo(4);
        assertThat(secondTitle.createdAt()).isEqualTo(firstTitle.createdAt());
        // The title was derived from the whole conversation as the main agent stored it.
        assertThat(model.lastPrompt().getInstructions().get(1).getText()).contains("[用户] 帮我排查 400")
                .contains("[助手] 好的，先看请求头。").contains("[用户] 换成直连之后好了");
        assertThat(model.lastThreadName()).startsWith("title-agent-");
    }

    private static String chat(ChatClient mainAgent, String conversationId, String userMessage) {
        return mainAgent.prompt()
                .user(userMessage)
                .advisors(spec -> spec.param(ChatMemory.CONVERSATION_ID, conversationId))
                .call()
                .content();
    }

}
