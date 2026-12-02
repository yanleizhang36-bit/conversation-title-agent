package com.example.conversationtitle.store;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The store's SQL against H2 in its native mode and in its MySQL and
 * PostgreSQL compatibility modes. That is a syntax check only: the real
 * MySQL and PostgreSQL drivers were not exercised by this test.
 */
class ConversationTitleStoreTest {

    private static final Instant T0 = Instant.parse("2026-12-01T10:00:00Z");

    private static final AtomicInteger databaseCounter = new AtomicInteger();

    private JdbcTemplate jdbc;

    private TransactionTemplate tx;

    private ConversationTitleStore store;

    @ParameterizedTest
    @ValueSource(strings = { "REGULAR", "MySQL", "PostgreSQL" })
    void insertsThenUpdatesKeepingTheOriginalCreatedAt(String mode) {
        createStore(mode);

        ConversationTitle inserted = save(title("c1", "排查 400", TitleSource.MODEL, 2, T0));

        assertThat(inserted.createdAt()).isEqualTo(T0);
        assertThat(store.find("c1")).contains(inserted);

        Instant later = T0.plusSeconds(60);
        ConversationTitle updated = save(title("c1", "排查中转站 400 错误", TitleSource.MODEL, 12, later));

        assertThat(updated.createdAt()).isEqualTo(T0);
        assertThat(updated.updatedAt()).isEqualTo(later);
        assertThat(store.find("c1")).contains(updated);
        assertThat(rowCount()).isEqualTo(1L);
    }

    @ParameterizedTest
    @ValueSource(strings = { "REGULAR", "MySQL", "PostgreSQL" })
    void roundTripsEveryColumnType(String mode) {
        createStore(mode);

        ConversationTitle modelTitle = save(title("c1", "排查 400", TitleSource.MODEL, 12, T0));
        ConversationTitle fallbackTitle = save(title("c2", "新对话", TitleSource.FALLBACK, 2, T0.plusSeconds(1)));

        assertThat(store.find("c1")).contains(modelTitle);
        // A fallback title has no model: the NULL column comes back as null, not "".
        assertThat(store.find("c2")).contains(fallbackTitle);
        assertThat(fallbackTitle.model()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = { "REGULAR", "MySQL", "PostgreSQL" })
    void searchesBySubstringCaseInsensitivelyAndListsTheLatestFirst(String mode) {
        createStore(mode);
        save(title("a", "排查 Spring AI 中转站 400 错误", TitleSource.MODEL, 2, T0));
        save(title("b", "Spring Boot 升级到 4.2", TitleSource.MODEL, 2, T0.plusSeconds(10)));
        save(title("c", "MySQL 慢查询优化", TitleSource.MODEL, 2, T0.plusSeconds(20)));

        assertThat(store.search("spring ai", 10)).extracting(ConversationTitle::conversationId).containsExactly("a");
        assertThat(store.search("优化", 10)).extracting(ConversationTitle::conversationId).containsExactly("c");
        assertThat(store.search(null, 10)).extracting(ConversationTitle::conversationId).containsExactly("c", "b", "a");
        assertThat(store.search("  ", 10)).extracting(ConversationTitle::conversationId).containsExactly("c", "b", "a");
        assertThat(store.search("不存在的关键词", 10)).isEmpty();
        assertThat(store.search(null, 2)).hasSize(2);
        assertThat(store.search(null, 0)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "REGULAR", "MySQL", "PostgreSQL" })
    void treatsLikeWildcardsInTheQueryAsLiteralCharacters(String mode) {
        createStore(mode);
        save(title("a", "100% 完成", TitleSource.MODEL, 2, T0));
        save(title("b", "Sprint 规划", TitleSource.MODEL, 2, T0.plusSeconds(1)));
        save(title("c", "a_b 命名规范", TitleSource.MODEL, 2, T0.plusSeconds(2)));
        save(title("d", "axb 命名规范", TitleSource.MODEL, 2, T0.plusSeconds(3)));

        assertThat(store.search("%", 10)).extracting(ConversationTitle::conversationId).containsExactly("a");
        assertThat(store.search("_", 10)).extracting(ConversationTitle::conversationId).containsExactly("c");
        assertThat(store.search("!", 10)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = { "REGULAR", "MySQL", "PostgreSQL" })
    void deletesARow(String mode) {
        createStore(mode);
        save(title("a", "排查 400", TitleSource.MODEL, 2, T0));

        store.delete("a");

        assertThat(store.find("a")).isEmpty();
        // Deleting a conversation that never had a title is not an error.
        store.delete("never-existed");
    }

    @Test
    void theSchemaScriptIsIdempotent() {
        createStore("REGULAR");
        save(title("a", "排查 400", TitleSource.MODEL, 2, T0));

        // What every restart does: run schema.sql again.
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(jdbc.getDataSource());

        assertThat(store.find("a")).isPresent();
    }

    private void createStore(String mode) {
        JdbcDataSource dataSource = new JdbcDataSource();
        // DB_CLOSE_DELAY=-1 keeps the database alive for the whole JVM, so each
        // test method needs a database of its own.
        dataSource.setURL("jdbc:h2:mem:titles-" + mode + "-" + databaseCounter.incrementAndGet() + ";MODE=" + mode
                + ";DB_CLOSE_DELAY=-1");
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        store = new ConversationTitleStore(JdbcClient.create(dataSource));
    }

    /** Same wiring as in the application: the upsert runs inside a transaction. */
    private ConversationTitle save(ConversationTitle title) {
        return tx.execute(status -> store.upsert(title));
    }

    private Long rowCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM conversation_title", Long.class);
    }

    private static ConversationTitle title(String conversationId, String title, TitleSource source, int messageCount,
            Instant at) {
        return new ConversationTitle(conversationId, title, source, messageCount,
                source == TitleSource.MODEL ? "glm-5.3" : null, at, at);
    }

}
