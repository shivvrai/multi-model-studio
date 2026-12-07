package com.promptlab.context;

import com.promptlab.auth.AuthUser;
import com.promptlab.common.ApiException;
import com.promptlab.common.PageResponse;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

/**
 * Durable memories, stored separately from chat history. Access rules:
 * USER = owner only; THREAD = owner of the thread only; PROJECT = project members (and admins);
 * WORKSPACE = readable by everyone in the workspace, created/edited/deleted by ADMIN only. Admins never read
 * another user's USER or THREAD memories.
 */
@Service
public class MemoryService {
    public enum Scope { USER, PROJECT, WORKSPACE, THREAD }
    public enum Category { PREFERENCE, PROJECT_FACT, DECISION, CONSTRAINT, OPEN_TASK, REFERENCE, NOTE }
    public enum Source { MANUAL, MESSAGE, COMMAND, MCP }

    public record Memory(long id, Scope scope, Category category, String content, boolean pinned, boolean active, Source source,
                         Long projectId, String projectName, Long threadId, Long sourceMessageId, long ownerId, String ownerName,
                         boolean canEdit, Double rank, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    private final JdbcClient jdbc;
    private final ThreadService threads;

    public MemoryService(JdbcClient jdbc, ThreadService threads) {
        this.jdbc = jdbc;
        this.threads = threads;
    }

    static final String SELECT = """
            SELECT m.*, u.display_name AS owner_name, p.name AS project_name %s AS rank
            FROM memories m JOIN users u ON u.id = m.owner_id LEFT JOIN projects p ON p.id = m.project_id
            """;

    /** SQL predicate selecting memories :uid may read. Needs params ws, uid, admin. */
    static final String VISIBLE = """
             m.workspace_id = :ws AND (
               (m.scope = 'USER' AND m.owner_id = :uid)
            OR (m.scope = 'WORKSPACE')
            OR (m.scope = 'PROJECT' AND (:admin OR m.project_id IN (SELECT project_id FROM project_members WHERE user_id = :uid)))
            OR (m.scope = 'THREAD' AND m.thread_id IN (SELECT id FROM conversation_threads WHERE owner_id = :uid)))
            """;

    private RowMapper<Memory> mapper(AuthUser u) {
        return (rs, i) -> {
            Scope scope = Scope.valueOf(rs.getString("scope"));
            long owner = rs.getLong("owner_id");
            boolean canEdit = scope == Scope.WORKSPACE
                    ? u.isAdmin()
                    : owner == u.id() || (u.isAdmin() && scope == Scope.PROJECT);
            Object rank = rs.getObject("rank");
            return new Memory(rs.getLong("id"), scope, Category.valueOf(rs.getString("category")), rs.getString("content"),
                    rs.getBoolean("pinned"), rs.getBoolean("active"), Source.valueOf(rs.getString("source")),
                    (Long) rs.getObject("project_id"), rs.getString("project_name"), (Long) rs.getObject("thread_id"),
                    (Long) rs.getObject("source_message_id"), owner, rs.getString("owner_name"), canEdit,
                    rank == null ? null : ((Number) rank).doubleValue(),
                    rs.getObject("created_at", OffsetDateTime.class), rs.getObject("updated_at", OffsetDateTime.class));
        };
    }

    private Map<String, Object> baseParams(AuthUser u) {
        Map<String, Object> p = new HashMap<>();
        p.put("ws", u.workspaceId());
        p.put("uid", u.id());
        p.put("admin", u.isAdmin());
        return p;
    }

    public Memory get(AuthUser u, long id) {
        return jdbc.sql(SELECT.formatted(", NULL::float8") + " WHERE m.id = :id AND " + VISIBLE)
                .params(baseParams(u)).param("id", id).query(mapper(u)).optional()
                .orElseThrow(() -> ApiException.notFound("Memory"));
    }

    public record SearchFilter(String q, Scope scope, Category category, Long projectId, Long threadId, Boolean pinned,
                               boolean includeInactive) {}

    public PageResponse<Memory> search(AuthUser u, SearchFilter f, Integer page, Integer size) {
        int p = PageResponse.clampPage(page), s = PageResponse.clampSize(size);
        Map<String, Object> params = baseParams(u);
        StringBuilder where = new StringBuilder(" WHERE " + VISIBLE);
        String rankExpr = ", NULL::float8";
        if (!f.includeInactive()) where.append(" AND m.active ");
        if (f.scope() != null) { where.append(" AND m.scope = :scope "); params.put("scope", f.scope().name()); }
        if (f.category() != null) { where.append(" AND m.category = :cat "); params.put("cat", f.category().name()); }
        if (f.projectId() != null) { where.append(" AND m.project_id = :pid "); params.put("pid", f.projectId()); }
        if (f.threadId() != null) { where.append(" AND m.thread_id = :tid "); params.put("tid", f.threadId()); }
        if (f.pinned() != null) { where.append(" AND m.pinned = :pinned "); params.put("pinned", f.pinned()); }
        String order = " ORDER BY m.pinned DESC, m.updated_at DESC, m.id DESC ";
        if (f.q() != null && !f.q().isBlank()) {
            params.put("q", f.q().trim());
            params.put("like", "%" + f.q().trim().replace("%", "\\%").replace("_", "\\_") + "%");
            where.append(" AND (m.search_vector @@ websearch_to_tsquery('english', :q) OR m.content ILIKE :like) ");
            rankExpr = ", ts_rank(m.search_vector, websearch_to_tsquery('english', :q))";
            order = " ORDER BY m.pinned DESC, rank DESC NULLS LAST, m.updated_at DESC, m.id DESC ";
        }
        long total = jdbc.sql("SELECT count(*) FROM memories m " + where).params(params).query(Long.class).single();
        List<Memory> items = jdbc.sql(SELECT.formatted(rankExpr) + where + order + " LIMIT :lim OFFSET :off")
                .params(params).param("lim", s).param("off", p * s).query(mapper(u)).list();
        return PageResponse.of(items, p, s, total);
    }

    /**
     * Memories relevant to a turn: active, readable, and in a scope that applies to this context
     * (own USER, WORKSPACE, PROJECT of the thread's project, THREAD of this thread). Pinned first, then
     * thread-scoped, then keyword relevance. Memories that match no keyword and are not pinned/thread-scoped are left out.
     */
    public List<Memory> relevant(AuthUser u, Long threadId, Long projectId, String text, int limit) {
        if (limit <= 0) return List.of();
        Map<String, Object> params = baseParams(u);
        params.put("tid", threadId == null ? -1L : threadId);
        params.put("pid", projectId == null ? -1L : projectId);
        String q = Keywords.orQuery(text);
        params.put("q", q == null ? "" : q);
        String rank = q == null ? ", 0::float8" : ", ts_rank(m.search_vector, to_tsquery('english', :q))";
        String sql = SELECT.formatted(rank) + " WHERE m.active AND " + VISIBLE + """
                 AND ((m.scope = 'USER') OR (m.scope = 'WORKSPACE') OR (m.scope = 'PROJECT' AND m.project_id = :pid)
                      OR (m.scope = 'THREAD' AND m.thread_id = :tid))
                """ + (q == null ? " AND (m.pinned OR m.thread_id = :tid) "
                : " AND (m.pinned OR m.thread_id = :tid OR m.search_vector @@ to_tsquery('english', :q)) ")
                + " ORDER BY m.pinned DESC, (m.thread_id = :tid) DESC NULLS LAST, rank DESC, m.updated_at DESC LIMIT :lim";
        return jdbc.sql(sql).params(params).param("lim", limit).query(mapper(u)).list();
    }

    @Transactional
    public Memory create(AuthUser u, Scope scope, Category category, String content, Long projectId, Long threadId,
                         boolean pinned, Source source, Long sourceMessageId) {
        if (scope == null || category == null) throw ApiException.badRequest("scope and category are required");
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) throw ApiException.badRequest("Memory content must not be empty");
        if (text.length() > 4000) throw ApiException.badRequest("Memory content is limited to 4000 characters");
        Long pid = null, tid = null;
        switch (scope) {
            case PROJECT -> {
                if (projectId == null) throw ApiException.badRequest("PROJECT memories need a projectId");
                requireProjectMember(u, projectId);
                pid = projectId;
            }
            case THREAD -> {
                if (threadId == null) throw ApiException.badRequest("THREAD memories need a threadId");
                threads.requireOwned(u, threadId);
                tid = threadId;
            }
            case WORKSPACE -> {
                if (!u.isAdmin())
                    throw ApiException.forbidden("You don't have Admin access to save WORKSPACE memories. Ask an admin to grant Admin access in Team & Roles.");
            }
            default -> { }
        }
        long id = jdbc.sql("""
                INSERT INTO memories (workspace_id, owner_id, scope, category, content, project_id, thread_id, pinned, source, source_message_id)
                VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id""")
                .param(u.workspaceId()).param(u.id()).param(scope.name()).param(category.name()).param(text)
                .param(pid).param(tid).param(pinned).param(source.name()).param(sourceMessageId)
                .query(Long.class).single();
        return get(u, id);
    }

