package com.promptlab.context;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.auth.AuthUser;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.common.PageResponse;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

/** Conversation threads are private to their owner and provider-neutral: no provider is stored on the thread. */
@Service
public class ThreadService {
    public record Thread(long id, String title, String summary, OffsetDateTime summaryUpdatedAt, Long projectId, String projectName,
                         boolean archived, long messageCount, String lastModel, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record Message(long id, long threadId, String role, String content, String status, String errorMessage, Long modelId,
                          String providerCode, String modelIdentifier, boolean demo, String source, String externalClient,
                          Integer latencyMs, JsonNode contextSummary, OffsetDateTime createdAt) {}

    private final JdbcClient jdbc;

    public ThreadService(JdbcClient jdbc) { this.jdbc = jdbc; }

    static final RowMapper<Message> MESSAGE = (rs, i) -> new Message(rs.getLong("id"), rs.getLong("thread_id"), rs.getString("role"),
            rs.getString("content"), rs.getString("status"), rs.getString("error_message"), (Long) rs.getObject("model_id"),
            rs.getString("provider_code"), rs.getString("model_identifier"), rs.getBoolean("is_demo"), rs.getString("source"),
            rs.getString("external_client"), (Integer) rs.getObject("latency_ms"),
            Optional.ofNullable(rs.getString("context_summary")).map(Jsons::read).orElse(null),
            rs.getObject("created_at", OffsetDateTime.class));

    private static final String THREAD_SELECT = """
            SELECT t.*, p.name AS project_name,
              (SELECT count(*) FROM conversation_messages m WHERE m.thread_id = t.id) AS message_count,
              (SELECT m.model_identifier FROM conversation_messages m WHERE m.thread_id = t.id AND m.role = 'ASSISTANT'
                 AND m.status = 'COMPLETE' ORDER BY m.id DESC LIMIT 1) AS last_model
            FROM conversation_threads t LEFT JOIN projects p ON p.id = t.project_id
            """;

    static final RowMapper<Thread> THREAD = (rs, i) -> new Thread(rs.getLong("id"), rs.getString("title"), rs.getString("summary"),
            rs.getObject("summary_updated_at", OffsetDateTime.class), (Long) rs.getObject("project_id"), rs.getString("project_name"),
            rs.getBoolean("archived"), rs.getLong("message_count"), rs.getString("last_model"),
            rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class));

    public Thread requireOwned(AuthUser u, long threadId) {
        return jdbc.sql(THREAD_SELECT + " WHERE t.id = ? AND t.owner_id = ?").param(threadId).param(u.id()).query(THREAD).optional()
                .orElseThrow(() -> ApiException.notFound("Thread"));
    }

    public PageResponse<Thread> list(AuthUser u, String q, Long projectId, boolean includeArchived, Integer page, Integer size) {
        int p = PageResponse.clampPage(page), s = PageResponse.clampSize(size);
        StringBuilder where = new StringBuilder(" WHERE t.owner_id = :uid ");
        Map<String, Object> params = new HashMap<>();
        params.put("uid", u.id());
        if (!includeArchived) where.append(" AND NOT t.archived ");
        if (projectId != null) { where.append(" AND t.project_id = :pid "); params.put("pid", projectId); }
        if (q != null && !q.isBlank()) { where.append(" AND (t.title ILIKE :q OR t.summary ILIKE :q) "); params.put("q", "%" + q.trim() + "%"); }
        long total = jdbc.sql("SELECT count(*) FROM conversation_threads t " + where).params(params).query(Long.class).single();
        List<Thread> items = jdbc.sql(THREAD_SELECT + where + " ORDER BY t.updated_at DESC, t.id DESC LIMIT :lim OFFSET :off")
                .params(params).param("lim", s).param("off", p * s).query(THREAD).list();
        return PageResponse.of(items, p, s, total);
    }

    @Transactional
    public Thread create(AuthUser u, String title, Long projectId, MemoryAccess access) {
        String t = title == null || title.isBlank() ? "New conversation" : title.trim();
        if (t.length() > 200) throw ApiException.badRequest("Title is limited to 200 characters");
        if (projectId != null) access.requireProjectMember(u, projectId);
        long id = jdbc.sql("INSERT INTO conversation_threads (owner_id, project_id, title) VALUES (?,?,?) RETURNING id")
                .param(u.id()).param(projectId).param(t).query(Long.class).single();
        return requireOwned(u, id);
    }

