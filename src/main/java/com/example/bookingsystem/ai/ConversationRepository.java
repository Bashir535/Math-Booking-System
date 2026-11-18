package com.example.bookingsystem.ai;

import static org.springframework.http.HttpStatus.*;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;

@Repository
public class ConversationRepository {
    public record Source(String title, String excerpt) {}

    public record ChatMessage(
            long id,
            String role,
            String content,
            @JsonIgnore String toolContext,
            List<Source> sources) {}

    public record Lease(UUID conversationId, UUID token) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public ConversationRepository(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public UUID conversation(long user) {
        jdbc.update(
                "INSERT INTO ai_conversations(id,user_id) VALUES(?,?) ON CONFLICT(user_id) DO"
                        + " NOTHING",
                UUID.randomUUID(),
                user);
        return jdbc.queryForObject(
                "SELECT id FROM ai_conversations WHERE user_id=?", UUID.class, user);
    }

    public Lease acquire(long user) {
        UUID id = conversation(user);
        UUID token = UUID.randomUUID();
        if (jdbc.update(
                        """
                        UPDATE ai_conversations SET busy_token=?,busy_until=CURRENT_TIMESTAMP+INTERVAL '5 minutes'
                                    WHERE id=? AND (busy_until IS NULL OR busy_until<CURRENT_TIMESTAMP)
                        """,
                        token,
                        id)
                != 1) {
            throw new ResponseStatusException(
                    CONFLICT, "Please wait for your current assistant request to finish.");
        }
        return new Lease(id, token);
    }

    public void release(Lease lease) {
        jdbc.update(
                "UPDATE ai_conversations SET busy_token=NULL,busy_until=NULL WHERE id=? AND"
                        + " busy_token=?",
                lease.conversationId(),
                lease.token());
    }

    public List<ChatMessage> messages(UUID conversation) {
        return jdbc.query(
                """
                SELECT * FROM (SELECT id,role,content,tool_context,sources FROM ai_messages
                WHERE conversation_id=? ORDER BY id DESC LIMIT 40) history ORDER BY id
                """,
                (r, n) ->
                        new ChatMessage(
                                r.getLong("id"),
                                r.getString("role"),
                                r.getString("content"),
                                r.getString("tool_context"),
                                readSources(r.getString("sources"))),
                conversation);
    }

    @Transactional
    public void append(
            UUID conversation, String user, String reply, String context, List<Source> sources) {
        jdbc.update(
                "INSERT INTO ai_messages(conversation_id,role,content) VALUES(?,'USER',?)",
                conversation,
                user);
        jdbc.update(
                "INSERT INTO ai_messages(conversation_id,role,content,tool_context,sources)"
                        + " VALUES(?,'ASSISTANT',?,?,?::jsonb)",
                conversation,
                reply,
                context,
                writeSources(sources));
        jdbc.update(
                """
                DELETE FROM ai_messages WHERE conversation_id=? AND id NOT IN
                (SELECT id FROM ai_messages WHERE conversation_id=? ORDER BY id DESC LIMIT 100)
                """,
                conversation,
                conversation);
    }

    @Transactional
    public void clear(UUID conversation) {
        jdbc.update("DELETE FROM ai_messages WHERE conversation_id=?", conversation);
        jdbc.update(
                "UPDATE ai_pending_actions SET consumed_at=CURRENT_TIMESTAMP WHERE"
                        + " conversation_id=? AND consumed_at IS NULL",
                conversation);
    }

    private List<Source> readSources(String text) {
        try {
            return json.readValue(text, new TypeReference<List<Source>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Invalid stored sources", e);
        }
    }

    private String writeSources(List<Source> sources) {
        try {
            return json.writeValueAsString(sources);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid sources", e);
        }
    }
}