    @Transactional
    public Memory update(AuthUser u, long id, String content, Category category, Boolean pinned, Boolean active) {
        Memory m = requireEditable(u, id);
        if (content != null) {
            String t = content.trim();
            if (t.isEmpty() || t.length() > 4000) throw ApiException.badRequest("Memory content must be 1-4000 characters");
            jdbc.sql("UPDATE memories SET content = ? WHERE id = ?").param(t).param(id).update();
        }
        if (category != null) jdbc.sql("UPDATE memories SET category = ? WHERE id = ?").param(category.name()).param(id).update();
        if (pinned != null) jdbc.sql("UPDATE memories SET pinned = ? WHERE id = ?").param(pinned).param(id).update();
        if (active != null) jdbc.sql("UPDATE memories SET active = ? WHERE id = ?").param(active).param(id).update();
        jdbc.sql("UPDATE memories SET updated_at = now() WHERE id = ?").param(m.id()).update();
        return get(u, id);
    }

    @Transactional
    public void delete(AuthUser u, long id) {
        requireEditable(u, id);
        jdbc.sql("DELETE FROM memories WHERE id = ?").param(id).update();
    }

    private Memory requireEditable(AuthUser u, long id) {
        Memory m = get(u, id);
        if (!m.canEdit()) {
            throw ApiException.forbidden(m.scope() == Scope.WORKSPACE
                    ? "You don't have Admin access to edit or delete WORKSPACE memories. Ask an admin to grant Admin access in Team & Roles."
                    : "Only the memory's owner (or an Admin, for project memories) can change it");
        }
        return m;
    }

    public void requireProjectMember(AuthUser u, long projectId) {
        boolean exists = jdbc.sql("SELECT count(*) FROM projects WHERE id = ? AND workspace_id = ?").param(projectId).param(u.workspaceId())
                .query(Long.class).single() > 0;
        if (!exists) throw ApiException.notFound("Project");
        if (u.isAdmin()) return;
        boolean member = jdbc.sql("SELECT count(*) FROM project_members WHERE project_id = ? AND user_id = ?").param(projectId).param(u.id())
                .query(Long.class).single() > 0;
        if (!member) throw ApiException.forbidden("You are not a member of this project");
    }
}