    @Transactional
    public Thread update(AuthUser u, long id, String title, Boolean archived, Long projectId, boolean setProject, MemoryAccess access) {
        requireOwned(u, id);
        if (title != null) {
            if (title.isBlank() || title.length() > 200) throw ApiException.badRequest("Title must be 1-200 characters");
            jdbc.sql("UPDATE conversation_threads SET title = ? WHERE id = ?").param(title.trim()).param(id).update();
        }
        if (archived != null) jdbc.sql("UPDATE conversation_threads SET archived = ? WHERE id = ?").param(archived).param(id).update();
        if (setProject) {
            if (projectId != null) access.requireProjectMember(u, projectId);
            jdbc.sql("UPDATE conversation_threads SET project_id = ? WHERE id = ?").param(projectId).param(id).update();
        }
        jdbc.sql("UPDATE conversation_threads SET updated_at = now() WHERE id = ?").param(id).update();
        return requireOwned(u, id);
    }

    /** User-maintained summary. Editing it never calls a model. */
    @Transactional
    public Thread updateSummary(AuthUser u, long id, String summary) {
        requireOwned(u, id);
        String s = summary == null ? "" : summary.trim();
        if (s.length() > 4000) throw ApiException.badRequest("Summary is limited to 4000 characters");
        jdbc.sql("UPDATE conversation_threads SET summary = ?, summary_updated_at = now(), updated_at = now() WHERE id = ?")
                .param(s).param(id).update();
        return requireOwned(u, id);
    }

    public List<Message> messages(AuthUser u, long threadId, Integer limit, Long beforeId) {
        requireOwned(u, threadId);
        int lim = limit == null ? 200 : Math.max(1, Math.min(500, limit));
        List<Message> desc = jdbc.sql("SELECT * FROM conversation_messages WHERE thread_id = ? AND id < ? ORDER BY id DESC LIMIT ?")
                .param(threadId).param(beforeId == null ? Long.MAX_VALUE : beforeId).param(lim).query(MESSAGE).list();
        List<Message> asc = new ArrayList<>(desc);
        Collections.reverse(asc);
        return asc;
    }

    public Message message(long id) {
        return jdbc.sql("SELECT * FROM conversation_messages WHERE id = ?").param(id).query(MESSAGE).optional()
                .orElseThrow(() -> ApiException.notFound("Message"));
    }

    /** Loads a message and checks the caller owns its thread. */
    public Message requireOwnedMessage(AuthUser u, long messageId) {
        Message m = message(messageId);
        requireOwned(u, m.threadId());
        return m;
    }

    public long insertUserMessage(long threadId, String content, String source, String externalClient) {
        long id = jdbc.sql("INSERT INTO conversation_messages (thread_id, role, content, source, external_client) VALUES (?, 'USER', ?, ?, ?) RETURNING id")
                .param(threadId).param(content).param(source).param(externalClient).query(Long.class).single();
        touch(threadId);
        return id;
    }

    public long insertAssistantMessage(long threadId, String content, String status, String error, Long modelId, String provider,
                                       String modelIdentifier, boolean demo, String source, String externalClient, Integer latencyMs,
                                       Object contextSummary) {
        long id = jdbc.sql("""
                INSERT INTO conversation_messages (thread_id, role, content, status, error_message, model_id, provider_code, model_identifier,
                                                   is_demo, source, external_client, latency_ms, context_summary)
                VALUES (?, 'ASSISTANT', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING id""")
                .param(threadId).param(content).param(status).param(error).param(modelId).param(provider).param(modelIdentifier)
                .param(demo).param(source).param(externalClient).param(latencyMs).param(Jsons.jsonb(contextSummary))
                .query(Long.class).single();
        touch(threadId);
        return id;
    }

    /** Chat apps name a conversation after its first message; only an untouched default title is replaced. */
    public void autoTitle(long threadId, String firstMessage) {
        String t = firstMessage.replaceAll("\\s+", " ").trim();
        if (t.isEmpty()) return;
        if (t.length() > 60) {
            int cut = t.lastIndexOf(' ', 57);
            t = t.substring(0, cut > 30 ? cut : 57).trim() + "…";
        }
        jdbc.sql("""
                UPDATE conversation_threads SET title = ? WHERE id = ? AND title = 'New conversation'
                  AND (SELECT count(*) FROM conversation_messages WHERE thread_id = ? AND role = 'USER') = 1""")
                .param(t).param(threadId).param(threadId).update();
    }

    private void touch(long threadId) {
        jdbc.sql("UPDATE conversation_threads SET updated_at = now() WHERE id = ?").param(threadId).update();
    }

    /** Avoids a circular dependency between thread and memory services. */
    public interface MemoryAccess {
        void requireProjectMember(AuthUser u, long projectId);
    }
}
