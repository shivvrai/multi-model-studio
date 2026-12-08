package com.promptlab.prompts;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.auth.AuthUser;
import com.promptlab.auth.Role;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.common.PageResponse;
import com.promptlab.json.JsonValidationService;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Service
public class PromptService {
    public enum Status { DRAFT, APPROVED, ARCHIVED }

    public record Version(long id, long promptId, int versionNumber, String systemInstructions, String userTemplate,
                          List<PromptVariable> variables, String outputFormat, JsonNode outputSchema, String changeNote,
                          long createdBy, OffsetDateTime createdAt) {}

    public record Prompt(long id, String name, String description, Status status, long ownerId, String ownerName,
                         Version currentVersion, boolean canEdit, boolean canExecute,
                         OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record Content(String systemInstructions, String userTemplate, List<PromptVariable> variables,
                          String outputFormat, JsonNode outputSchema) {}

    public record ResolvedPrompt(String system, String user, Map<String, String> values) {}

    private final JdbcClient jdbc;
    private final JsonValidationService json;

    public PromptService(JdbcClient jdbc, JsonValidationService json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    private static final RowMapper<Version> VERSION = (rs, i) -> new Version(rs.getLong("id"), rs.getLong("prompt_id"),
            rs.getInt("version_number"), rs.getString("system_instructions"), rs.getString("user_template"),
            readVars(rs.getString("variables")), rs.getString("output_format"),
            Optional.ofNullable(rs.getString("output_schema")).map(Jsons::read).orElse(null),
            rs.getString("change_note"), rs.getLong("created_by"), rs.getObject("created_at", OffsetDateTime.class));

    private static List<PromptVariable> readVars(String s) {
        try {
            return Jsons.MAPPER.readValue(s, new TypeReference<List<PromptVariable>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    // ------------------------------------------------------------------ permissions

    public boolean canCreate(AuthUser u) { return u.hasAny(Role.ADMIN, Role.PROMPT_CREATOR); }

    /**
     * ADMIN edits anything. PROMPT_WRITER edits any existing prompt that is not archived (the brief: "edit existing
     * prompts"). PROMPT_CREATOR edits the prompts they created. Every edit to the content creates a new version.
     */
    public boolean canEdit(AuthUser u, Status status, long ownerId) {
        if (u.isAdmin()) return true;
        if (status == Status.ARCHIVED) return false;
        if (u.has(Role.PROMPT_WRITER)) return true;
        return u.id() == ownerId && u.has(Role.PROMPT_CREATOR);
    }

    /** Consumers may only run APPROVED prompts; authors may test drafts they can edit; nobody runs ARCHIVED prompts. */
    public boolean canExecute(AuthUser u, Status status, long ownerId) {
        if (status == Status.ARCHIVED) return false;
        if (status == Status.APPROVED) return u.hasAny(Role.ADMIN, Role.PROMPT_CREATOR, Role.PROMPT_WRITER, Role.CONSUMER);
        return canEdit(u, status, ownerId);
    }

    /** ADMIN, or the PROMPT_CREATOR who owns the prompt, may approve, archive or restore it. */
    public boolean canChangeStatus(AuthUser u, long ownerId) {
        return u.isAdmin() || (u.id() == ownerId && u.has(Role.PROMPT_CREATOR));
    }

    public boolean canSeeDrafts(AuthUser u) { return u.hasAny(Role.ADMIN, Role.PROMPT_CREATOR, Role.PROMPT_WRITER, Role.ANALYST); }

    // ------------------------------------------------------------------ queries

    public PageResponse<Prompt> list(AuthUser u, String q, Status status, Integer page, Integer size) {
        int p = PageResponse.clampPage(page), s = PageResponse.clampSize(size);
        StringBuilder where = new StringBuilder(" WHERE p.workspace_id = :ws ");
        Map<String, Object> params = new HashMap<>();
        params.put("ws", u.workspaceId());
        if (!canSeeDrafts(u)) where.append(" AND p.status = 'APPROVED' ");
        if (status != null) { where.append(" AND p.status = :status "); params.put("status", status.name()); }
        if (q != null && !q.isBlank()) {
            where.append(" AND (p.name ILIKE :q OR p.description ILIKE :q) ");
            params.put("q", "%" + q.trim().replace("%", "\\%").replace("_", "\\_") + "%");
        }
        long total = jdbc.sql("SELECT count(*) FROM prompts p" + where).params(params).query(Long.class).single();
        List<Long> ids = jdbc.sql("SELECT p.id FROM prompts p" + where + " ORDER BY p.updated_at DESC, p.id DESC LIMIT :lim OFFSET :off")
                .params(params).param("lim", s).param("off", p * s).query(Long.class).list();
        return PageResponse.of(ids.stream().map(id -> get(u, id)).toList(), p, s, total);
    }

    public Prompt get(AuthUser u, long id) {
        record Row(long id, String name, String description, String status, long ownerId, String ownerName, Long versionId,
                   OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
        Row r = jdbc.sql("""
                SELECT p.id, p.name, p.description, p.status, p.owner_id, u.display_name, p.current_version_id, p.created_at, p.updated_at
                FROM prompts p JOIN users u ON u.id = p.owner_id WHERE p.id = ? AND p.workspace_id = ?""")
                .param(id).param(u.workspaceId())
                .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                        rs.getString(6), (Long) rs.getObject(7), rs.getObject(8, OffsetDateTime.class), rs.getObject(9, OffsetDateTime.class)))
                .optional().orElseThrow(() -> ApiException.notFound("Prompt"));
        Status st = Status.valueOf(r.status());
        if (st != Status.APPROVED && !canSeeDrafts(u)) throw ApiException.notFound("Prompt");
        Version v = r.versionId() == null ? null : version(r.versionId());
        return new Prompt(r.id(), r.name(), r.description(), st, r.ownerId(), r.ownerName(), v,
                canEdit(u, st, r.ownerId()), canExecute(u, st, r.ownerId()), r.createdAt(), r.updatedAt());
    }

    public List<Version> versions(AuthUser u, long promptId) {
        get(u, promptId);
        return jdbc.sql("SELECT * FROM prompt_versions WHERE prompt_id = ? ORDER BY version_number DESC").param(promptId).query(VERSION).list();
    }

    public Version version(long versionId) {
        return jdbc.sql("SELECT * FROM prompt_versions WHERE id = ?").param(versionId).query(VERSION).optional()
                .orElseThrow(() -> ApiException.notFound("Prompt version"));
    }

    public Version versionOf(AuthUser u, long promptId, int number) {
        get(u, promptId);
        return jdbc.sql("SELECT * FROM prompt_versions WHERE prompt_id = ? AND version_number = ?").param(promptId).param(number)
                .query(VERSION).optional().orElseThrow(() -> ApiException.notFound("Prompt version " + number));
    }

    // ------------------------------------------------------------------ commands

    @Transactional
    public Prompt create(AuthUser u, String name, String description, Content content, String changeNote) {
        return create(u, name, description, content, changeNote, null);
    }

    @Transactional
    public Prompt create(AuthUser u, String name, String description, Content content, String changeNote,
                         List<Long> addressedFeedbackIds) {
        if (!canCreate(u)) {
            throw ApiException.forbidden("You don't have Prompt Creator access (requires Admin or Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
        Content c = normalize(content);
        boolean dup = jdbc.sql("SELECT count(*) FROM prompts WHERE workspace_id = ? AND lower(name) = lower(?)")
                .param(u.workspaceId()).param(name.trim()).query(Long.class).single() > 0;
        if (dup) throw ApiException.conflict("A prompt with this name already exists");
        long id = jdbc.sql("INSERT INTO prompts (workspace_id, owner_id, name, description) VALUES (?,?,?,?) RETURNING id")
                .param(u.workspaceId()).param(u.id()).param(name.trim()).param(description).query(Long.class).single();
        long vid = insertVersion(id, 1, c, changeNote == null ? "Initial version" : changeNote, u.id());
        jdbc.sql("UPDATE prompts SET current_version_id = ? WHERE id = ?").param(vid).param(id).update();
        markFeedbackAddressed(u, id, vid, addressedFeedbackIds);
        return get(u, id);
    }

    /**
     * Updates metadata in place and, if the content differs from the current version (or feedback is linked), appends a new immutable version.
     */
    @Transactional
    public Prompt update(AuthUser u, long id, String name, String description, Content content, String changeNote) {
        return update(u, id, name, description, content, changeNote, false, null);
    }

    @Transactional
    public Prompt update(AuthUser u, long id, String name, String description, Content content, String changeNote,
                         boolean forceDraft, List<Long> addressedFeedbackIds) {
        Prompt p = get(u, id);
        if (!p.canEdit()) {
            throw ApiException.forbidden("You don't have permission to edit this prompt (requires Admin, Prompt Writer, or owning Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
        if (p.status() == Status.ARCHIVED) throw ApiException.conflict("Archived prompts cannot be edited; restore to DRAFT first");
        jdbc.sql("SELECT id FROM prompts WHERE id = ? FOR UPDATE").param(id).query(Long.class).single();
        p = get(u, id);
        if (!p.canEdit()) {
            throw ApiException.forbidden("You don't have permission to edit this prompt (requires Admin, Prompt Writer, or owning Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
        if (p.status() == Status.ARCHIVED) throw ApiException.conflict("Archived prompts cannot be edited; restore to DRAFT first");
        if (name != null && !name.isBlank() && !name.trim().equals(p.name())) {
            boolean dup = jdbc.sql("SELECT count(*) FROM prompts WHERE workspace_id = ? AND lower(name) = lower(?) AND id <> ?")
                    .param(u.workspaceId()).param(name.trim()).param(id).query(Long.class).single() > 0;
            if (dup) throw ApiException.conflict("A prompt with this name already exists");
            jdbc.sql("UPDATE prompts SET name = ? WHERE id = ?").param(name.trim()).param(id).update();
        }
        if (description != null) jdbc.sql("UPDATE prompts SET description = ? WHERE id = ?").param(description).param(id).update();
        boolean hasFeedback = addressedFeedbackIds != null && !addressedFeedbackIds.isEmpty();
        boolean mustDraft = forceDraft || hasFeedback;
        if (mustDraft && !canCreate(u)) {
            throw ApiException.forbidden("You don't have Improvements access (requires Admin or Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
        if (content != null) {
            Content c = normalize(content);
            Version cur = p.currentVersion();
            if (cur == null || contentChanged(cur, c) || hasFeedback) {
                int next = jdbc.sql("SELECT COALESCE(MAX(version_number),0)+1 FROM prompt_versions WHERE prompt_id = ?")
                        .param(id).query(Integer.class).single();
                long vid = insertVersion(id, next, c, changeNote, u.id());
                jdbc.sql("UPDATE prompts SET current_version_id = ? WHERE id = ?").param(vid).param(id).update();
                // Approval covers the content that was reviewed. Writers or Improvements-driven drafts always go to DRAFT.
                if (p.status() == Status.APPROVED && (mustDraft || !canChangeStatus(u, p.ownerId())))
                    jdbc.sql("UPDATE prompts SET status = 'DRAFT' WHERE id = ?").param(id).update();
                markFeedbackAddressed(u, id, vid, addressedFeedbackIds);
            } else if (mustDraft && p.status() == Status.APPROVED) {
                jdbc.sql("UPDATE prompts SET status = 'DRAFT' WHERE id = ?").param(id).update();
            }
        } else if (hasFeedback && p.currentVersion() != null) {
            // metadata-only save that resolves feedback: record it against the version that is live now
            markFeedbackAddressed(u, id, p.currentVersion().id(), addressedFeedbackIds);
        }
        jdbc.sql("UPDATE prompts SET updated_at = now() WHERE id = ?").param(id).update();
        return get(u, id);
    }

    /**
     * Rolls back by copying an older version's content into a NEW version, so history stays immutable and the rollback
     * itself is visible. The same edit rules apply as for any save (writers send an approved prompt back to draft).
     */
    @Transactional
    public Prompt restoreVersion(AuthUser u, long id, int number, String note) {
        Prompt p = get(u, id);
        if (!p.canEdit()) {
            throw ApiException.forbidden("You don't have permission to roll back this prompt (requires Admin, Prompt Writer, or owning Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
        if (p.status() == Status.ARCHIVED) throw ApiException.conflict("Archived prompts cannot be edited; restore to DRAFT first");
        Version old = versionOf(u, id, number);
        Version cur = p.currentVersion();
        if (cur != null && cur.versionNumber() == number)
            throw ApiException.conflict("v" + number + " is already the current version");
        Content c = normalize(new Content(old.systemInstructions(), old.userTemplate(), old.variables(),
                old.outputFormat(), old.outputSchema()));
        if (cur != null && !contentChanged(cur, c))
            throw ApiException.conflict("v" + number + " has the same content as the current version v" + cur.versionNumber());
        String changeNote = "Rolled back to v" + number + (note == null || note.isBlank() ? "" : ": " + note.trim());
        if (changeNote.length() > 400) changeNote = changeNote.substring(0, 400);
        return update(u, id, null, null, c, changeNote, false, null);
    }

    private void markFeedbackAddressed(AuthUser u, long promptId, long versionId, List<Long> feedbackIds) {
        if (feedbackIds == null || feedbackIds.isEmpty()) return;
        if (!canCreate(u)) return;
        List<Long> clean = feedbackIds.stream().filter(Objects::nonNull).distinct().toList();
        if (clean.isEmpty()) return;
        jdbc.sql("""
                UPDATE compare_feedback
                SET addressed_by_prompt_id = :pid,
                    addressed_by_prompt_version_id = :vid,
                    addressed_at = now()
                WHERE workspace_id = :ws AND id IN (:ids)""")
                .param("pid", promptId).param("vid", versionId).param("ws", u.workspaceId()).param("ids", clean)
                .update();
    }

    @Transactional
    public Prompt setStatus(AuthUser u, long id, Status status) {
        Prompt p = get(u, id);
        boolean allowed = canChangeStatus(u, p.ownerId());
        if (!allowed) {
            throw ApiException.forbidden("You don't have permission to approve or archive this prompt (requires Admin or owning Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
        jdbc.sql("UPDATE prompts SET status = ?, updated_at = now() WHERE id = ?").param(status.name()).param(id).update();
        return get(u, id);
    }

    // ------------------------------------------------------------------ resolution

    /** Applies defaults, checks required variables and renders system + user templates. */
    public ResolvedPrompt resolve(String system, String template, List<PromptVariable> declared, Map<String, String> rawValues) {
        Map<String, String> values = new LinkedHashMap<>();
        if (rawValues != null) {
            rawValues.forEach((k, v) -> {
                if (v != null && v.length() > TemplateEngine.MAX_VALUE_CHARS)
                    throw ApiException.badRequest("Variable '" + k + "' exceeds " + TemplateEngine.MAX_VALUE_CHARS + " characters");
                values.put(k, v);
            });
        }
        Set<String> optional = new HashSet<>();
        for (PromptVariable v : declared == null ? List.<PromptVariable>of() : declared) {
            if ((values.get(v.name()) == null || values.get(v.name()).isBlank()) && v.defaultValue() != null && !v.defaultValue().isBlank())
                values.put(v.name(), v.defaultValue());
            if (!v.required()) optional.add(v.name());
        }
        TemplateEngine.Resolution sys = TemplateEngine.render(system == null ? "" : system, values, optional);
        TemplateEngine.Resolution usr = TemplateEngine.render(template, values, optional);
        LinkedHashSet<String> missing = new LinkedHashSet<>(sys.missing());
        missing.addAll(usr.missing());
        if (!missing.isEmpty()) {
            throw ApiException.badRequest("MISSING_VARIABLES", "Missing values for required variables: " + String.join(", ", missing),
                    missing.stream().map(m -> "{{" + m + "}} has no value").toList());
        }
        Map<String, String> used = new LinkedHashMap<>();
        for (String n : TemplateEngine.variablesIn(system, template)) used.put(n, values.getOrDefault(n, ""));
        return new ResolvedPrompt(sys.text(), usr.text(), used);
    }

    /** Variables used in the templates but not declared are added as required variables. */
    Content normalize(Content c) {
        if (c == null || c.userTemplate() == null || c.userTemplate().isBlank())
            throw ApiException.badRequest("userTemplate is required");
        String fmt = c.outputFormat() == null ? "TEXT" : c.outputFormat().toUpperCase();
        if (!fmt.equals("TEXT") && !fmt.equals("JSON")) throw ApiException.badRequest("outputFormat must be TEXT or JSON");
        JsonNode schema = c.outputSchema() == null || c.outputSchema().isNull() ? null : c.outputSchema();
        if (schema != null) {
            if (!fmt.equals("JSON")) throw ApiException.badRequest("An output schema requires outputFormat JSON");
            json.requireValidSchema(schema);
        }
        Map<String, PromptVariable> vars = new LinkedHashMap<>();
        for (PromptVariable v : c.variables() == null ? List.<PromptVariable>of() : c.variables()) {
            if (v.name() == null || !v.name().matches("^[A-Za-z_][A-Za-z0-9_]{0,63}$"))
                throw ApiException.badRequest("Invalid variable name: " + v.name());
            if (vars.containsKey(v.name())) throw ApiException.badRequest("Duplicate variable: " + v.name());
            vars.put(v.name(), v);
        }
        for (String n : TemplateEngine.variablesIn(c.systemInstructions(), c.userTemplate()))
            vars.putIfAbsent(n, new PromptVariable(n, null, true, null));
        return new Content(c.systemInstructions() == null ? "" : c.systemInstructions(), c.userTemplate(),
                new ArrayList<>(vars.values()), fmt, schema);
    }

    private boolean contentChanged(Version cur, Content c) {
        return !Objects.equals(cur.systemInstructions(), c.systemInstructions())
                || !Objects.equals(cur.userTemplate(), c.userTemplate())
                || !Objects.equals(cur.variables(), c.variables())
                || !Objects.equals(cur.outputFormat(), c.outputFormat())
                || !Objects.equals(cur.outputSchema(), c.outputSchema());
    }

    private long insertVersion(long promptId, int number, Content c, String note, long userId) {
        return jdbc.sql("""
                INSERT INTO prompt_versions (prompt_id, version_number, system_instructions, user_template, variables,
                                             output_format, output_schema, change_note, created_by)
                VALUES (?,?,?,?,?,?,?,?,?) RETURNING id""")
                .param(promptId).param(number).param(c.systemInstructions()).param(c.userTemplate())
                .param(Jsons.jsonb(c.variables())).param(c.outputFormat()).param(Jsons.json(c.outputSchema()))
                .param(note).param(userId).query(Long.class).single();
    }
}
