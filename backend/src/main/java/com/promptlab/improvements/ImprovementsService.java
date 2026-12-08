package com.promptlab.improvements;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.auth.Role;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.json.JsonValidationService;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.prompts.PromptService;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.ProviderException;
import com.promptlab.providers.ProviderGateway;
import com.promptlab.providers.ProviderRequest;
import com.promptlab.providers.ProviderResult;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * Feedback aggregation and draft prompt improvement workflow for ADMIN and PROMPT_CREATOR.
 */
@Service
public class ImprovementsService {
    private static final JsonNode SUGGEST_SCHEMA = Jsons.read("""
            {
              "type": "object",
              "required": ["systemInstructions", "userTemplate", "rationale"],
              "additionalProperties": false,
              "properties": {
                "systemInstructions": { "type": "string" },
                "userTemplate": { "type": "string" },
                "rationale": { "type": "string" }
              }
            }""");

    private final JdbcClient jdbc;
    private final PromptService prompts;
    private final ModelRegistryService models;
    private final ProviderGateway gateway;
    private final SettingsService settings;
    private final JsonValidationService json;
    private final com.promptlab.usage.UsageService usage;

    public ImprovementsService(JdbcClient jdbc, PromptService prompts, ModelRegistryService models,
                               ProviderGateway gateway, SettingsService settings, JsonValidationService json,
                               com.promptlab.usage.UsageService usage) {
        this.usage = usage;
        this.jdbc = jdbc;
        this.prompts = prompts;
        this.models = models;
        this.gateway = gateway;
        this.settings = settings;
        this.json = json;
    }

