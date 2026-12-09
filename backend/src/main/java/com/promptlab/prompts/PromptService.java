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

    public record Prompt(long id, String name, String description, String category, Status status, long ownerId, String ownerName,
                         Version currentVersion, boolean canEdit, boolean canExecute,
                         List<String> memoryTypes, boolean memoryWrite, String icon,
                         boolean personal, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
        public Prompt(long id, String name, String description, String category, Status status, long ownerId, String ownerName,
                      Version currentVersion, boolean canEdit, boolean canExecute,
                      List<String> memoryTypes, boolean memoryWrite, String icon,
                      OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, name, description, category, status, ownerId, ownerName, currentVersion, canEdit, canExecute,
                    memoryTypes, memoryWrite, icon, false, createdAt, updatedAt);
        }

        public Prompt(long id, String name, String description, String category, Status status, long ownerId, String ownerName,
                      Version currentVersion, boolean canEdit, boolean canExecute,
                      OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, name, description, category, status, ownerId, ownerName, currentVersion, canEdit, canExecute,
                    defaultMemoryTypesForCategory(category), true, defaultIconForCategory(category), false, createdAt, updatedAt);
        }
    }

    /**
     * Consumer-safe prompt view: never includes system instructions, prompt templates, change notes, or author details.
     */
    public record ConsumerPrompt(long id, String name, String description, String category, Status status, int versionNumber,
                                 List<PromptVariable> variables, String outputFormat, JsonNode outputSchema,
                                 boolean canExecute, List<String> memoryTypes, boolean memoryWrite, String icon,
                                 boolean personal, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
        public ConsumerPrompt(long id, String name, String description, String category, Status status, int versionNumber,
                              List<PromptVariable> variables, String outputFormat, JsonNode outputSchema,
                              boolean canExecute, List<String> memoryTypes, boolean memoryWrite, String icon,
                              OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, name, description, category, status, versionNumber, variables, outputFormat, outputSchema,
                    canExecute, memoryTypes, memoryWrite, icon, false, createdAt, updatedAt);
        }

        public ConsumerPrompt(long id, String name, String description, String category, Status status, int versionNumber,
                              List<PromptVariable> variables, String outputFormat, JsonNode outputSchema,
                              boolean canExecute, OffsetDateTime createdAt, OffsetDateTime updatedAt) {
            this(id, name, description, category, status, versionNumber, variables, outputFormat, outputSchema,
                    canExecute, defaultMemoryTypesForCategory(category), true, defaultIconForCategory(category), false, createdAt, updatedAt);
        }
    }

    /** Private personal assistant created by and visible strictly to one user. */
    public record PersonalAssistant(long id, String name, String description, String systemInstructions,
                                    List<String> memoryTypes, boolean memoryWrite,
                                    OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public static final Set<String> VALID_MEMORY_TYPES = Set.of(
            "PROFILE", "PREFERENCE", "WORK", "EDUCATION", "PERSONAL", "GOAL", "HEALTH", "FINANCE", "OTHER"
    );

    public static List<String> defaultMemoryTypesForCategory(String category) {
        if (category == null) return List.of("PROFILE", "PREFERENCE");
        return switch (category.trim().toLowerCase(Locale.ROOT)) {
            case "science" -> List.of("PROFILE", "PREFERENCE", "EDUCATION");
            case "personal", "personal life", "life" -> List.of("PROFILE", "PREFERENCE", "PERSONAL", "GOAL", "WORK");
            case "finance" -> List.of("PROFILE", "FINANCE", "WORK");
            default -> List.of("PROFILE", "PREFERENCE");
        };
    }

    public static String defaultIconForCategory(String category) {
        if (category == null) return "sparkles";
        return switch (category.trim().toLowerCase(Locale.ROOT)) {
            case "science" -> "flask";
            case "personal", "personal life", "life" -> "compass";
            case "finance" -> "wallet";
            default -> "sparkles";
        };
    }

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
        return list(u, q, status, null, page, size);
    }

    public PageResponse<Prompt> list(AuthUser u, String q, Status status, String category, Integer page, Integer size) {
        int p = PageResponse.clampPage(page), s = PageResponse.clampSize(size);
        StringBuilder where = new StringBuilder(" WHERE p.workspace_id = :ws AND p.personal_owner_id IS NULL ");
        Map<String, Object> params = new HashMap<>();
        params.put("ws", u.workspaceId());
        if (!canSeeDrafts(u)) where.append(" AND p.status = 'APPROVED' ");
        if (status != null) { where.append(" AND p.status = :status "); params.put("status", status.name()); }
        if (category != null && !category.isBlank()) {
            where.append(" AND lower(COALESCE(p.category, '')) = lower(:cat) ");
            params.put("cat", category.trim());
        }
        if (q != null && !q.isBlank()) {
            where.append(" AND (p.name ILIKE :q OR p.description ILIKE :q OR COALESCE(p.category, '') ILIKE :q) ");
            params.put("q", "%" + q.trim().replace("%", "\\%").replace("_", "\\_") + "%");
        }
        long total = jdbc.sql("SELECT count(*) FROM prompts p" + where).params(params).query(Long.class).single();
        List<Long> ids = jdbc.sql("SELECT p.id FROM prompts p" + where + " ORDER BY p.updated_at DESC, p.id DESC LIMIT :lim OFFSET :off")
                .params(params).param("lim", s).param("off", p * s).query(Long.class).list();
        return PageResponse.of(ids.stream().map(id -> get(u, id)).toList(), p, s, total);
    }

    public PageResponse<ConsumerPrompt> listConsumer(AuthUser u, String q, Status status, String category, Integer page, Integer size) {
        if (status != null && status != Status.APPROVED) {
            return PageResponse.of(List.of(), PageResponse.clampPage(page), PageResponse.clampSize(size), 0);
        }
        PageResponse<Prompt> res = list(u, q, Status.APPROVED, category, page, size);
        return PageResponse.of(res.items().stream().map(PromptService::toConsumerPrompt).toList(),
                res.page(), res.size(), res.total());
    }

    public List<ConsumerPrompt> listApprovedForAsk(AuthUser u, String q, String category) {
        if (!u.hasAny(Role.CONSUMER, Role.ADMIN, Role.PROMPT_CREATOR)) {
            throw ApiException.forbidden("You don't have permission to use Ask (requires Consumer, Prompt Creator, or Admin). Ask an admin to grant permission in Team & Roles.");
        }
        StringBuilder where = new StringBuilder(" WHERE p.workspace_id = :ws AND p.status = 'APPROVED' AND (p.personal_owner_id IS NULL OR p.personal_owner_id = :uid) ");
        Map<String, Object> params = new HashMap<>();
        params.put("ws", u.workspaceId());
        params.put("uid", u.id());
        if (category != null && !category.isBlank()) {
            where.append(" AND lower(COALESCE(p.category, '')) = lower(:cat) ");
            params.put("cat", category.trim());
        }
        if (q != null && !q.isBlank()) {
            where.append(" AND (p.name ILIKE :q OR p.description ILIKE :q OR COALESCE(p.category, '') ILIKE :q) ");
            params.put("q", "%" + q.trim().replace("%", "\\%").replace("_", "\\_") + "%");
        }
        List<Long> ids = jdbc.sql("SELECT p.id FROM prompts p" + where + " ORDER BY CASE WHEN p.personal_owner_id IS NOT NULL THEN 0 ELSE 1 END, COALESCE(p.category, 'zzz'), p.name ASC")
                .params(params).query(Long.class).list();
        return ids.stream().map(id -> toConsumerPrompt(get(u, id))).toList();
    }

    public ConsumerPrompt getConsumer(AuthUser u, long id) {
        return toConsumerPrompt(get(u, id));
    }

    public static ConsumerPrompt toConsumerPrompt(Prompt p) {
        Version v = p.currentVersion();
        return new ConsumerPrompt(
                p.id(),
                p.name(),
                p.description(),
                p.category(),
                p.status(),
                v == null ? 0 : v.versionNumber(),
                v == null ? List.of() : v.variables(),
                v == null ? "TEXT" : v.outputFormat(),
                v == null ? null : v.outputSchema(),
                p.canExecute(),
                p.memoryTypes(),
                p.memoryWrite(),
                p.icon(),
                p.personal(),
                p.createdAt(),
                p.updatedAt());
    }

    public Prompt get(AuthUser u, long id) {
        record Row(long id, String name, String description, String category, String status, long ownerId, String ownerName, Long versionId,
                   List<String> memoryTypes, boolean memoryWrite, String icon, Long personalOwnerId,
                   OffsetDateTime createdAt, OffsetDateTime updatedAt) {}
        Row r = jdbc.sql("""
                SELECT p.id, p.name, p.description, p.category, p.status, p.owner_id, u.display_name, p.current_version_id,
                       p.memory_types, p.memory_write, p.icon, p.personal_owner_id, p.created_at, p.updated_at
                FROM prompts p JOIN users u ON u.id = p.owner_id WHERE p.id = ? AND p.workspace_id = ?""")
                .param(id).param(u.workspaceId())
                .query((rs, i) -> {
                    java.sql.Array arr = rs.getArray(9);
                    List<String> memTypes = arr == null ? List.of() : Arrays.asList((String[]) arr.getArray());
                    return new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getLong(6),
                            rs.getString(7), (Long) rs.getObject(8), memTypes, rs.getBoolean(10), rs.getString(11),
                            (Long) rs.getObject(12),
                            rs.getObject(13, OffsetDateTime.class), rs.getObject(14, OffsetDateTime.class));
                })
                .optional().orElseThrow(() -> ApiException.notFound("Prompt"));
        boolean isPersonal = r.personalOwnerId() != null;
        if (isPersonal && !r.personalOwnerId().equals(u.id())) {
            throw ApiException.notFound("Prompt");
        }
        Status st = Status.valueOf(r.status());
        if (!isPersonal && st != Status.APPROVED && !canSeeDrafts(u)) throw ApiException.notFound("Prompt");
        Version v = r.versionId() == null ? null : version(r.versionId());
        boolean editable = isPersonal ? r.personalOwnerId().equals(u.id()) && st != Status.ARCHIVED : canEdit(u, st, r.ownerId());
        boolean executable = isPersonal ? r.personalOwnerId().equals(u.id()) && st != Status.ARCHIVED : canExecute(u, st, r.ownerId());
        return new Prompt(r.id(), r.name(), r.description(), r.category(), st, r.ownerId(), r.ownerName(), v,
                editable, executable,
                r.memoryTypes(), r.memoryWrite(), r.icon(), isPersonal, r.createdAt(), r.updatedAt());
    }

    public List<Version> versions(AuthUser u, long promptId) {
        if (u.isConsumerOnly()) {
            throw ApiException.forbidden("Consumers cannot view prompt internals or version history");
        }
        get(u, promptId);
        return jdbc.sql("SELECT * FROM prompt_versions WHERE prompt_id = ? ORDER BY version_number DESC").param(promptId).query(VERSION).list();
    }

    public Version version(long versionId) {
        return jdbc.sql("SELECT * FROM prompt_versions WHERE id = ?").param(versionId).query(VERSION).optional()
                .orElseThrow(() -> ApiException.notFound("Prompt version"));
    }

    public Version versionOf(AuthUser u, long promptId, int number) {
        Prompt p = get(u, promptId);
        if (u.isConsumerOnly() && p.currentVersion() != null && p.currentVersion().versionNumber() != number) {
            throw ApiException.forbidden("Consumers cannot view older prompt versions");
        }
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
        return create(u, name, description, null, content, changeNote, addressedFeedbackIds);
    }

    @Transactional
    public Prompt create(AuthUser u, String name, String description, String category, Content content, String changeNote,
                         List<Long> addressedFeedbackIds) {
        return create(u, name, description, category, content, changeNote, addressedFeedbackIds, null, null, null);
    }

    @Transactional
    public Prompt create(AuthUser u, String name, String description, String category, Content content, String changeNote,
                         List<Long> addressedFeedbackIds, List<String> memoryTypes, Boolean memoryWrite, String icon) {
        if (!canCreate(u)) {
            throw ApiException.forbidden("You don't have Prompt Creator access (requires Admin or Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
        Content c = normalize(content);
        String cat = cleanCategory(category);
        List<String> cleanMemTypes = memoryTypes == null
                ? defaultMemoryTypesForCategory(cat)
                : normalizeMemoryTypes(memoryTypes);
        boolean writeMem = memoryWrite == null || memoryWrite;
        String cleanIcon = cleanIcon(icon, cat);
        boolean dup = jdbc.sql("SELECT count(*) FROM prompts WHERE workspace_id = ? AND personal_owner_id IS NULL AND lower(name) = lower(?)")
                .param(u.workspaceId()).param(name.trim()).query(Long.class).single() > 0;
        if (dup) throw ApiException.conflict("A prompt with this name already exists");
        long id = jdbc.sql("""
                INSERT INTO prompts (workspace_id, owner_id, name, description, category, memory_types, memory_write, icon)
                VALUES (?,?,?,?,?, ARRAY(SELECT jsonb_array_elements_text(?::jsonb)), ?, ?) RETURNING id""")
                .param(u.workspaceId()).param(u.id()).param(name.trim()).param(description).param(cat)
                .param(Jsons.jsonb(cleanMemTypes)).param(writeMem).param(cleanIcon)
                .query(Long.class).single();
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
        return update(u, id, name, description, null, content, changeNote, false, null);
    }

    @Transactional
    public Prompt update(AuthUser u, long id, String name, String description, Content content, String changeNote,
                         boolean forceDraft, List<Long> addressedFeedbackIds) {
        return update(u, id, name, description, null, content, changeNote, forceDraft, addressedFeedbackIds);
    }

    @Transactional
    public Prompt update(AuthUser u, long id, String name, String description, String category, Content content, String changeNote,
                         boolean forceDraft, List<Long> addressedFeedbackIds) {
        return update(u, id, name, description, category, content, changeNote, forceDraft, addressedFeedbackIds, null, null, null);
    }

    @Transactional
    public Prompt update(AuthUser u, long id, String name, String description, String category, Content content, String changeNote,
                         boolean forceDraft, List<Long> addressedFeedbackIds,
                         List<String> memoryTypes, Boolean memoryWrite, String icon) {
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
        if (category != null) jdbc.sql("UPDATE prompts SET category = ? WHERE id = ?").param(cleanCategory(category)).param(id).update();
        if (memoryTypes != null) {
            jdbc.sql("UPDATE prompts SET memory_types = ARRAY(SELECT jsonb_array_elements_text(?::jsonb)) WHERE id = ?")
                    .param(Jsons.jsonb(normalizeMemoryTypes(memoryTypes))).param(id).update();
        }
        if (memoryWrite != null) {
            jdbc.sql("UPDATE prompts SET memory_write = ? WHERE id = ?").param(memoryWrite).param(id).update();
        }
        if (icon != null) {
            jdbc.sql("UPDATE prompts SET icon = ? WHERE id = ?").param(cleanIcon(icon, category != null ? category : p.category())).param(id).update();
        }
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

    /** Applies defaults, checks required variables (including {{profile.<field_key>}}) and declared field types, and renders templates. */
    public ResolvedPrompt resolve(AuthUser user, String system, String template, List<PromptVariable> declared, Map<String, String> rawValues) {
        Map<String, String> profileValues = user == null ? Map.of() : activeProfileValues(user.id());
        return resolve(system, template, declared, rawValues, profileValues);
    }

    public ResolvedPrompt resolve(String system, String template, List<PromptVariable> declared, Map<String, String> rawValues) {
        return resolve(system, template, declared, rawValues, Map.of());
    }

    public ResolvedPrompt resolve(String system, String template, List<PromptVariable> declared,
                                  Map<String, String> rawValues, Map<String, String> explicitProfileValues) {
        Map<String, String> values = new LinkedHashMap<>();
        if (rawValues != null) {
            rawValues.forEach((k, v) -> {
                if (v != null && v.length() > TemplateEngine.MAX_VALUE_CHARS)
                    throw ApiException.badRequest("Variable '" + k + "' exceeds " + TemplateEngine.MAX_VALUE_CHARS + " characters");
                values.put(k, v);
            });
        }
        Map<String, String> profileValues = new LinkedHashMap<>();
        if (explicitProfileValues != null) profileValues.putAll(explicitProfileValues);

        List<PromptVariable> decl = declared == null ? List.of() : declared;
        Set<String> optional = new HashSet<>();
        for (PromptVariable v : decl) {
            if ((values.get(v.name()) == null || values.get(v.name()).isBlank()) && v.defaultValue() != null && !v.defaultValue().isBlank())
                values.put(v.name(), v.defaultValue());
            if (!v.required()) optional.add(v.name());
            if (v.factKey() != null && !v.factKey().isBlank()) {
                String cur = values.get(v.name());
                if (cur != null && !cur.isBlank()) {
                    profileValues.putIfAbsent(v.factKey(), cur);
                } else if (profileValues.containsKey(v.factKey())) {
                    // Do not force explicit raw input when profile already supplies mapped variable; also support {{profile.key}} fallback
                    values.putIfAbsent(v.name(), profileValues.get(v.factKey()));
                }
            }
        }
        TemplateEngine.Resolution sys = TemplateEngine.render(system == null ? "" : system, values, optional, profileValues);
        TemplateEngine.Resolution usr = TemplateEngine.render(template, values, optional, profileValues);
        LinkedHashSet<String> missing = new LinkedHashSet<>(sys.missing());
        missing.addAll(usr.missing());
        for (PromptVariable v : decl) {
            if (v.required()) {
                String cur = values.get(v.name());
                if (cur == null || cur.isBlank()) missing.add(v.name());
            }
        }
        if (!missing.isEmpty()) {
            throw ApiException.badRequest("MISSING_VARIABLES", "Missing values for required variables: " + String.join(", ", missing),
                    missing.stream().map(m -> "{{" + m + "}} has no value").toList());
        }
        List<String> typeErrors = validateVariableTypes(decl, values);
        if (!typeErrors.isEmpty()) {
            throw ApiException.badRequest("INVALID_VARIABLE_VALUES", String.join("; ", typeErrors), typeErrors);
        }
        Map<String, String> used = new LinkedHashMap<>();
        for (String n : TemplateEngine.variablesIn(system, template)) used.put(n, values.getOrDefault(n, ""));
        for (String pk : TemplateEngine.profileKeysIn(system, template)) used.put("profile." + pk, profileValues.getOrDefault(pk, values.getOrDefault("profile." + pk, "")));
        for (PromptVariable v : decl) {
            String cur = values.get(v.name());
            if (cur != null && !cur.isBlank()) used.putIfAbsent(v.name(), cur);
        }
        return new ResolvedPrompt(sys.text(), usr.text(), used);
    }

    private Map<String, String> activeProfileValues(long userId) {
        if (jdbc == null) return Map.of();
        Map<String, String> map = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT key, type, text, value::text AS val
                FROM user_memories
                WHERE user_id = ? AND status = 'ACTIVE' AND clarity = 'CLEAR'""")
                .param(userId)
                .query((rs, rowNum) -> {
                    String key = rs.getString("key");
                    String type = rs.getString("type");
                    String rawText = rs.getString("text");
                    var mv = com.promptlab.memory.MemoryService.parseMemoryValueJson(rs.getString("val"));
                    if ("FINANCE".equalsIgnoreCase(type) || mv.amount() != null) {
                        String formatted = com.promptlab.finance.FinanceParser.formatValue(mv.toFactValue());
                        if (!formatted.isBlank()) map.put(key, formatted);
                    } else if (mv.text() != null && !mv.text().isBlank()) {
                        map.put(key, mv.text());
                    } else if (rawText != null && !rawText.isBlank()) {
                        map.put(key, rawText);
                    }
                    return null;
                }).list();
        return map;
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
            vars.put(v.name(), normalizeVariable(v));
        }
        for (String n : TemplateEngine.variablesIn(c.systemInstructions(), c.userTemplate()))
            vars.putIfAbsent(n, new PromptVariable(n, null, true, null));
        return new Content(c.systemInstructions() == null ? "" : c.systemInstructions(), c.userTemplate(),
                new ArrayList<>(vars.values()), fmt, schema);
    }

    private static PromptVariable normalizeVariable(PromptVariable v) {
        String rawType = v.type() == null || v.type().isBlank() ? null : v.type().trim().toUpperCase(Locale.ROOT);
        if (rawType != null && !PromptVariable.VALID_TYPES.contains(rawType)) {
            throw ApiException.badRequest("Invalid variable type '" + v.type() + "' for '" + v.name()
                    + "'. Use one of " + PromptVariable.VALID_TYPES);
        }
        List<String> cleanOpts = null;
        if ("SELECT".equals(rawType)) {
            cleanOpts = v.options() == null ? List.of() : v.options().stream()
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .distinct()
                    .toList();
            if (cleanOpts.isEmpty()) {
                throw ApiException.badRequest("Dropdown variable '" + v.name() + "' must define at least one option");
            }
        }
        String label = v.label() == null || v.label().isBlank() ? null : v.label().trim();
        if (label != null && label.length() > 120) label = label.substring(0, 120);
        String desc = v.description() == null || v.description().isBlank() ? null : v.description().trim();
        String factKey = v.factKey() == null || v.factKey().isBlank() ? null : v.factKey().trim().toLowerCase(Locale.ROOT);
        if (factKey != null && !factKey.matches("^[a-z][a-z0-9_.]{0,79}$")) {
            throw ApiException.badRequest("Invalid factKey '" + v.factKey() + "' for '" + v.name() + "'");
        }
        return new PromptVariable(v.name(), desc, v.required(), v.defaultValue(), label, rawType, cleanOpts, factKey);
    }

    private static List<String> validateVariableTypes(List<PromptVariable> declared, Map<String, String> values) {
        List<String> errors = new ArrayList<>();
        for (PromptVariable v : declared) {
            String raw = values.get(v.name());
            if (raw == null || raw.isBlank()) continue;
            String val = raw.trim();
            String label = v.effectiveLabel();
            switch (v.effectiveType()) {
                case "NUMBER" -> {
                    try {
                        new java.math.BigDecimal(val);
                    } catch (NumberFormatException ex) {
                        errors.add(label + " must be a valid number");
                    }
                }
                case "SELECT" -> {
                    List<String> opts = v.options();
                    if (opts != null && !opts.isEmpty() && !opts.contains(raw) && !opts.contains(val)) {
                        errors.add(label + " must be one of: " + String.join(", ", opts));
                    }
                }
                case "DATE" -> {
                    try {
                        java.time.LocalDate.parse(val);
                    } catch (java.time.format.DateTimeParseException ex) {
                        errors.add(label + " must be a valid date (YYYY-MM-DD)");
                    }
                }
                case "BOOLEAN" -> {
                    String lower = val.toLowerCase(Locale.ROOT);
                    if (!Set.of("true", "false", "yes", "no").contains(lower)) {
                        errors.add(label + " must be Yes or No");
                    }
                }
                default -> { /* TEXT and LONG_TEXT accept any string within MAX_VALUE_CHARS */ }
            }
        }
        return errors;
    }

    // ------------------------------------------------------------------ private consumer assistants (owner-only)

    public List<PersonalAssistant> listPersonalAssistants(AuthUser u) {
        if (!u.hasAny(Role.CONSUMER, Role.ADMIN, Role.PROMPT_CREATOR)) {
            throw ApiException.forbidden("Ask access required");
        }
        List<Long> ids = jdbc.sql("""
                SELECT p.id FROM prompts p
                WHERE p.workspace_id = ? AND p.personal_owner_id = ? AND p.status <> 'ARCHIVED'
                ORDER BY p.updated_at DESC, p.id DESC""")
                .param(u.workspaceId()).param(u.id()).query(Long.class).list();
        return ids.stream().map(id -> toPersonalAssistant(get(u, id))).toList();
    }

    @Transactional
    public PersonalAssistant createPersonalAssistant(AuthUser u, String name, String description,
                                                     String systemInstructions, List<String> memoryTypes,
                                                     Boolean memoryWrite) {
        if (!u.hasAny(Role.CONSUMER, Role.ADMIN, Role.PROMPT_CREATOR)) {
            throw ApiException.forbidden("Ask access required");
        }
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty() || cleanName.length() > 120) {
            throw ApiException.badRequest("Assistant name must be 1 to 120 characters");
        }
        String cleanSys = systemInstructions == null ? "" : systemInstructions.trim();
        if (cleanSys.isEmpty()) {
            throw ApiException.badRequest("System prompt is required");
        }
        boolean dup = jdbc.sql("SELECT count(*) FROM prompts WHERE personal_owner_id = ? AND lower(name) = lower(?)")
                .param(u.id()).param(cleanName).query(Long.class).single() > 0;
        if (dup) {
            throw ApiException.conflict("You already have a personal assistant named \"" + cleanName + "\"");
        }
        List<String> memTypes = memoryTypes == null
                ? List.of("PROFILE", "PREFERENCE", "WORK", "EDUCATION", "PERSONAL", "GOAL", "OTHER")
                : normalizeMemoryTypes(memoryTypes);
        boolean writeMem = memoryWrite == null || memoryWrite;
        String desc = description == null || description.isBlank() ? "Your private custom assistant" : description.trim();
        long id = jdbc.sql("""
                INSERT INTO prompts (workspace_id, owner_id, personal_owner_id, name, description, category, status, memory_types, memory_write, icon)
                VALUES (?,?,?,?,?,'Personal','APPROVED', ARRAY(SELECT jsonb_array_elements_text(?::jsonb)), ?, 'sparkles') RETURNING id""")
                .param(u.workspaceId()).param(u.id()).param(u.id()).param(cleanName).param(desc)
                .param(Jsons.jsonb(memTypes)).param(writeMem)
                .query(Long.class).single();
        Content c = new Content(cleanSys, "{{question}}",
                List.of(new PromptVariable("question", "Your message", true, null, "Your message", "LONG_TEXT", null)),
                "TEXT", null);
        long vid = insertVersion(id, 1, c, "Personal assistant created", u.id());
        jdbc.sql("UPDATE prompts SET current_version_id = ? WHERE id = ?").param(vid).param(id).update();
        return toPersonalAssistant(get(u, id));
    }

    @Transactional
    public PersonalAssistant updatePersonalAssistant(AuthUser u, long id, String name, String description,
                                                     String systemInstructions, List<String> memoryTypes,
                                                     Boolean memoryWrite) {
        Long owner = jdbc.sql("SELECT personal_owner_id FROM prompts WHERE id = ? AND workspace_id = ?")
                .param(id).param(u.workspaceId()).query(Long.class).optional().orElse(null);
        if (owner == null || !owner.equals(u.id())) {
            throw ApiException.notFound("Personal assistant");
        }
        Prompt cur = get(u, id);
        String cleanName = name == null || name.isBlank() ? cur.name() : name.trim();
        if (cleanName.length() > 120) {
            throw ApiException.badRequest("Assistant name must be at most 120 characters");
        }
        boolean dup = jdbc.sql("SELECT count(*) FROM prompts WHERE personal_owner_id = ? AND lower(name) = lower(?) AND id <> ?")
                .param(u.id()).param(cleanName).param(id).query(Long.class).single() > 0;
        if (dup) {
            throw ApiException.conflict("You already have another personal assistant named \"" + cleanName + "\"");
        }
        String cleanDesc = description == null ? cur.description() : description.trim();
        String cleanSys = systemInstructions == null || systemInstructions.isBlank()
                ? cur.currentVersion().systemInstructions()
                : systemInstructions.trim();
        List<String> cleanMem = memoryTypes == null ? cur.memoryTypes() : normalizeMemoryTypes(memoryTypes);
        boolean writeMem = memoryWrite == null ? cur.memoryWrite() : memoryWrite;

        jdbc.sql("""
                UPDATE prompts
                SET name = ?, description = ?, memory_types = ARRAY(SELECT jsonb_array_elements_text(?::jsonb)), memory_write = ?, updated_at = now()
                WHERE id = ? AND personal_owner_id = ?""")
                .param(cleanName).param(cleanDesc).param(Jsons.jsonb(cleanMem)).param(writeMem)
                .param(id).param(u.id()).update();

        Version v = cur.currentVersion();
        Content next = new Content(cleanSys, v.userTemplate(), v.variables(), v.outputFormat(), v.outputSchema());
        if (contentChanged(v, next)) {
            int nextNum = v.versionNumber() + 1;
            long vid = insertVersion(id, nextNum, next, "Updated personal assistant", u.id());
            jdbc.sql("UPDATE prompts SET current_version_id = ?, updated_at = now() WHERE id = ?").param(vid).param(id).update();
        }
        return toPersonalAssistant(get(u, id));
    }

    @Transactional
    public void deletePersonalAssistant(AuthUser u, long id) {
        int deleted = jdbc.sql("DELETE FROM prompts WHERE id = ? AND workspace_id = ? AND personal_owner_id = ?")
                .param(id).param(u.workspaceId()).param(u.id()).update();
        if (deleted == 0) {
            throw ApiException.notFound("Personal assistant");
        }
    }

    private static PersonalAssistant toPersonalAssistant(Prompt p) {
        return new PersonalAssistant(
                p.id(), p.name(), p.description(),
                p.currentVersion() == null ? "" : p.currentVersion().systemInstructions(),
                p.memoryTypes(), p.memoryWrite(), p.createdAt(), p.updatedAt());
    }

    private static String cleanCategory(String category) {
        if (category == null) return null;
        String t = category.trim();
        if (t.isEmpty()) return null;
        return t.length() > 80 ? t.substring(0, 80) : t;
    }

    private static List<String> normalizeMemoryTypes(List<String> memoryTypes) {
        List<String> out = new ArrayList<>();
        for (String t : memoryTypes) {
            if (t == null || t.isBlank()) continue;
            String upper = t.trim().toUpperCase(Locale.ROOT);
            if (!VALID_MEMORY_TYPES.contains(upper)) {
                throw ApiException.badRequest("Invalid memoryType '" + t + "'. Allowed: " + VALID_MEMORY_TYPES);
            }
            if (!out.contains(upper)) out.add(upper);
        }
        return out;
    }

    private static String cleanIcon(String icon, String category) {
        if (icon == null) return defaultIconForCategory(category);
        String t = icon.trim();
        if (t.isEmpty()) return null;
        return t.length() > 40 ? t.substring(0, 40) : t;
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
