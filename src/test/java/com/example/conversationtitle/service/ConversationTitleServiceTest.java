package com.example.conversationtitle.service;

import com.example.conversationtitle.agent.ConversationTitleAgent;
import com.example.conversationtitle.config.TitleAgentProperties;
import com.example.conversationtitle.store.ConversationTitle;
import com.example.conversationtitle.store.ConversationTitleStore;
import com.example.conversationtitle.store.TitleSource;
import com.example.conversationtitle.support.IsolatedDatabaseTest;
import com.example.conversationtitle.support.MutableClock;
import com.example.conversationtitle.support.StubChatModel;
import com.example.conversationtitle.support.StubModelConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/** The service in a real Spring context: H2, Spring AI's JDBC chat memory, a stub model. */
@SpringBootTest
@ActiveProfiles("test")
@Import(StubModelConfiguration.class)
class ConversationTitleServiceTest extends IsolatedDatabaseTest {

    private static final Duration WAIT = Duration.ofSeconds(10);

    private static final Duration RETRY_DELAY = Duration.ofSeconds(60);

    private static final int REFRESH_INTERVAL = 2;

    private static final String EXECUTOR_THREAD_PREFIX = "title-agent-";

    // Keep the numbers small so the policy tests stay readable.
    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("title-agent.refresh-interval", () -> REFRESH_INTERVAL);
        registry.add("title-agent.fallback-retry-after", () -> RETRY_DELAY.toString());
    }

    @Autowired
    private ConversationTitleService service;

    @Autowired
    private ChatMemoryRepository chatMemory;

    @Autowired
    private ConversationTitleStore titleStore;

    @Autowired
    private StubChatModel model;

    @Autowired
    private MutableClock clock;

    @Autowired
    private JdbcTemplate jdbc;

    // The context, its database and its stub model are shared between the tests.
    @BeforeEach
    void resetStub() {
        model.reset();
    }

    @Test
    void contextStartsWithBothTablesCreatedByTheApplication() {
        // SPRING_AI_CHAT_MEMORY belongs to Spring AI, conversation_title to this service.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM SPRING_AI_CHAT_MEMORY", Long.class)).isNotNull();
        assertThat(titleRows()).isNotNull();
    }

    @Test
    void titlesMessagesWithoutStoringThemWhenThereIsNoConversationId() {
        long rowsBefore = titleRows();
        model.replyWith("标题：**排查 400**");

        ConversationTitle title = service.summarizeMessages(conversation(4));

        assertThat(title.conversationId()).isNull();
        assertThat(title.title()).isEqualTo("排查 400");
        assertThat(title.source()).isEqualTo(TitleSource.MODEL);
        assertThat(title.model()).isEqualTo(StubChatModel.MODEL_NAME);
        assertThat(title.messageCount()).isEqualTo(4);
        assertThat(title.createdAt()).isEqualTo(clock.instant());
        assertThat(titleRows()).isEqualTo(rowsBefore);
    }

    @Test
    void titlesMessagesAndStoresThemUnderTheConversationIdOnTheCallersThread() {
        String conversationId = UUID.randomUUID().toString();
        model.replyWith("排查 400");

        ConversationTitle title = service.summarizeMessages(conversationId, conversation(4));

        assertThat(service.find(conversationId)).contains(title);
        assertThat(model.lastThreadName()).isEqualTo(Thread.currentThread().getName());
    }

    @Test
    void readsTheConversationFromTheSharedChatMemory() {
        String conversationId = seed(5);
        model.replyWith("排查 400");

        ConversationTitle title = service.summarizeConversation(conversationId).orElseThrow();

        assertThat(title.conversationId()).isEqualTo(conversationId);
        assertThat(title.messageCount()).isEqualTo(5);
        // The model saw the stored conversation, in order, not some other request payload.
        String transcript = model.lastPrompt().getInstructions().get(1).getText();
        assertThat(transcript).containsSubsequence("[用户] 第 1 条消息", "[助手] 第 2 条消息", "[用户] 第 5 条消息");
        assertThat(service.find(conversationId)).contains(title);
    }

    @Test
    void reportsAMissingConversationWithoutCallingTheModel() {
        assertThat(service.summarizeConversation("missing")).isEmpty();
        assertThat(service.titleAfterTurn("missing")).isEmpty();

        assertThat(model.callCount()).isZero();
    }

    @Test
    void usesAFallbackTitleWhenTheModelFails() {
        String conversationId = UUID.randomUUID().toString();
        model.failWith(new IllegalStateException("relay down"));
        List<Message> conversation = List.of(new UserMessage("帮我排查 400\n\n堆栈在下面。"), new AssistantMessage("好的"));

        ConversationTitle title = service.summarizeMessages(conversationId, conversation);

        assertThat(title.title()).isEqualTo("帮我排查 400");
        assertThat(title.source()).isEqualTo(TitleSource.FALLBACK);
        assertThat(title.model()).isNull();
        assertThat(title.messageCount()).isEqualTo(2);
        assertThat(service.find(conversationId)).contains(title);
    }

    @Test
    void treatsAnEmptyModelAnswerLikeAFailure() {
        model.replyWith("   ");

        ConversationTitle title = service.summarizeMessages(UUID.randomUUID().toString(), conversation(2));

        assertThat(title.source()).isEqualTo(TitleSource.FALLBACK);
        assertThat(title.title()).isEqualTo("第 1 条消息");
    }

    @Test
    void rejectsMessagesWithoutTextAndStoresNothing() {
        String conversationId = UUID.randomUUID().toString();
        List<Message> withoutText = List.of(new UserMessage(" "), new AssistantMessage(""));

        assertThatThrownBy(() -> service.summarizeMessages(withoutText))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.summarizeMessages(conversationId, withoutText))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(model.callCount()).isZero();
        assertThat(service.find(conversationId)).isEmpty();
    }

    // ----- after-turn trigger policy -----

    @Test
    void afterATurnTitlesAConversationOnceThenWaitsForNewMessages() {
        String conversationId = seed(2);
        model.replyWith("首轮标题", "更新后的标题");

        ConversationTitle first = service.titleAfterTurn(conversationId).orElseThrow();
        ConversationTitle unchanged = service.titleAfterTurn(conversationId).orElseThrow();

        assertThat(first.title()).isEqualTo("首轮标题");
        assertThat(first.source()).isEqualTo(TitleSource.MODEL);
        assertThat(first.messageCount()).isEqualTo(2);
        assertThat(unchanged).isEqualTo(first);
        assertThat(model.callCount()).isEqualTo(1);

        // One new message is below the refresh interval of 2: still no call.
        chatMemory.saveAll(conversationId, conversation(3));
        assertThat(service.titleAfterTurn(conversationId)).contains(unchanged);
        assertThat(model.callCount()).isEqualTo(1);
    }

    @Test
    void afterATurnRetitlesOnceEnoughNewMessagesArrive() {
        String conversationId = seed(2);
        model.replyWith("首轮标题", "更新后的标题");
        ConversationTitle first = service.titleAfterTurn(conversationId).orElseThrow();

        clock.advance(Duration.ofSeconds(30));
        chatMemory.saveAll(conversationId, conversation(4));
        ConversationTitle refreshed = service.titleAfterTurn(conversationId).orElseThrow();

        assertThat(refreshed.title()).isEqualTo("更新后的标题");
        assertThat(refreshed.messageCount()).isEqualTo(4);
        assertThat(refreshed.createdAt()).isEqualTo(first.createdAt());
        assertThat(refreshed.updatedAt()).isEqualTo(first.updatedAt().plusSeconds(30));
        assertThat(model.callCount()).isEqualTo(2);
        assertThat(service.find(conversationId)).contains(refreshed);
    }

    @Test
    void afterATurnNeverRetitlesWhenTheIntervalIsZero() {
        TitleAgentProperties neverRefresh = new TitleAgentProperties();
        neverRefresh.setRefreshInterval(0);
        ConversationTitleService manual = manualService(neverRefresh, model);
        String conversationId = seed(2);
        model.replyWith("首轮标题", "更新后的标题");

        ConversationTitle first = manual.titleAfterTurn(conversationId).orElseThrow();
        chatMemory.saveAll(conversationId, conversation(20));
        ConversationTitle later = manual.titleAfterTurn(conversationId).orElseThrow();

        assertThat(later).isEqualTo(first);
        assertThat(model.callCount()).isEqualTo(1);
    }

    @Test
    void afterATurnRetriesAFallbackTitleOnlyAfterTheRetryDelay() {
        String conversationId = seed(2);
        model.failWith(new IllegalStateException("relay down"));
        ConversationTitle fallback = service.titleAfterTurn(conversationId).orElseThrow();
        assertThat(fallback.source()).isEqualTo(TitleSource.FALLBACK);

        model.recover();
        model.replyWith("真正的标题");
        // Right after the failure, and until the delay has passed: no retry.
        assertThat(service.titleAfterTurn(conversationId)).contains(fallback);
        clock.advance(RETRY_DELAY.minusSeconds(1));
        assertThat(service.titleAfterTurn(conversationId)).contains(fallback);
        assertThat(model.callCount()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1));
        ConversationTitle retried = service.titleAfterTurn(conversationId).orElseThrow();

        assertThat(retried.title()).isEqualTo("真正的标题");
        assertThat(retried.source()).isEqualTo(TitleSource.MODEL);
        assertThat(retried.createdAt()).isEqualTo(fallback.createdAt());
        assertThat(model.callCount()).isEqualTo(2);
    }

    @Test
    void afterATurnSkipsAConversationThatIsAlreadyBeingTitled() throws Exception {
        CountDownLatch enteredModel = new CountDownLatch(1);
        CountDownLatch releaseModel = new CountDownLatch(1);
        StubChatModel blocking = new StubChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                enteredModel.countDown();
                awaitRelease(releaseModel);
                return super.call(prompt);
            }
        };
        ConversationTitleService manual = manualService(new TitleAgentProperties(), blocking);
        String conversationId = seed(2);
        blocking.replyWith("并发测试标题");
        ExecutorService caller = Executors.newSingleThreadExecutor();
        try {
            Future<Optional<ConversationTitle>> first = caller.submit(() -> manual.titleAfterTurn(conversationId));
            assertThat(enteredModel.await(10, TimeUnit.SECONDS)).isTrue();

            // The same conversation, while its first title is still being generated.
            assertThat(manual.titleAfterTurn(conversationId)).isEmpty();

            releaseModel.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isPresent();
        }
        finally {
            releaseModel.countDown();
            caller.shutdownNow();
        }

        assertThat(blocking.callCount()).isEqualTo(1);
        assertThat(service.find(conversationId)).isPresent();
    }

    // ----- background calls -----

    @Test
    void onTurnCompletedTitlesOnABackgroundThreadWithoutBlockingTheCaller() {
        String conversationId = seed(2);
        model.replyWith("后台标题");

        service.onTurnCompleted(conversationId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(service.find(conversationId)).isPresent());
        ConversationTitle title = service.find(conversationId).orElseThrow();
        assertThat(title.title()).isEqualTo("后台标题");
        assertThat(model.lastThreadName()).startsWith(EXECUTOR_THREAD_PREFIX)
                .isNotEqualTo(Thread.currentThread().getName());
    }

    @Test
    void onTurnCompletedTurnsAModelFailureIntoAFallbackTitle() {
        String conversationId = seed(2);
        model.failWith(new IllegalStateException("relay down"));

        service.onTurnCompleted(conversationId);

        await().atMost(WAIT).untilAsserted(() -> assertThat(service.find(conversationId)).isPresent());
        assertThat(service.find(conversationId).orElseThrow().source()).isEqualTo(TitleSource.FALLBACK);
    }

    @Test
    void summarizeConversationAsyncCompletesWithTheTitle() throws Exception {
        String conversationId = seed(2);
        model.replyWith("异步标题");

        CompletableFuture<ConversationTitle> future = service.summarizeConversationAsync(conversationId);

        ConversationTitle title = future.get(10, TimeUnit.SECONDS);
        assertThat(title.title()).isEqualTo("异步标题");
        assertThat(model.lastThreadName()).startsWith(EXECUTOR_THREAD_PREFIX);
    }

    @Test
    void summarizeConversationAsyncCompletesExceptionallyForAMissingConversation() {
        CompletableFuture<ConversationTitle> future = service.summarizeConversationAsync("missing");

        assertThatThrownBy(future::join).isInstanceOf(CompletionException.class)
                .hasCauseInstanceOf(IllegalStateException.class);
    }

    // ----- later use: lookups -----

    @Test
    void searchListsTheLatestTitlesFirstAndFiltersByTitleKeyword() {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        String c = UUID.randomUUID().toString();
        model.replyWith("排查 Spring AI 中转站 400 错误", "Spring Boot 升级到 4.2", "MySQL 慢查询优化");
        clock.advance(Duration.ofSeconds(1));
        service.summarizeMessages(a, conversation(2));
        clock.advance(Duration.ofSeconds(1));
        service.summarizeMessages(b, conversation(2));
        clock.advance(Duration.ofSeconds(1));
        service.summarizeMessages(c, conversation(2));

        assertThat(service.search(null, 10)).extracting(ConversationTitle::conversationId).startsWith(c, b, a);
        assertThat(service.search("spring ai", 10)).extracting(ConversationTitle::conversationId).containsExactly(a);
        assertThat(service.search("优化", 10)).extracting(ConversationTitle::conversationId).containsExactly(c);
        assertThat(service.search("不存在的关键词", 10)).isEmpty();
    }

    @Test
    void deleteRemovesTheTitleAndToleratesUnknownConversations() {
        String conversationId = UUID.randomUUID().toString();
        model.replyWith("排查 400");
        service.summarizeMessages(conversationId, conversation(2));

        service.delete(conversationId);

        assertThat(service.find(conversationId)).isEmpty();
        service.delete(conversationId);
    }

    // ----- helpers -----

    private static void awaitRelease(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for the test to release the model call");
            }
        }
        catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    /** A service wired by hand, for cases that need their own settings or stub. No async proxy. */
    private ConversationTitleService manualService(TitleAgentProperties properties, StubChatModel stub) {
        ConversationTitleAgent titleAgent = new ConversationTitleAgent(ChatClient.builder(stub), properties);
        return new ConversationTitleService(titleAgent, titleStore, chatMemory, properties, clock);
    }

    /** Writes a conversation into the shared chat memory, the way the main agent does. */
    private String seed(int messageCount) {
        String conversationId = UUID.randomUUID().toString();
        chatMemory.saveAll(conversationId, conversation(messageCount));
        return conversationId;
    }

    private static List<Message> conversation(int messageCount) {
        List<Message> messages = new ArrayList<>();
        for (int i = 1; i <= messageCount; i++) {
            String text = "第 " + i + " 条消息";
            messages.add(i % 2 == 1 ? new UserMessage(text) : new AssistantMessage(text));
        }
        return messages;
    }

    private Long titleRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM conversation_title", Long.class);
    }

}
