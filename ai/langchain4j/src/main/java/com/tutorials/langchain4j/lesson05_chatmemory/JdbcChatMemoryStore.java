package com.tutorials.langchain4j.lesson05_chatmemory;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.regex.Pattern;

import javax.sql.DataSource;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ChatMessageDeserializer;
import dev.langchain4j.data.message.ChatMessageSerializer;
import dev.langchain4j.store.memory.chat.ChatMemoryStore;

/**
 * Lesson 05: a {@link ChatMemoryStore} on PostgreSQL through plain JDBC.
 *
 * <p>One row per conversation, the messages as one JSONB document. An upsert replaces the whole
 * list, which matches the store contract. The memory id is stored with {@code toString()}, so use
 * ids with a stable string form (a user id, a UUID), never an object with the default toString.
 *
 * <p>Author: Animesh Kumar Dubey
 */
public final class JdbcChatMemoryStore implements ChatMemoryStore {

    private static final Pattern SAFE_NAME = Pattern.compile("[a-z_][a-z0-9_]*");

    private final DataSource dataSource;
    private final String table;

    /**
     * @param table table name; validated because it is concatenated into SQL (identifiers cannot be bound)
     */
    public JdbcChatMemoryStore(DataSource dataSource, String table) {
        if (!SAFE_NAME.matcher(table).matches()) {
            throw new IllegalArgumentException("unsafe table name: " + table);
        }
        this.dataSource = dataSource;
        this.table = table;
    }

    /** Creates the table if missing (idempotent). */
    public JdbcChatMemoryStore createTable() {
        execute("CREATE TABLE IF NOT EXISTS " + table
                + " (memory_id TEXT PRIMARY KEY, messages JSONB NOT NULL, updated_at TIMESTAMPTZ NOT NULL DEFAULT now())");
        return this;
    }

    /** Drops the table (tests clean up after themselves). */
    public void dropTable() {
        execute("DROP TABLE IF EXISTS " + table);
    }

    @Override
    public List<ChatMessage> getMessages(Object memoryId) {
        String sql = "SELECT messages::text FROM " + table + " WHERE memory_id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, memoryId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? ChatMessageDeserializer.messagesFromJson(rs.getString(1)) : List.of();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("cannot read chat memory " + memoryId, e);
        }
    }

    @Override
    public void updateMessages(Object memoryId, List<ChatMessage> messages) {
        String sql = "INSERT INTO " + table + " (memory_id, messages) VALUES (?, ?::jsonb) "
                + "ON CONFLICT (memory_id) DO UPDATE SET messages = EXCLUDED.messages, updated_at = now()";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, memoryId.toString());
            ps.setString(2, ChatMessageSerializer.messagesToJson(messages));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("cannot write chat memory " + memoryId, e);
        }
    }

    @Override
    public void deleteMessages(Object memoryId) {
        String sql = "DELETE FROM " + table + " WHERE memory_id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, memoryId.toString());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("cannot delete chat memory " + memoryId, e);
        }
    }

    private void execute(String sql) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(sql, e);
        }
    }
}