    public record FeedbackItem(long id, long sessionId, String sessionTitle, long turnId, long replyId,
                               Long experimentId, Long executionRunId,
                               long userId, String userName, int vote, String comment, String question,
                               String answerSnippet, boolean addressed, Long addressedByPromptId,
                               String addressedByPromptName, Long addressedByPromptVersionId,
                               Integer addressedByVersionNumber, OffsetDateTime addressedAt,
                               OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record FeedbackGroup(String groupKey, String promptKey, Long promptId, String promptName, String promptStatus,
                                String systemPrompt, long modelId, String providerCode, String modelIdentifier,
                                String modelDisplayName, long thumbsDownCount, long thumbsUpCount, long commentCount,
                                long unaddressedCount, OffsetDateTime latestAt, List<FeedbackItem> items) {}

    public record PromptOption(String key, Long promptId, String label, String systemPrompt) {}
    public record ModelOption(long modelId, String displayName, String providerCode, String modelIdentifier) {}

    public record ImprovementsResponse(List<FeedbackGroup> groups, List<PromptOption> promptOptions,
                                       List<ModelOption> modelOptions) {}

    public record SuggestFixResponse(String currentSystemInstructions, String suggestedSystemInstructions,
                                     String currentUserTemplate, String suggestedUserTemplate,
                                     String rationale, long modelId, String modelDisplayName, boolean demo,
                                     int inputTokens, int outputTokens) {}

    private static void requireAllowed(AuthUser u) {
        if (!u.hasAny(Role.ADMIN, Role.PROMPT_CREATOR)) {
            throw ApiException.forbidden("You don't have Improvements access (requires Admin or Prompt Creator). Ask an admin to grant permission in Team & Roles.");
        }
    }

    private record RawRow(long id, long sessionId, String sessionTitle, long turnId, long replyId,
                          Long experimentId, Long executionRunId,
                          long userId, String userName, long modelId, String providerCode, String modelIdentifier,
                          String modelDisplayName, Long promptId, String promptName, String promptStatus,
                          String systemPromptSnapshot, String questionSnapshot, String answerSnapshot,
                          int vote, String comment, Long addressedByPromptId, String addressedByPromptName,
                          Long addressedByPromptVersionId, Integer addressedByVersionNumber, OffsetDateTime addressedAt,
                          OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    private static final RowMapper<RawRow> RAW_ROW = (rs, i) -> new RawRow(
            rs.getLong("id"),
            rs.getLong("session_id"),
            rs.getString("session_title"),
            rs.getLong("turn_id"),
            rs.getLong("reply_id"),
            (Long) rs.getObject("experiment_id"),
            (Long) rs.getObject("execution_run_id"),
            rs.getLong("user_id"),
            rs.getString("user_name"),
            rs.getLong("model_id"),
            rs.getString("provider_code"),
            rs.getString("model_identifier"),
            rs.getString("model_display_name"),
            (Long) rs.getObject("prompt_id"),
            rs.getString("prompt_name"),
            rs.getString("prompt_status"),
            rs.getString("system_prompt_snapshot"),
            rs.getString("question_snapshot"),
            rs.getString("answer_snapshot"),
            rs.getInt("vote"),
            rs.getString("comment"),
            (Long) rs.getObject("addressed_by_prompt_id"),
            rs.getString("addressed_by_prompt_name"),
            (Long) rs.getObject("addressed_by_prompt_version_id"),
            (Integer) rs.getObject("addressed_by_version_number"),
            rs.getObject("addressed_at", OffsetDateTime.class),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("updated_at", OffsetDateTime.class)
    );

    private static final String BASE_SELECT = """
            SELECT f.id, COALESCE(f.session_id, 0) AS session_id,
                   COALESCE(s.title, 'Ask: ' || ex.title, 'Experiment run') AS session_title,
                   COALESCE(f.turn_id, 0) AS turn_id, COALESCE(f.reply_id, 0) AS reply_id,
                   f.experiment_id, f.execution_run_id,
                   f.user_id, u.display_name AS user_name, f.model_id, m.provider_code, m.model_identifier,
                   m.display_name AS model_display_name, f.prompt_id, p.name AS prompt_name, p.status AS prompt_status,
                   f.system_prompt_snapshot, f.question_snapshot, f.answer_snapshot, f.vote, f.comment,
                   f.addressed_by_prompt_id, ap.name AS addressed_by_prompt_name,
                   f.addressed_by_prompt_version_id, apv.version_number AS addressed_by_version_number,
                   f.addressed_at, f.created_at, f.updated_at
            FROM compare_feedback f
            LEFT JOIN arena_sessions s ON s.id = f.session_id
            LEFT JOIN experiments ex ON ex.id = f.experiment_id
            JOIN users u ON u.id = f.user_id
            JOIN models m ON m.id = f.model_id
            LEFT JOIN prompts p ON p.id = f.prompt_id
            LEFT JOIN prompts ap ON ap.id = f.addressed_by_prompt_id
            LEFT JOIN prompt_versions apv ON apv.id = f.addressed_by_prompt_version_id""";

    public ImprovementsResponse list(AuthUser u, Long promptId, String promptFilter, Long modelId,
                                     LocalDate from, LocalDate to, boolean onlyUnaddressed) {
        requireAllowed(u);
        StringBuilder where = new StringBuilder(" WHERE f.workspace_id = :ws ");
        Map<String, Object> params = new HashMap<>();
        params.put("ws", u.workspaceId());

        if (promptId != null) {
            where.append(" AND f.prompt_id = :pid ");
            params.put("pid", promptId);
        } else if (promptFilter != null && !promptFilter.isBlank()) {
            if (promptFilter.startsWith("prompt:")) {
                try {
                    where.append(" AND f.prompt_id = :pid ");
                    params.put("pid", Long.parseLong(promptFilter.substring("prompt:".length())));
                } catch (NumberFormatException ignored) {
                    throw ApiException.badRequest("Invalid promptFilter");
                }
            } else if (promptFilter.equals("unlinked")) {
                where.append(" AND f.prompt_id IS NULL ");
            }
        }
        if (modelId != null) {
            where.append(" AND f.model_id = :mid ");
            params.put("mid", modelId);
        }
        if (from != null) {
            where.append(" AND f.created_at >= :fromTs ");
            params.put("fromTs", from.atStartOfDay(ZoneOffset.UTC).toOffsetDateTime());
        }
        if (to != null) {
            where.append(" AND f.created_at < :toTs ");
            params.put("toTs", to.plusDays(1).atStartOfDay(ZoneOffset.UTC).toOffsetDateTime());
        }
        if (onlyUnaddressed) {
            where.append(" AND f.addressed_at IS NULL ");
        }

        List<RawRow> rows = jdbc.sql(BASE_SELECT + where + " ORDER BY f.updated_at DESC, f.id DESC LIMIT 500")
                .params(params).query(RAW_ROW).list();

        // Filter out system:hash groups in memory when an ad-hoc system prompt filter was selected
        String sysHashFilter = promptId == null && promptFilter != null && promptFilter.startsWith("system:")
                ? promptFilter : null;

        Map<String, List<RawRow>> grouped = new LinkedHashMap<>();
        for (RawRow r : rows) {
            String pKey = promptKey(r);
            if (sysHashFilter != null && !sysHashFilter.equals(pKey)) continue;
            String gKey = pKey + "|model:" + r.modelId();
            grouped.computeIfAbsent(gKey, k -> new ArrayList<>()).add(r);
        }

        List<FeedbackGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<RawRow>> e : grouped.entrySet()) {
            List<RawRow> list = e.getValue();
            RawRow first = list.get(0);
            long down = list.stream().filter(x -> x.vote() == -1).count();
            long up = list.stream().filter(x -> x.vote() == 1).count();
            long comments = list.stream().filter(x -> x.comment() != null && !x.comment().isBlank()).count();
            long unaddressed = list.stream().filter(x -> x.addressedAt() == null && x.vote() == -1).count();
            OffsetDateTime latest = list.stream().map(RawRow::updatedAt).max(Comparator.naturalOrder()).orElse(first.updatedAt());
            List<FeedbackItem> items = list.stream().map(ImprovementsService::toItem).toList();
            groups.add(new FeedbackGroup(e.getKey(), promptKey(first), first.promptId(), first.promptName(),
                    first.promptStatus(), first.systemPromptSnapshot(), first.modelId(), first.providerCode(),
                    first.modelIdentifier(), first.modelDisplayName(), down, up, comments, unaddressed, latest, items));
        }
        groups.sort(Comparator.comparing(FeedbackGroup::latestAt).reversed());

        List<RawRow> allWorkspaceRows = jdbc.sql(BASE_SELECT + " WHERE f.workspace_id = :ws ORDER BY f.updated_at DESC LIMIT 500")
                .param("ws", u.workspaceId()).query(RAW_ROW).list();
        Map<String, PromptOption> pOpts = new LinkedHashMap<>();
        Map<Long, ModelOption> mOpts = new LinkedHashMap<>();
        for (RawRow r : allWorkspaceRows) {
            String pk = promptKey(r);
            pOpts.putIfAbsent(pk, new PromptOption(pk, r.promptId(),
                    r.promptName() != null ? r.promptName() : systemLabel(r.systemPromptSnapshot()),
                    r.systemPromptSnapshot()));
            mOpts.putIfAbsent(r.modelId(), new ModelOption(r.modelId(), r.modelDisplayName(),
                    r.providerCode(), r.modelIdentifier()));
        }
        return new ImprovementsResponse(groups, List.copyOf(pOpts.values()), List.copyOf(mOpts.values()));
    }

    public List<FeedbackItem> feedbackItems(AuthUser u, List<Long> ids, Long promptId) {
        requireAllowed(u);
        if (ids != null && !ids.isEmpty()) {
            List<Long> clean = ids.stream().filter(Objects::nonNull).distinct().toList();
            if (!clean.isEmpty()) {
                return jdbc.sql(BASE_SELECT + " WHERE f.workspace_id = :ws AND f.id IN (:ids) ORDER BY f.updated_at DESC, f.id DESC")
                        .param("ws", u.workspaceId()).param("ids", clean).query(RAW_ROW).list()
                        .stream().map(ImprovementsService::toItem).toList();
            }
        }
        if (promptId != null) {
            return jdbc.sql(BASE_SELECT + " WHERE f.workspace_id = :ws AND f.prompt_id = :pid ORDER BY f.updated_at DESC, f.id DESC LIMIT 100")
                    .param("ws", u.workspaceId()).param("pid", promptId).query(RAW_ROW).list()
                    .stream().map(ImprovementsService::toItem).toList();
        }
        return List.of();
    }

    public SuggestFixResponse suggestFix(AuthUser u, Long promptId, String currentSystem, String currentTemplate,
                                         long modelId, List<Long> feedbackIds) {
        requireAllowed(u);
        ModelInfo model = models.requireUsable(modelId);
        List<FeedbackItem> items = feedbackItems(u, feedbackIds, promptId);
        if (items.isEmpty()) {
            throw ApiException.badRequest("Select at least one feedback item before requesting a fix");
        }
        String sys = currentSystem == null ? "" : currentSystem;
        String tpl = currentTemplate == null ? "" : currentTemplate;
        if (promptId != null && (sys.isBlank() && tpl.isBlank())) {
            PromptService.Prompt p = prompts.get(u, promptId);
            if (p.currentVersion() != null) {
                if (sys.isBlank()) sys = p.currentVersion().systemInstructions();
                if (tpl.isBlank()) tpl = p.currentVersion().userTemplate();
            }
        }
        if (tpl.isBlank()) tpl = "{{question}}";

        StringBuilder fbText = new StringBuilder();
        for (int i = 0; i < Math.min(items.size(), 10); i++) {
            FeedbackItem it = items.get(i);
            fbText.append(i + 1).append(". Vote: ").append(it.vote() < 0 ? "Thumbs down" : "Thumbs up")
                    .append("\nQuestion: ").append(clip(it.question(), 400));
            if (it.comment() != null && !it.comment().isBlank()) {
                fbText.append("\nReviewer comment: ").append(it.comment());
            }
            if (!it.answerSnippet().isBlank()) {
                fbText.append("\nModel answer excerpt: ").append(clip(it.answerSnippet(), 350));
            }
            fbText.append("\n\n");
        }

        String advisorSystem = """
                You refine prompts based on human evaluation feedback.
                Preserve every existing {{variable}} placeholder in userTemplate and keep instructions clear and concise.
                Return a single JSON object with keys: systemInstructions, userTemplate, rationale.""";
        String advisorUser = "Current systemInstructions:\n" + (sys.isBlank() ? "(empty)" : sys)
                + "\n\nCurrent userTemplate:\n" + tpl
                + "\n\nUser feedback from Compare Chat:\n" + fbText
                + "\nPropose concrete revisions that directly address the feedback.";

        boolean demo = settings.executionMode(u.workspaceId()).equals("DEMO");
        int timeout = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        int maxOut = Math.min(model.maxOutputTokens(), 2000);
        ProviderRequest req = new ProviderRequest(model.providerCode(), model.modelIdentifier(), advisorSystem,
                List.of(ChatMessage.user(advisorUser)), "JSON", SUGGEST_SCHEMA, maxOut,
                model.supportsNativeJsonSchema(), model.supportsJsonMode(), 1, model.supportsEffort() ? "low" : null);
        ProviderResult res;
        try {
            res = gateway.call(req, demo, Duration.ofSeconds(timeout));
        } catch (ProviderException e) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY, "SUGGEST_FIX_FAILED",
                    model.displayName() + " could not suggest a fix: " + e.getMessage());
        }

