package com.example.conversationtitle.store;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.lang.Nullable;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * One row per conversation in the {@code conversation_title} table.
 *
 * <p>
 * The SQL sticks to syntax that H2, MySQL and PostgreSQL all accept. An upsert
 * is an UPDATE followed by an INSERT when nothing matched, because none of the
 * three shares an upsert statement. Timestamps are epoch milliseconds so no
 * driver or session time zone can shift them.
 */
@Repository
public class ConversationTitleStore {

    private static final String COLUMNS = "conversation_id, title, source, message_count, model, created_at, updated_at";

    private static final String SELECT = "SELECT %s FROM conversation_title".formatted(COLUMNS);

    private static final String UPDATE = """
            UPDATE conversation_title
            SET title = ?, source = ?, message_count = ?, model = ?, updated_at = ?
            WHERE conversation_id = ?
            """;

    private static final String INSERT = """
            INSERT INTO conversation_title (%s)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """.formatted(COLUMNS);

    private final JdbcClient jdbc;

    public ConversationTitleStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts the title, or replaces the existing one. The row keeps its
     * original {@code createdAt}.
     */
    @Transactional
    public ConversationTitle upsert(ConversationTitle title) {
        long createdAt = jdbc.sql("SELECT created_at FROM conversation_title WHERE conversation_id = ?")
                .param(title.conversationId()).query(Long.class).optional()
                .orElse(title.createdAt().toEpochMilli());
        ConversationTitle row = new ConversationTitle(title.conversationId(), title.title(), title.source(),
                title.messageCount(), title.model(), Instant.ofEpochMilli(createdAt), title.updatedAt());

        if (update(row) == 0) {
            try {
                insert(row);
            }
            catch (DuplicateKeyException ex) {
                // Another thread inserted the same conversation between the
                // SELECT and the INSERT: overwrite it instead.
                update(row);
            }
        }
        return row;
    }

    public Optional<ConversationTitle> find(String conversationId) {
        return jdbc.sql(SELECT + " WHERE conversation_id = ?").param(conversationId)
                .query(ConversationTitleStore::map).optional();
    }

    public void delete(String conversationId) {
        jdbc.sql("DELETE FROM conversation_title WHERE conversation_id = ?").param(conversationId).update();
    }

    /**
     * Latest titles first, optionally filtered by a case-insensitive substring
     * of the title. {@code %} and {@code _} in the query match literally.
     */
    public List<ConversationTitle> search(@Nullable String query, int limit) {
        boolean filtered = query != null && !query.isBlank();
        String filter = filtered ? " WHERE LOWER(title) LIKE ? ESCAPE '!'" : "";
        String sql = SELECT + filter + " ORDER BY updated_at DESC, conversation_id ASC LIMIT ?";
        JdbcClient.StatementSpec statement = jdbc.sql(sql);
        if (filtered) {
            String pattern = "%" + escapeLike(query.strip().toLowerCase(Locale.ROOT)) + "%";
            statement = statement.param(pattern);
        }
        return statement.param(limit).query(ConversationTitleStore::map).list();
    }

    private int update(ConversationTitle row) {
        return jdbc.sql(UPDATE)
                .params(row.title(), row.source().name(), row.messageCount(), row.model(),
                        row.updatedAt().toEpochMilli(), row.conversationId())
                .update();
    }

    private int insert(ConversationTitle row) {
        return jdbc.sql(INSERT)
                .params(row.conversationId(), row.title(), row.source().name(), row.messageCount(), row.model(),
                        row.createdAt().toEpochMilli(), row.updatedAt().toEpochMilli())
                .update();
    }

    private static ConversationTitle map(ResultSet rs, int rowNum) throws SQLException {
        return new ConversationTitle(rs.getString("conversation_id"), rs.getString("title"),
                TitleSource.valueOf(rs.getString("source")), rs.getInt("message_count"), rs.getString("model"),
                Instant.ofEpochMilli(rs.getLong("created_at")), Instant.ofEpochMilli(rs.getLong("updated_at")));
    }

    /** '!' is the ESCAPE character of the LIKE clause above. */
    static String escapeLike(String query) {
        return query.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

}
