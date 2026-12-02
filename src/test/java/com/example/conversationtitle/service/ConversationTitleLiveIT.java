package com.example.conversationtitle.service;

import com.example.conversationtitle.support.IsolatedDatabaseTest;
import com.example.conversationtitle.store.ConversationTitle;
import com.example.conversationtitle.store.TitleSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.chat.memory.ChatMemoryRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Calls the real model, so it is left out of the normal test run. This is the
 * path the main agent uses: the conversation is read back from the shared
 * JDBC chat memory, with the messages deserialized by Spring AI.
 *
 * <pre>
 * TITLE_AGENT_LIVE=true OPENAI_API_KEY=... OPENAI_BASE_URL=... OPENAI_MODEL=... \
 *     mvn test -Dtest=ConversationTitleLiveIT
 * </pre>
 */
// The test profile sets a dummy key; this test needs the real one from the environment.
@SpringBootTest(properties = "spring.ai.openai.api-key=${OPENAI_API_KEY}")
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "TITLE_AGENT_LIVE", matches = "true")
class ConversationTitleLiveIT extends IsolatedDatabaseTest {

    @Autowired
    private ConversationTitleService service;

    @Autowired
    private ChatMemoryRepository chatMemory;

    @Test
    void titlesAConversationReadBackFromTheSharedChatMemory() {
        String conversationId = UUID.randomUUID().toString();
        chatMemory.saveAll(conversationId, List.<Message>of(
                new UserMessage("我们的 Spring AI 应用调用中转站一直报 400 invalid JSON request body，用 curl 直接发同样的 JSON 却没问题，怎么排查？"),
                new AssistantMessage("通常是 JDK HttpClient 在明文 http 上自动升级 HTTP/2 并使用分块传输导致的。换成 SimpleClientHttpRequestFactory 并声明 Content-Length 试试。"),
                new UserMessage("400 消失了，但请求有时候会卡住十几分钟"),
                new AssistantMessage("大概率是走了系统代理。给 requestFactory 设置 Proxy.NO_PROXY 直连，并把读超时调大。")));

        long started = System.nanoTime();
        ConversationTitle title = service.titleAfterTurn(conversationId).orElseThrow();
        Duration elapsed = Duration.ofNanos(System.nanoTime() - started);

        System.out.printf("LIVE title='%s' source=%s model=%s elapsed=%dms%n", title.title(), title.source(),
                title.model(), elapsed.toMillis());
        assertThat(title.source()).isEqualTo(TitleSource.MODEL);
        assertThat(title.title()).isNotBlank().doesNotContain("<think>").doesNotContain("\n");
        assertThat(title.messageCount()).isEqualTo(4);
        assertThat(service.find(conversationId)).contains(title);
    }

}