        // a paid model call like any other: count it on Usage & Spend
        usage.recordOther(u.id(), model.id(), "PROMPT_IMPROVEMENT", res.usage());

        if (res.demo()) {
            return demoSuggestion(sys, tpl, items, model, res);
        }

        JsonValidationService.Result parsed = json.validate(res.text(), SUGGEST_SCHEMA);
        if (parsed.parsed() == null || !parsed.parsed().isObject()) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_GATEWAY, "SUGGEST_FIX_INVALID",
                    "The model returned an unreadable suggestion (expected JSON with systemInstructions, userTemplate, rationale)");
        }
        JsonNode node = parsed.parsed();
        String nextSys = node.path("systemInstructions").asText(sys);
        String nextTpl = node.path("userTemplate").asText(tpl);
        String rationale = node.path("rationale").asText("Revised based on reviewer feedback.");
        return new SuggestFixResponse(sys, nextSys, tpl, nextTpl, rationale, model.id(), model.displayName(), false,
                res.usage().inputTokens(), res.usage().outputTokens());
    }

    private static SuggestFixResponse demoSuggestion(String sys, String tpl, List<FeedbackItem> items,
                                                     ModelInfo model, ProviderResult res) {
        List<String> comments = items.stream()
                .map(FeedbackItem::comment)
                .filter(c -> c != null && !c.isBlank())
                .distinct()
                .limit(3)
                .toList();
        StringBuilder nextSys = new StringBuilder(sys == null ? "" : sys.strip());
        if (!nextSys.isEmpty()) nextSys.append("\n\n");
        nextSys.append("Quality guidelines from reviewer feedback:");
        if (comments.isEmpty()) {
            nextSys.append("\n- Give direct, accurate answers without unnecessary filler.");
            nextSys.append("\n- Verify key numbers, limits, and edge cases explicitly.");
        } else {
            for (String c : comments) {
                nextSys.append("\n- Address reviewer note: ").append(c);
            }
        }
        StringBuilder nextTpl = new StringBuilder(tpl == null || tpl.isBlank() ? "{{question}}" : tpl.strip());
        if (!nextTpl.toString().contains("Key requirements:")) {
            nextTpl.append("\n\nKeep your answer concise, accurate, and directly tied to the question.");
        }
        String rationale = "Simulated suggestion (" + model.displayName() + ") distilled from "
                + items.size() + " feedback item(s)"
                + (comments.isEmpty() ? "." : ": \"" + String.join("\"; \"", comments) + "\".");
        return new SuggestFixResponse(sys, nextSys.toString(), tpl, nextTpl.toString(), rationale,
                model.id(), model.displayName(), true, res.usage().inputTokens(), res.usage().outputTokens());
    }

    private static FeedbackItem toItem(RawRow r) {
        return new FeedbackItem(r.id(), r.sessionId(), r.sessionTitle(), r.turnId(), r.replyId(),
                r.experimentId(), r.executionRunId(), r.userId(),
                r.userName(), r.vote(), r.comment(), r.questionSnapshot(), clip(r.answerSnapshot(), 320),
                r.addressedAt() != null, r.addressedByPromptId(), r.addressedByPromptName(),
                r.addressedByPromptVersionId(), r.addressedByVersionNumber(), r.addressedAt(),
                r.createdAt(), r.updatedAt());
    }

    private static String promptKey(RawRow r) {
        if (r.promptId() != null) return "prompt:" + r.promptId();
        return "system:" + sha256Short(r.systemPromptSnapshot() == null ? "" : r.systemPromptSnapshot());
    }

    private static String systemLabel(String sys) {
        if (sys == null || sys.isBlank()) return "Ad-hoc compare (no system prompt)";
        String one = sys.replaceAll("\\s+", " ").trim();
        return "Ad-hoc: " + (one.length() > 48 ? one.substring(0, 45) + "..." : one);
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max - 3) + "...";
    }

    private static String sha256Short(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", hash[i]));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(input.hashCode());
        }
    }
}
