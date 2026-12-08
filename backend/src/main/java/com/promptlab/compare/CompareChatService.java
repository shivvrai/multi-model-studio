package com.promptlab.compare;

import com.fasterxml.jackson.databind.JsonNode;
import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.auth.Role;
import com.promptlab.common.ApiException;
import com.promptlab.common.Jsons;
import com.promptlab.common.SseStreams;
import com.promptlab.evals.EvalService;
import com.promptlab.experiments.ExperimentService;
import com.promptlab.json.JsonValidationService;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.prompts.PromptService;
import com.promptlab.prompts.PromptVariable;
import com.promptlab.providers.*;
import com.promptlab.usage.UsageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Compare chat: a chatbot where every question goes to several models at once and each model keeps its own
 * conversation history. Answers are graded without a golden set, by a reference-free LLM judge ({@link CompareJudge})
 * and by the user's votes. Turns where the user picked the best answer form a golden set that can be exported to an
 * LLM eval suite, so future models can be regression-tested on real questions.
 *
 * <p>Sessions are private to their owner. ADMIN, PROMPT_CREATOR and PROMPT_WRITER can use it (consumers may only run
 * approved prompts, as in the playground).
 */
@Service
public class CompareChatService {
    private static final Logger log = LoggerFactory.getLogger(CompareChatService.class);

    public static final int MIN_MODELS = 2;
    public static final int MAX_MODELS = ExperimentService.MAX_MODELS;
    /**
     * Every earlier turn is re-sent as input tokens on each new question, for every model, so history is kept short:
     * the last few turns are enough for follow-up questions and keep input cost roughly flat as a chat grows.
     */
    static final int MAX_HISTORY_TURNS = 6;
    static final int MAX_HISTORY_CHARS = 24_000;
    /** Each earlier question and answer re-sent as history is clipped to this. */
    static final int MAX_HISTORY_ITEM_CHARS = 2_000;
    /** The new question is clipped to this before it is sent (it is stored in full). */
    static final int MAX_QUESTION_CHARS = 20_000;
    /** The judge only needs a one-sentence reason per answer and a short summary. */
    static final int JUDGE_MAX_OUTPUT_TOKENS = 1_000;
    /** Judging needs something to compare: with fewer finished answers no judge call is made. */
    static final int MIN_ANSWERS_TO_JUDGE = 2;
    static final String GOLDEN_PROMPT_NAME = "Compare chat golden set";
    static final String GOLDEN_CRITERIA = "The answer is correct and agrees with the reference answer on every key fact or conclusion. "
            + "Wording, length and format may differ. Missing or contradicting a key point is a failure.";

    private final JdbcClient jdbc;
    private final ModelRegistryService models;
    private final ProviderGateway gateway;
    private final UsageService usage;
    private final SettingsService settings;
    private final JsonValidationService json;
    private final PromptService prompts;
    private final EvalService evals;
    private final ExecutorService executor;

    public CompareChatService(JdbcClient jdbc, ModelRegistryService models, ProviderGateway gateway, UsageService usage,
                              SettingsService settings, JsonValidationService json, PromptService prompts, EvalService evals,
                              ExecutorService modelCallExecutor) {
        this.jdbc = jdbc;
        this.models = models;
        this.gateway = gateway;
        this.usage = usage;
        this.settings = settings;
        this.json = json;
        this.prompts = prompts;
        this.evals = evals;
        this.executor = modelCallExecutor;
    }

    // ------------------------------------------------------------------ API shapes

    public record Session(long id, long ownerId, String ownerName, String title, String systemPrompt, List<Long> modelIds,
                          Long judgeModelId, Long promptId, String promptName, Long promptVersionId,
                          boolean selfJudged, boolean archived, long turnCount, long goldenCount,
                          OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record Reply(long id, long turnId, long modelId, String providerCode, String modelIdentifier, String modelDisplayName,
                        String status, String content, String originalContent, boolean edited, OffsetDateTime editedAt,
                        String errorMessage, Integer latencyMs, Integer ttftMs, int attempt, boolean demo,
                        Integer judgeScore, String judgeReason, Integer userRating, String userComment, Map<String, Object> usage) {}

    public record Turn(long id, long sessionId, String question, boolean isManual, Long bestModelId, String goldenSource,
                       String goldenAnswer, OffsetDateTime goldenUpdatedAt, String judgeStatus, Long judgeModelId,
                       String judgePromptVersion, boolean selfJudged, Long judgeBestModelId, String judgeSummary,
                       String judgeError, Map<String, Object> judgeUsage, OffsetDateTime createdAt, List<Reply> replies) {}

    public record SessionDetail(Session session, List<ModelInfo> models, ModelInfo judgeModel, List<Turn> turns) {}

    public record ModelStats(long modelId, String providerCode, String modelIdentifier, String displayName, long answers,
                             long failed, Double avgLatencyMs, long inputTokens, long outputTokens, long totalTokens,
                             BigDecimal cost, Double avgJudgeScore, long judged, long judgeWins, long userBestPicks,
                             long thumbsUp, long thumbsDown, Double avgAnswerChars, boolean selfJudged) {}

    public record Stats(long sessions, long turns, long judgedTurns, long goldenTurns, long agreementTurns, Double judgeUserAgreement,
                        long judgeCalls, long judgeTokens, BigDecimal judgeCost, boolean selfJudged, List<ModelStats> models) {}

    public record GoldenItem(long turnId, long sessionId, String sessionTitle, List<String> earlierQuestions, String question,
                             Long bestModelId, String bestModelName, String goldenSource, boolean edited,
                             String originalContent, String referenceAnswer, Integer judgeScore, OffsetDateTime createdAt) {}

    public static boolean canUse(AuthUser u) { return u.hasAny(Role.ADMIN, Role.PROMPT_CREATOR, Role.PROMPT_WRITER); }

    private static void requireUse(AuthUser u) {
        if (!canUse(u)) throw ApiException.forbidden("You don't have Compare Chat access (requires Admin, Prompt Creator, or Prompt Writer). Ask an admin to grant permission in Team & Roles.");
    }

    // ------------------------------------------------------------------ row mapping

    private static final String SESSION_SELECT = """
            SELECT s.*, u.display_name AS owner_name, p.name AS prompt_name,
                   (SELECT count(*) FROM arena_turns t WHERE t.session_id = s.id AND NOT t.is_manual) AS turn_count,
                   (SELECT count(*) FROM arena_turns t WHERE t.session_id = s.id AND (t.best_model_id IS NOT NULL OR t.golden_answer IS NOT NULL)) AS golden_count
            FROM arena_sessions s
            JOIN users u ON u.id = s.owner_id
            LEFT JOIN prompts p ON p.id = s.prompt_id""";

    private static List<Long> ids(String jsonText) {
        List<Long> out = new ArrayList<>();
        JsonNode n = jsonText == null ? null : Jsons.read(jsonText);
        if (n != null && n.isArray()) for (JsonNode x : n) out.add(x.asLong());
        return out;
    }

    private static final RowMapper<Session> SESSION = (rs, i) -> {
        List<Long> mids = ids(rs.getString("model_ids"));
        Long jid = (Long) rs.getObject("judge_model_id");
        boolean selfJudged = jid != null && mids.contains(jid);
        return new Session(rs.getLong("id"), rs.getLong("owner_id"),
                rs.getString("owner_name"), rs.getString("title"), rs.getString("system_prompt"), mids,
                jid, (Long) rs.getObject("prompt_id"), rs.getString("prompt_name"), (Long) rs.getObject("prompt_version_id"),
                selfJudged, rs.getBoolean("archived"), rs.getLong("turn_count"),
                rs.getLong("golden_count"), rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    };

    private record ReplyRow(long id, long turnId, long modelId, String status, String content, String originalContent,
                            boolean edited, OffsetDateTime editedAt, String errorMessage, Integer latencyMs, Integer ttftMs,
                            int attempt, boolean demo, Integer judgeScore, String judgeReason, Integer userRating) {}

    private static final RowMapper<ReplyRow> REPLY = (rs, i) -> new ReplyRow(rs.getLong("id"), rs.getLong("turn_id"), rs.getLong("model_id"),
            rs.getString("status"), rs.getString("content"), rs.getString("original_content"), rs.getBoolean("edited"),
            rs.getObject("edited_at", OffsetDateTime.class), rs.getString("error_message"), (Integer) rs.getObject("latency_ms"),
            (Integer) rs.getObject("ttft_ms"), rs.getInt("attempt"), rs.getBoolean("is_demo"),
            rs.getObject("judge_score") == null ? null : rs.getInt("judge_score"),
            rs.getString("judge_reason"), rs.getObject("user_rating") == null ? null : rs.getInt("user_rating"));

    private record TurnRow(long id, long sessionId, String question, boolean isManual, Long bestModelId, String goldenSource,
                           String goldenAnswer, OffsetDateTime goldenUpdatedAt, String judgeStatus, Long judgeModelId,
                           String judgePromptVersion, Long judgeBestModelId, String judgeSummary, String judgeError,
                           OffsetDateTime createdAt) {}

    private static final RowMapper<TurnRow> TURN = (rs, i) -> new TurnRow(rs.getLong("id"), rs.getLong("session_id"), rs.getString("question"),
            rs.getBoolean("is_manual"), (Long) rs.getObject("best_model_id"), rs.getString("golden_source"),
            rs.getString("golden_answer"), rs.getObject("golden_updated_at", OffsetDateTime.class),
            rs.getString("judge_status"), (Long) rs.getObject("judge_model_id"), rs.getString("judge_prompt_version"),
            (Long) rs.getObject("judge_best_model_id"), rs.getString("judge_summary"), rs.getString("judge_error"),
            rs.getObject("created_at", OffsetDateTime.class));

    // ------------------------------------------------------------------ sessions

    public Session requireOwned(AuthUser u, long id) {
        requireUse(u);
        return jdbc.sql(SESSION_SELECT + " WHERE s.id = ? AND u.workspace_id = ? AND (s.owner_id = ? OR ?)")
                .param(id).param(u.workspaceId()).param(u.id()).param(u.isAdmin()).query(SESSION).optional()
                .orElseThrow(() -> ApiException.notFound("Compare chat"));
    }

    public List<Session> list(AuthUser u, boolean includeArchived, boolean allTeam) {
        requireUse(u);
        boolean showAll = allTeam && u.isAdmin();
        return jdbc.sql(SESSION_SELECT + " WHERE u.workspace_id = ? " + (showAll ? "" : "AND s.owner_id = ? ")
                        + (includeArchived ? "" : "AND NOT s.archived ")
                        + "ORDER BY s.updated_at DESC, s.id DESC LIMIT 200")
                .params(showAll ? List.of(u.workspaceId()) : List.of(u.workspaceId(), u.id())).query(SESSION).list();
    }

    private List<Long> validModels(List<Long> modelIds) {
        if (modelIds == null) throw ApiException.badRequest("Pick at least " + MIN_MODELS + " models to compare");
        if (modelIds.stream().anyMatch(Objects::isNull)) throw ApiException.badRequest("Model id must not be null");
        List<Long> distinct = new ArrayList<>(new LinkedHashSet<>(modelIds));
        if (distinct.size() < MIN_MODELS) throw ApiException.badRequest("Pick at least " + MIN_MODELS + " models to compare");
        if (distinct.size() > MAX_MODELS) throw ApiException.badRequest("Pick at most " + MAX_MODELS + " models");
        for (Long id : distinct) models.requireUsable(id);
        return distinct;
    }

    private static String cleanSystem(String s) {
        String v = s == null ? "" : s.trim();
        if (v.length() > 20_000) throw ApiException.badRequest("The system prompt is limited to 20,000 characters");
        return v;
    }

    @Transactional
    public Session create(AuthUser u, String title, String systemPrompt, List<Long> modelIds, Long judgeModelId, Long promptId) {
        requireUse(u);
        List<Long> ms = validModels(modelIds);
        if (judgeModelId != null) models.requireUsable(judgeModelId);
        Long linkedPromptId = null;
        Long linkedVersionId = null;
        String sys = systemPrompt;
        if (promptId != null) {
            PromptService.Prompt p = prompts.get(u, promptId);
            if (!p.canExecute()) {
                throw ApiException.forbidden("You don't have permission to use this prompt in Compare Chat");
            }
            linkedPromptId = p.id();
            if (p.currentVersion() != null) {
                linkedVersionId = p.currentVersion().id();
                if (sys == null) sys = p.currentVersion().systemInstructions();
            }
        }
        String t = title == null || title.isBlank() ? "New comparison" : title.trim();
        if (t.length() > 200) throw ApiException.badRequest("Title is limited to 200 characters");
        long id = jdbc.sql("""
                INSERT INTO arena_sessions (owner_id, title, system_prompt, model_ids, judge_model_id, prompt_id, prompt_version_id)
                VALUES (?,?,?,?,?,?,?) RETURNING id""")
                .param(u.id()).param(t).param(cleanSystem(sys)).param(Jsons.jsonb(ms)).param(judgeModelId)
                .param(linkedPromptId).param(linkedVersionId)
                .query(Long.class).single();
        return requireOwned(u, id);
    }

    @Transactional
    public Session update(AuthUser u, long id, String title, String systemPrompt, List<Long> modelIds, Long judgeModelId,
                          boolean clearJudge, Boolean archived, Long promptId, boolean clearPrompt) {
        Session existing = requireOwned(u, id);
        if (existing.archived() && !Boolean.FALSE.equals(archived))
            throw ApiException.badRequest("This comparison is archived");
        if (title != null) {
            if (title.isBlank() || title.length() > 200) throw ApiException.badRequest("Title must be 1-200 characters");
            jdbc.sql("UPDATE arena_sessions SET title = ? WHERE id = ?").param(title.trim()).param(id).update();
        }
        if (clearPrompt) {
            jdbc.sql("UPDATE arena_sessions SET prompt_id = NULL, prompt_version_id = NULL WHERE id = ?").param(id).update();
        } else if (promptId != null) {
            PromptService.Prompt p = prompts.get(u, promptId);
            if (!p.canExecute()) {
                throw ApiException.forbidden("You don't have permission to use this prompt in Compare Chat");
            }
            Long pvId = p.currentVersion() != null ? p.currentVersion().id() : null;
            jdbc.sql("UPDATE arena_sessions SET prompt_id = ?, prompt_version_id = ? WHERE id = ?")
                    .param(p.id()).param(pvId).param(id).update();
        }
        if (systemPrompt != null)
            jdbc.sql("UPDATE arena_sessions SET system_prompt = ? WHERE id = ?").param(cleanSystem(systemPrompt)).param(id).update();
        if (modelIds != null)
            jdbc.sql("UPDATE arena_sessions SET model_ids = ? WHERE id = ?").param(Jsons.jsonb(validModels(modelIds))).param(id).update();
        if (clearJudge) {
            jdbc.sql("UPDATE arena_sessions SET judge_model_id = NULL WHERE id = ?").param(id).update();
        } else if (judgeModelId != null) {
            models.requireUsable(judgeModelId);
            jdbc.sql("UPDATE arena_sessions SET judge_model_id = ? WHERE id = ?").param(judgeModelId).param(id).update();
        }
        if (archived != null) jdbc.sql("UPDATE arena_sessions SET archived = ? WHERE id = ?").param(archived).param(id).update();
        touch(id);
        return requireOwned(u, id);
    }

    public SessionDetail detail(AuthUser u, long id) {
        Session s = requireOwned(u, id);
        List<ModelInfo> ms = new ArrayList<>();
        for (Long mid : s.modelIds()) ms.add(models.get(mid));
        ModelInfo judge = s.judgeModelId() == null ? null : models.get(s.judgeModelId());
        List<TurnRow> rows = jdbc.sql("SELECT * FROM arena_turns WHERE session_id = ? AND NOT is_manual ORDER BY id").param(id).query(TURN).list();
        Map<Long, List<ReplyRow>> replies = new HashMap<>();
        List<ReplyRow> allReplies = jdbc.sql("""
                SELECT r.* FROM arena_replies r JOIN arena_turns t ON t.id = r.turn_id WHERE t.session_id = ? AND NOT t.is_manual ORDER BY r.id""")
                .param(id).query(REPLY).list();
        for (ReplyRow r : allReplies) {
            replies.computeIfAbsent(r.turnId(), k -> new ArrayList<>()).add(r);
        }
        Map<Long, UserVote> votes = feedbackForReplies(allReplies, u.id());
        Map<Long, ModelInfo> cache = new HashMap<>();
        List<Turn> turns = new ArrayList<>();
        for (TurnRow t : rows) turns.add(toTurn(t, replies.getOrDefault(t.id(), List.of()), cache, votes));
        return new SessionDetail(s, ms, judge, turns);
    }

    private record UserVote(Integer vote, String comment) {}

    private Map<Long, UserVote> feedbackForReplies(Collection<ReplyRow> rs, long userId) {
        if (rs.isEmpty()) return Map.of();
        List<Long> rids = rs.stream().map(ReplyRow::id).toList();
        Map<Long, UserVote> out = new HashMap<>();
        jdbc.sql("SELECT reply_id, vote, comment FROM compare_feedback WHERE user_id = :uid AND reply_id IN (:rids)")
                .param("uid", userId).param("rids", rids)
                .query((rsRow, i) -> {
                    out.put(rsRow.getLong("reply_id"), new UserVote(rsRow.getInt("vote"), rsRow.getString("comment")));
                    return null;
                }).list();
        return out;
    }

    private Turn toTurn(TurnRow t, List<ReplyRow> rs, Map<Long, ModelInfo> cache, Map<Long, UserVote> votes) {
        List<Reply> out = new ArrayList<>();
        for (ReplyRow r : rs) out.add(toReply(r, cache, votes));
        boolean selfJudged = t.judgeModelId() != null && rs.stream().anyMatch(r -> r.modelId() == t.judgeModelId());
        return new Turn(t.id(), t.sessionId(), t.question(), t.isManual(), t.bestModelId(), t.goldenSource(), t.goldenAnswer(),
                t.goldenUpdatedAt(), t.judgeStatus(), t.judgeModelId(), t.judgePromptVersion(), selfJudged, t.judgeBestModelId(),
                t.judgeSummary(), t.judgeError(), t.judgeStatus().equals("NONE") ? null : judgeUsage(t.id()), t.createdAt(), out);
    }

    private Reply toReply(ReplyRow r, Map<Long, ModelInfo> cache, long userId) {
        return toReply(r, cache, feedbackForReplies(List.of(r), userId));
    }

    private Reply toReply(ReplyRow r, Map<Long, ModelInfo> cache, Map<Long, UserVote> votes) {
        ModelInfo m = cache.computeIfAbsent(r.modelId(), models::get);
        UserVote uv = votes.get(r.id());
        Integer rating = uv != null ? uv.vote() : r.userRating();
        String comment = uv != null ? uv.comment() : null;
        return new Reply(r.id(), r.turnId(), r.modelId(), m.providerCode(), m.modelIdentifier(), m.displayName(), r.status(),
                r.content(), r.originalContent(), r.edited(), r.editedAt(), r.errorMessage(), r.latencyMs(), r.ttftMs(), r.attempt(),
                r.demo(), r.judgeScore(), r.judgeReason(), rating, comment, replyUsage(r.id()));
    }

    /** Tokens and cost of every attempt at this answer (a retried answer is billed for each attempt). */
    private Map<String, Object> replyUsage(long replyId) {
        return usageOf("ur.arena_reply_id = ?", replyId);
    }

    private Map<String, Object> judgeUsage(long turnId) {
        return usageOf("ur.judge_arena_turn_id = ?", turnId);
    }

    private Map<String, Object> usageOf(String where, long id) {
        Map<String, Object> row = jdbc.sql("""
                SELECT count(*) AS calls, COALESCE(sum(ur.input_tokens),0) AS input_tokens, COALESCE(sum(ur.output_tokens),0) AS output_tokens,
                       COALESCE(sum(ur.total_tokens),0) AS total_tokens, sum(cr.total_cost) AS total_cost,
                       (array_agg(ur.usage_source ORDER BY ur.id DESC))[1] AS usage_source,
                       (array_agg(cr.cost_basis ORDER BY ur.id DESC))[1] AS cost_basis
                FROM usage_records ur LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id WHERE\s""" + where)
                .param(id).query().singleRow();
        if (((Number) row.get("calls")).longValue() == 0) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("calls", row.get("calls"));
        out.put("inputTokens", row.get("input_tokens"));
        out.put("outputTokens", row.get("output_tokens"));
        out.put("totalTokens", row.get("total_tokens"));
        out.put("totalCost", row.get("total_cost"));
        out.put("source", row.get("usage_source"));
        out.put("costBasis", row.get("cost_basis"));
        return out;
    }

    private void requireNotArchived(long sessionId) {
        boolean archived = jdbc.sql("SELECT archived FROM arena_sessions WHERE id = ?").param(sessionId).query(Boolean.class).single();
        if (archived) throw ApiException.badRequest("This comparison is archived");
    }

    private void touch(long sessionId) {
        jdbc.sql("UPDATE arena_sessions SET updated_at = now() WHERE id = ?").param(sessionId).update();
    }

    // ------------------------------------------------------------------ asking

    /** Saves the question and one pending answer per model. The answers are produced by {@link #answer}. */
    @Transactional
    public Turn ask(AuthUser u, long sessionId, String question) {
        Session s = requireOwned(u, sessionId);
        if (s.archived()) throw ApiException.badRequest("This comparison is archived");
        if (question == null || question.isBlank()) throw ApiException.badRequest("The question must not be empty");
        if (question.length() > 50_000) throw ApiException.badRequest("A question is limited to 50,000 characters");
        String q = question.trim();
        long turnId = jdbc.sql("INSERT INTO arena_turns (session_id, question) VALUES (?, ?) RETURNING id")
                .param(sessionId).param(q).query(Long.class).single();
        for (Long mid : s.modelIds()) {
            jdbc.sql("INSERT INTO arena_replies (turn_id, model_id) VALUES (?, ?)").param(turnId).param(mid).update();
        }
        // a new comparison is named after its first question
        if (s.turnCount() == 0 && s.title().equals("New comparison")) {
            String t = q.replaceAll("\\s+", " ");
            if (t.length() > 60) t = t.substring(0, 57).trim() + "…";
            jdbc.sql("UPDATE arena_sessions SET title = ? WHERE id = ?").param(t).param(sessionId).update();
        }
        touch(sessionId);
        return turn(u, turnId);
    }

    public Turn turn(AuthUser u, long turnId) {
        TurnRow t = requireOwnedTurn(u, turnId);
        List<ReplyRow> rs = jdbc.sql("SELECT * FROM arena_replies WHERE turn_id = ? ORDER BY id").param(turnId).query(REPLY).list();
        return toTurn(t, rs, new HashMap<>(), feedbackForReplies(rs, u.id()));
    }

    private TurnRow requireOwnedTurn(AuthUser u, long turnId) {
        requireUse(u);
        return jdbc.sql("""
                SELECT t.* FROM arena_turns t
                JOIN arena_sessions s ON s.id = t.session_id
                JOIN users u ON u.id = s.owner_id
                WHERE t.id = ? AND u.workspace_id = ? AND (s.owner_id = ? OR ?)""")
                .param(turnId).param(u.workspaceId()).param(u.id()).param(u.isAdmin()).query(TURN).optional()
                .orElseThrow(() -> ApiException.notFound("Question"));
    }

    private ReplyRow requireOwnedReply(AuthUser u, long replyId) {
        requireUse(u);
        return jdbc.sql("""
                SELECT r.* FROM arena_replies r
                JOIN arena_turns t ON t.id = r.turn_id
                JOIN arena_sessions s ON s.id = t.session_id
                JOIN users u ON u.id = s.owner_id
                WHERE r.id = ? AND u.workspace_id = ? AND (s.owner_id = ? OR ?)""")
                .param(replyId).param(u.workspaceId()).param(u.id()).param(u.isAdmin()).query(REPLY).optional()
                .orElseThrow(() -> ApiException.notFound("Answer"));
    }

    private ReplyRow reply(long turnId, long modelId) {
        return jdbc.sql("SELECT * FROM arena_replies WHERE turn_id = ? AND model_id = ?").param(turnId).param(modelId).query(REPLY)
                .optional().orElseThrow(() -> ApiException.notFound("Answer for model " + modelId));
    }

    /**
     * Produces one model's answer to a turn (blocking until the model replies or times out). Calling it again for an
     * answer that is done or in progress returns it as it is; with {@code retry} a FAILED answer is asked again.
     * One model failing never affects the others: each answer is its own request.
     */
    public Reply answer(AuthUser u, long turnId, long modelId, boolean retry) {
        return executeReply(u, turnId, modelId, retry, null, null);
    }

    /** Creates a compare turn and streams every model's answer in parallel over SSE until all finish or client cancels. */
    public SseEmitter askStream(AuthUser u, long sessionId, String question) {
        Turn created = ask(u, sessionId, question);
        int timeoutSec = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        SseStreams.Session sse = new SseStreams.Session((timeoutSec + 30L) * 1000L);

        executor.submit(() -> {
            try {
                Map<String, Object> initEv = new LinkedHashMap<>();
                initEv.put("type", "init");
                initEv.put("turn", created);
                sse.send(initEv);

                List<CompletableFuture<Void>> futures = created.replies().stream()
                        .map(r -> CompletableFuture.runAsync(
                                () -> streamSingleReply(u, created.id(), r.modelId(), r.id(), false, sse), executor))
                        .toList();
                awaitFutures(futures, timeoutSec + 15);

                if (!sse.isClosed()) {
                    Map<String, Object> doneAll = new LinkedHashMap<>();
                    doneAll.put("type", "complete");
                    doneAll.put("turnId", created.id());
                    sse.send(doneAll);
                }
            } finally {
                sse.complete();
            }
        });
        return sse.emitter();
    }

    /** Streams a single model's reply (new or retried) over SSE. */
    public SseEmitter answerStream(AuthUser u, long turnId, long modelId, boolean retry) {
        TurnRow t = requireOwnedTurn(u, turnId);
        requireNotArchived(t.sessionId());
        ReplyRow before = reply(turnId, modelId);
        int timeoutSec = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        SseStreams.Session sse = new SseStreams.Session((timeoutSec + 30L) * 1000L);

        executor.submit(() -> {
            try {
                Map<String, Object> initEv = new LinkedHashMap<>();
                initEv.put("type", "init");
                initEv.put("replyId", before.id());
                initEv.put("turnId", turnId);
                initEv.put("modelId", modelId);
                sse.send(initEv);

                streamSingleReply(u, turnId, modelId, before.id(), retry, sse);

                if (!sse.isClosed()) {
                    Map<String, Object> doneAll = new LinkedHashMap<>();
                    doneAll.put("type", "complete");
                    doneAll.put("turnId", turnId);
                    doneAll.put("modelId", modelId);
                    sse.send(doneAll);
                }
            } finally {
                sse.complete();
            }
        });
        return sse.emitter();
    }

    private void streamSingleReply(AuthUser u, long turnId, long modelId, long replyId, boolean retry, SseStreams.Session sse) {
        AtomicReference<Integer> ttftRef = new AtomicReference<>();
        ModelAdapter.StreamListener listener = new ModelAdapter.StreamListener() {
            @Override
            public void onFirstToken(int ttftMs) {
                ttftRef.compareAndSet(null, ttftMs);
            }

            @Override
            public void onDelta(String text) {
                if (sse.isClosed() || text == null || text.isEmpty()) return;
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("modelId", modelId);
                ev.put("replyId", replyId);
                ev.put("turnId", turnId);
                ev.put("type", "delta");
                ev.put("text", text);
                if (ttftRef.get() != null) ev.put("ttftMs", ttftRef.get());
                sse.send(ev);
            }
        };

        try {
            Reply finalReply = executeReply(u, turnId, modelId, retry, listener, sse.cancellation());
            if (sse.isClosed()) return;
            Map<String, Object> costObj = null;
            if (finalReply.usage() != null && finalReply.usage().get("totalCost") != null) {
                costObj = new LinkedHashMap<>();
                costObj.put("totalCost", finalReply.usage().get("totalCost"));
                costObj.put("basis", finalReply.usage().get("costBasis"));
            }
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("modelId", modelId);
            ev.put("replyId", finalReply.id());
            ev.put("turnId", turnId);
            if ("COMPLETE".equals(finalReply.status())) {
                ev.put("type", "done");
                ev.put("text", finalReply.content());
            } else {
                ev.put("type", "error");
                ev.put("text", finalReply.errorMessage());
                ev.put("errorMessage", finalReply.errorMessage());
            }
            ev.put("usage", finalReply.usage());
            ev.put("latencyMs", finalReply.latencyMs());
            ev.put("ttftMs", finalReply.ttftMs());
            ev.put("cost", costObj);
            ev.put("reply", finalReply);
            sse.send(ev);
        } catch (RuntimeException e) {
            if (!sse.isClosed()) {
                Map<String, Object> ev = new LinkedHashMap<>();
                ev.put("modelId", modelId);
                ev.put("replyId", replyId);
                ev.put("turnId", turnId);
                ev.put("type", "error");
                ev.put("text", e.getMessage());
                ev.put("errorMessage", e.getMessage());
                sse.send(ev);
            }
        }
    }

    private void awaitFutures(List<CompletableFuture<Void>> futures, int timeoutSeconds) {
        try {
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).get(timeoutSeconds, TimeUnit.SECONDS);
        } catch (Exception ignored) {
        }
    }

    private Reply executeReply(AuthUser u, long turnId, long modelId, boolean retry,
                               ModelAdapter.StreamListener listener, StreamCancellation cancel) {
        TurnRow t = requireOwnedTurn(u, turnId);
        requireNotArchived(t.sessionId());
        ReplyRow before = reply(turnId, modelId);
        // claim the answer so two requests never call the model twice; a call stuck for 10 minutes (e.g. a restart) can be re-run
        int claimed = jdbc.sql("""
                UPDATE arena_replies SET status = 'RUNNING', started_at = now(), updated_at = now(),
                       ttft_ms = CASE WHEN status = 'FAILED' THEN NULL ELSE ttft_ms END,
                       attempt = CASE WHEN status = 'FAILED' THEN attempt + 1 ELSE attempt END
                WHERE id = ? AND ((status = 'RUNNING' AND (started_at IS NULL OR started_at < now() - interval '10 minutes'))
                                  OR (status = 'FAILED' AND ?))""")
                .param(before.id()).param(retry).update();
        if (claimed == 0) return toReply(reply(turnId, modelId), new HashMap<>(), u.id());
        ReplyRow r = reply(turnId, modelId);

        ModelInfo model;
        try {
            model = models.requireUsable(modelId);
        } catch (ApiException e) {
            fail(r.id(), e.getMessage(), null, null, false);
            return toReply(reply(turnId, modelId), new HashMap<>(), u.id());
        }
        Session s = jdbc.sql(SESSION_SELECT + " WHERE s.id = ?").param(t.sessionId()).query(SESSION).single();
        boolean demo = settings.executionMode(u.workspaceId()).equals("DEMO");
        int maxOut = Math.min(model.maxOutputTokens(), settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096));
        String system = systemPrompt(s.systemPrompt(), java.time.LocalDate.now(ZoneOffset.UTC));
        List<ChatMessage> history = history(t, modelId, model, maxOut, system);
        int approxInputTokens = TokenUsage.estimateTokens(system, history);
        String ctxError = TokenUsage.contextWindowError(model, approxInputTokens, maxOut);
        if (ctxError != null) {
            fail(r.id(), "CONTEXT_WINDOW_EXCEEDED: " + ctxError, 0, null, demo);
            touch(t.sessionId());
            return toReply(reply(turnId, modelId), new HashMap<>(), u.id());
        }
        ProviderRequest req = new ProviderRequest(model.providerCode(), model.modelIdentifier(), system, history, "TEXT", null, maxOut,
                model.supportsNativeJsonSchema(), model.supportsJsonMode(), r.attempt());
        int timeout = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        long start = System.nanoTime();
        AtomicReference<Integer> ttftRef = new AtomicReference<>();
        ModelAdapter.StreamListener wrappedListener = listener == null ? null : new ModelAdapter.StreamListener() {
            @Override
            public void onFirstToken(int ttftMs) {
                ttftRef.compareAndSet(null, ttftMs);
                listener.onFirstToken(ttftMs);
            }

            @Override
            public void onDelta(String text) {
                listener.onDelta(text);
            }
        };
        try {
            if (cancel != null && cancel.isCancelled()) {
                fail(r.id(), "CANCELLED: Stream cancelled", 0, null, demo);
                touch(t.sessionId());
                return toReply(reply(turnId, modelId), new HashMap<>(), u.id());
            }
            ProviderResult res = wrappedListener != null
                    ? gateway.callStreaming(req, demo, Duration.ofSeconds(timeout), wrappedListener, cancel)
                    : gateway.call(req, demo, Duration.ofSeconds(timeout));
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            Integer ttft = ttftRef.get();
            if (ttft == null && res.metadata() != null && res.metadata().get("ttftMs") instanceof Number n) {
                ttft = n.intValue();
            }
            usage.recordArenaReply(u.id(), modelId, r.id(), res.usage());
            String text = res.text() == null ? "" : res.text().strip();
            boolean truncated = Boolean.TRUE.equals(res.metadata() == null ? null : res.metadata().get("truncated"));
            if (text.isEmpty()) {
                fail(r.id(), truncated
                        ? "EMPTY_REPLY: the model used its whole output budget (" + maxOut + " tokens) before writing an answer, which "
                          + "reasoning models can do. Raise \"Max output tokens\" in Settings."
                        : "EMPTY_REPLY: the model returned no text.", latency, ttft, res.demo());
            } else {
                if (truncated) text += "\n\n*(Answer cut off at the output limit of " + maxOut + " tokens.)*";
                jdbc.sql("""
                        UPDATE arena_replies SET status = 'COMPLETE', content = ?, original_content = NULL, edited = FALSE,
                               edited_by = NULL, edited_at = NULL, error_message = NULL, latency_ms = ?, ttft_ms = ?, is_demo = ?,
                               judge_score = NULL, judge_reason = NULL, updated_at = now() WHERE id = ?""")
                        .param(text).param(latency).param(ttft).param(res.demo()).param(r.id()).update();
            }
        } catch (ProviderException e) {
            fail(r.id(), e.type() + ": " + e.getMessage(), (int) ((System.nanoTime() - start) / 1_000_000), ttftRef.get(), demo);
            log.info("Compare chat answer {} ({}/{}) failed: {} - {}", r.id(), model.providerCode(), model.modelIdentifier(), e.type(), e.getMessage());
        } catch (RuntimeException e) {
            fail(r.id(), "INTERNAL_ERROR: unexpected error while asking the model", (int) ((System.nanoTime() - start) / 1_000_000), ttftRef.get(), demo);
            log.error("Compare chat answer {} failed unexpectedly: {}", r.id(), e.toString());
        }
        touch(t.sessionId());
        return toReply(reply(turnId, modelId), new HashMap<>(), u.id());
    }

    /**
     * Asks a currently active model in the session to answer a past turn it did not participate in originally.
     * Existing replies for other models on that turn remain untouched.
     */
    public Reply askModelForTurn(AuthUser u, long turnId, long modelId) {
        TurnRow t = requireOwnedTurn(u, turnId);
        Session s = requireOwned(u, t.sessionId());
        if (s.archived()) throw ApiException.badRequest("This comparison is archived");
        if (t.isManual()) throw ApiException.badRequest("Manual golden entries do not generate model answers");
        if (!s.modelIds().contains(modelId)) throw ApiException.badRequest("Add this model to the comparison first");
        models.requireUsable(modelId);
        jdbc.sql("INSERT INTO arena_replies (turn_id, model_id) VALUES (?, ?) ON CONFLICT (turn_id, model_id) DO NOTHING")
                .param(turnId).param(modelId).update();
        return answer(u, turnId, modelId, true);
    }

    private void fail(long replyId, String error, Integer latency, Integer ttftMs, boolean demo) {
        jdbc.sql("""
                UPDATE arena_replies SET status = 'FAILED', content = '', error_message = ?, latency_ms = ?, ttft_ms = ?, is_demo = ?,
                       judge_score = NULL, judge_reason = NULL, updated_at = now() WHERE id = ?""")
                .param(error).param(latency).param(ttftMs).param(demo).param(replyId).update();
    }

    /**
     * This model's own view of the conversation: every earlier question, each followed by this model's answer when it
     * gave one. Models never see each other's answers. Old turns are dropped to fit the model's context window.
     */
    List<ChatMessage> history(TurnRow t, long modelId, ModelInfo model, int maxOut, String system) {
        // Include this model's own prior replies; if this model was added later, fall back to the turn's best/first reply
        // so it still knows what the conversation was about.
        List<Round> rounds = jdbc.sql("""
                SELECT t.question,
                       COALESCE(
                           r.content,
                           (SELECT r2.content FROM arena_replies r2
                            WHERE r2.turn_id = t.id AND r2.status = 'COMPLETE'
                            ORDER BY (r2.model_id = t.judge_best_model_id) DESC, r2.id ASC
                            LIMIT 1)
                       ) AS content
                FROM arena_turns t
                LEFT JOIN arena_replies r ON r.turn_id = t.id AND r.model_id = ? AND r.status = 'COMPLETE'
                WHERE t.session_id = ? AND NOT t.is_manual AND t.id < ? ORDER BY t.id DESC LIMIT ?""")
                .param(modelId).param(t.sessionId()).param(t.id()).param(MAX_HISTORY_TURNS)
                .query((rs, i) -> new Round(rs.getString("question"), rs.getString("content"))).list();
        int budgetChars = Math.min(MAX_HISTORY_CHARS,
                Math.max(0, (model.contextWindowTokens() - maxOut) * 3 - Math.min(t.question().length(), MAX_QUESTION_CHARS)
                        - (system == null ? 0 : system.length())));
        return buildHistory(rounds, t.question(), budgetChars);
    }

    /** One earlier question with this model's own answer to it. */
    record Round(String question, String answer) {}

    /**
     * Pure history builder (unit-tested). {@code newestFirst} holds at most {@link #MAX_HISTORY_TURNS} rounds; each
     * earlier question and answer is clipped to {@link #MAX_HISTORY_ITEM_CHARS}, the new question to
     * {@link #MAX_QUESTION_CHARS}, and the oldest rounds are dropped once {@code budgetChars} is used up.
     */
    static List<ChatMessage> buildHistory(List<Round> newestFirst, String question, int budgetChars) {
        LinkedList<ChatMessage> msgs = new LinkedList<>();
        int used = 0;
        int n = 0;
        for (Round r : newestFirst) {
            if (n++ >= MAX_HISTORY_TURNS) break;
            if (r.answer() == null || r.answer().isBlank()) continue;
            String q = clip(r.question(), MAX_HISTORY_ITEM_CHARS);
            String a = clip(r.answer(), MAX_HISTORY_ITEM_CHARS);
            if (used + q.length() + a.length() > budgetChars) break;
            used += q.length() + a.length();
            msgs.addFirst(ChatMessage.assistant(a));
            msgs.addFirst(ChatMessage.user(q));
        }
        msgs.add(ChatMessage.user(clip(question, MAX_QUESTION_CHARS)));
        return msgs;
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + " …[clipped]";
    }

    /** A short system prompt (it is re-sent on every call): the user's own, or a 1-2 sentence default, plus today's date. */
    static String systemPrompt(String custom, java.time.LocalDate today) {
        String date = "Today's date is " + today + ".";
        if (custom == null || custom.isBlank()) return "You are a helpful assistant. Answer accurately and concisely. " + date;
        return custom.trim() + "\n\n" + date;
    }

    // ------------------------------------------------------------------ judging

    /** Asks the judge model to compare the answers of one turn. Re-judging replaces the previous verdict. */
    public Turn judge(AuthUser u, long turnId, Long judgeModelIdOverride) {
        TurnRow t = requireOwnedTurn(u, turnId);
        Session s = jdbc.sql(SESSION_SELECT + " WHERE s.id = ?").param(t.sessionId()).query(SESSION).single();
        if (s.archived()) throw ApiException.badRequest("This comparison is archived");
        Long jid = judgeModelIdOverride != null ? judgeModelIdOverride : s.judgeModelId();
        if (jid == null) throw ApiException.badRequest("Choose a judge model for this compare chat first");
        ModelInfo judge = models.requireUsable(jid);
        List<ReplyRow> done = jdbc.sql("SELECT * FROM arena_replies WHERE turn_id = ? AND status = 'COMPLETE' ORDER BY id")
                .param(turnId).query(REPLY).list();
        if (done.size() < MIN_ANSWERS_TO_JUDGE)
            throw ApiException.badRequest("At least " + MIN_ANSWERS_TO_JUDGE + " finished answers are needed to compare; no judge call was made");
        long pending = jdbc.sql("SELECT count(*) FROM arena_replies WHERE turn_id = ? AND status = 'RUNNING'").param(turnId)
                .query(Long.class).single();
        if (pending > 0) throw ApiException.conflict("Wait until every model has answered before judging");

        List<CompareJudge.Candidate> ordered = CompareJudge.shuffled(
                done.stream().map(r -> new CompareJudge.Candidate(r.modelId(), r.content())).toList(), turnId);
        List<String> earlier = new ArrayList<>(jdbc.sql("""
                SELECT question FROM arena_turns WHERE session_id = ? AND id < ? ORDER BY id DESC LIMIT 3""")
                .param(t.sessionId()).param(turnId).query(String.class).list());
        Collections.reverse(earlier);
        boolean demo = settings.executionMode(u.workspaceId()).equals("DEMO");
        JsonNode schema = CompareJudge.schema(ordered.size());
        ProviderRequest req = new ProviderRequest(judge.providerCode(), judge.modelIdentifier(), CompareJudge.SYSTEM,
                List.of(ChatMessage.user(CompareJudge.userMessage(earlier, t.question(), ordered))), "JSON", schema,
                Math.min(judge.maxOutputTokens(), JUDGE_MAX_OUTPUT_TOKENS), judge.supportsNativeJsonSchema(), judge.supportsJsonMode(), 1,
                judge.supportsEffort() ? "low" : null);
        int timeout = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        CompareJudge.Verdict v;
        try {
            ProviderResult res = gateway.call(req, demo, Duration.ofSeconds(timeout));
            usage.recordArenaJudge(u.id(), judge.id(), turnId, res.usage());
            if (res.demo()) {
                v = CompareJudge.simulated(ordered, turnId);
            } else {
                JsonValidationService.Result parsed = json.validate(res.text(), schema);
                v = CompareJudge.parse(parsed.parsed(), ordered);
            }
        } catch (ProviderException | IllegalStateException e) {
            String msg = e instanceof ProviderException pe ? pe.type() + ": " + pe.getMessage() : "The judge's reply was not usable: " + e.getMessage();
            jdbc.sql("UPDATE arena_turns SET judge_status = 'FAILED', judge_model_id = ?, judge_prompt_version = ?, judge_error = ? WHERE id = ?")
                    .param(judge.id()).param(CompareJudge.JUDGE_PROMPT_VERSION).param(msg).param(turnId).update();
            return turn(u, turnId);
        }
        applyVerdict(turnId, judge.id(), v);
        return turn(u, turnId);
    }

    private void applyVerdict(long turnId, long judgeId, CompareJudge.Verdict v) {
        jdbc.sql("UPDATE arena_replies SET judge_score = NULL, judge_reason = NULL WHERE turn_id = ?").param(turnId).update();
        for (CompareJudge.Rating r : v.ratings()) {
            jdbc.sql("UPDATE arena_replies SET judge_score = ?, judge_reason = ? WHERE turn_id = ? AND model_id = ?")
                    .param(r.score()).param(r.reason()).param(turnId).param(r.key()).update();
        }
        jdbc.sql("""
                UPDATE arena_turns SET judge_status = 'DONE', judge_model_id = ?, judge_prompt_version = ?, judge_best_model_id = ?,
                       judge_summary = ?, judge_error = NULL
                WHERE id = ?""").param(judgeId).param(CompareJudge.JUDGE_PROMPT_VERSION).param(v.bestKey()).param(v.summary()).param(turnId).update();
    }

    // ------------------------------------------------------------------ human feedback

    /** The user's pick of the best answer (null clears it). A turn with a pick becomes part of the golden set. */
    @Transactional
    public Turn pickBest(AuthUser u, long turnId, Long modelId) {
        TurnRow t = requireOwnedTurn(u, turnId);
        requireNotArchived(t.sessionId());
        if (modelId != null) {
            ReplyRow r = reply(turnId, modelId);
            if (!r.status().equals("COMPLETE")) throw ApiException.badRequest("Only a finished answer can be picked as the best one");
            String src = r.edited() ? "EDITED" : "MODEL";
            jdbc.sql("""
                    UPDATE arena_turns SET best_model_id = ?, golden_answer = NULL, golden_source = ?,
                           golden_updated_by = ?, golden_updated_at = now() WHERE id = ?""")
                    .param(modelId).param(src).param(u.id()).param(turnId).update();
        } else {
            if (t.isManual()) {
                jdbc.sql("DELETE FROM arena_turns WHERE id = ?").param(turnId).update();
                touch(t.sessionId());
                return null;
            }
            jdbc.sql("""
                    UPDATE arena_turns SET best_model_id = NULL, golden_answer = NULL, golden_source = 'NONE',
                           golden_updated_by = NULL, golden_updated_at = NULL WHERE id = ?""").param(turnId).update();
        }
        touch(t.sessionId());
        return turn(u, turnId);
    }

    /** Edits (or resets) a model's answer in compare mode; preserves original_content and updates golden source if picked. */
    @Transactional
    public Reply editReply(AuthUser u, long replyId, String content, boolean reset) {
        ReplyRow r = requireOwnedReply(u, replyId);
        TurnRow t = requireOwnedTurn(u, r.turnId());
        requireNotArchived(t.sessionId());
        if (!r.status().equals("COMPLETE")) throw ApiException.badRequest("Only a finished answer can be edited");
        if (reset) {
            if (r.originalContent() != null) {
                jdbc.sql("""
                        UPDATE arena_replies SET content = original_content, original_content = NULL, edited = FALSE,
                               edited_by = NULL, edited_at = NULL, updated_at = now() WHERE id = ?""")
                        .param(replyId).update();
            }
            if (t.bestModelId() != null && t.bestModelId() == r.modelId() && t.goldenAnswer() == null) {
                jdbc.sql("UPDATE arena_turns SET golden_source = 'MODEL', golden_updated_by = ?, golden_updated_at = now() WHERE id = ?")
                        .param(u.id()).param(t.id()).update();
            }
        } else {
            if (content == null || content.isBlank()) throw ApiException.badRequest("Answer content must not be empty");
            String trimmed = content.strip();
            if (trimmed.length() > 50_000) throw ApiException.badRequest("Answer content is limited to 50,000 characters");
            jdbc.sql("""
                    UPDATE arena_replies SET original_content = COALESCE(original_content, content), content = ?,
                           edited = TRUE, edited_by = ?, edited_at = now(), updated_at = now() WHERE id = ?""")
                    .param(trimmed).param(u.id()).param(replyId).update();
            if (t.bestModelId() != null && t.bestModelId() == r.modelId() && t.goldenAnswer() == null) {
                jdbc.sql("UPDATE arena_turns SET golden_source = 'EDITED', golden_updated_by = ?, golden_updated_at = now() WHERE id = ?")
                        .param(u.id()).param(t.id()).update();
            }
        }
        touch(t.sessionId());
        return toReply(jdbc.sql("SELECT * FROM arena_replies WHERE id = ?").param(replyId).query(REPLY).single(), new HashMap<>(), u.id());
    }

    /** Sets or edits a preferred/manual golden reference answer on a turn (or clears it when null/blank). */
    @Transactional
    public Turn setGolden(AuthUser u, long turnId, String goldenAnswer, Long bestModelId) {
        TurnRow t = requireOwnedTurn(u, turnId);
        requireNotArchived(t.sessionId());
        if (goldenAnswer == null || goldenAnswer.isBlank()) {
            return pickBest(u, turnId, bestModelId);
        }
        String trimmed = goldenAnswer.strip();
        if (trimmed.length() > 50_000) throw ApiException.badRequest("Golden answer is limited to 50,000 characters");
        Long modelId = bestModelId != null ? bestModelId : t.bestModelId();
        if (modelId != null && !t.isManual()) {
            ReplyRow r = reply(turnId, modelId);
            if (!r.status().equals("COMPLETE")) throw ApiException.badRequest("Referenced model answer must be finished");
        }
        String source = (t.isManual() || modelId == null) ? "MANUAL" : "EDITED";
        jdbc.sql("""
                UPDATE arena_turns SET best_model_id = ?, golden_answer = ?, golden_source = ?,
                       golden_updated_by = ?, golden_updated_at = now() WHERE id = ?""")
                .param(modelId).param(trimmed).param(source).param(u.id()).param(turnId).update();
        touch(t.sessionId());
        return turn(u, turnId);
    }

    /** Adds a manual question + preferred golden answer directly to the golden set of a comparison session. */
    @Transactional
    public GoldenItem addManualGolden(AuthUser u, long sessionId, String question, String referenceAnswer) {
        Session s = requireOwned(u, sessionId);
        if (s.archived()) throw ApiException.badRequest("This comparison is archived");
        if (question == null || question.isBlank()) throw ApiException.badRequest("Question is required");
        if (referenceAnswer == null || referenceAnswer.isBlank()) throw ApiException.badRequest("Preferred answer is required");
        String q = question.strip();
        String a = referenceAnswer.strip();
        if (q.length() > 50_000 || a.length() > 50_000)
            throw ApiException.badRequest("Question and answer are each limited to 50,000 characters");
        long turnId = jdbc.sql("""
                INSERT INTO arena_turns (session_id, question, is_manual, golden_source, golden_answer, golden_updated_by, golden_updated_at)
                VALUES (?, ?, TRUE, 'MANUAL', ?, ?, now()) RETURNING id""")
                .param(sessionId).param(q).param(a).param(u.id()).query(Long.class).single();
        touch(sessionId);
        TurnRow tr = requireOwnedTurn(u, turnId);
        return new GoldenItem(tr.id(), sessionId, s.title(), List.of(), tr.question(), null, "Manual entry",
                "MANUAL", false, null, tr.goldenAnswer(), null, tr.createdAt());
    }

    /** Thumbs up (1), thumbs down (-1) with optional comment (max 500 chars), or clear (0 / null). */
    @Transactional
    public Reply rate(AuthUser u, long replyId, Integer rating, String comment) {
        ReplyRow r = requireOwnedReply(u, replyId);
        TurnRow t = requireOwnedTurn(u, r.turnId());
        Session s = requireOwned(u, t.sessionId());
        requireNotArchived(t.sessionId());
        Integer v = rating == null || rating == 0 ? null : rating;
        if (v != null && v != 1 && v != -1) throw ApiException.badRequest("rating must be 1, -1 or 0");
        String cleanComment = comment == null ? null : comment.trim();
        if (cleanComment != null && cleanComment.isEmpty()) cleanComment = null;
        if (cleanComment != null && cleanComment.length() > 500) {
            throw ApiException.badRequest("Feedback comment is limited to 500 characters");
        }
        if (v == null) {
            jdbc.sql("DELETE FROM compare_feedback WHERE reply_id = ? AND user_id = ?")
                    .param(replyId).param(u.id()).update();
            Integer fallback = jdbc.sql("SELECT vote FROM compare_feedback WHERE reply_id = ? ORDER BY updated_at DESC LIMIT 1")
                    .param(replyId).query(Integer.class).optional().orElse(null);
            jdbc.sql("UPDATE arena_replies SET user_rating = ? WHERE id = ?").param(fallback).param(replyId).update();
        } else {
            String storedComment = v == -1 ? cleanComment : null;
            jdbc.sql("""
                    INSERT INTO compare_feedback (
                        workspace_id, session_id, turn_id, reply_id, user_id, model_id,
                        prompt_id, prompt_version_id, system_prompt_snapshot, question_snapshot,
                        answer_snapshot, vote, comment, updated_at
                    ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,now())
                    ON CONFLICT (reply_id, user_id) DO UPDATE SET
                        vote = EXCLUDED.vote,
                        comment = EXCLUDED.comment,
                        prompt_id = EXCLUDED.prompt_id,
                        prompt_version_id = EXCLUDED.prompt_version_id,
                        system_prompt_snapshot = EXCLUDED.system_prompt_snapshot,
                        answer_snapshot = EXCLUDED.answer_snapshot,
                        addressed_by_prompt_id = NULL,
                        addressed_by_prompt_version_id = NULL,
                        addressed_at = NULL,
                        updated_at = now()""")
                    .param(u.workspaceId()).param(s.id()).param(t.id()).param(r.id()).param(u.id()).param(r.modelId())
                    .param(s.promptId()).param(s.promptVersionId()).param(s.systemPrompt()).param(t.question())
                    .param(r.content() == null ? "" : r.content()).param(v).param(storedComment)
                    .update();
            jdbc.sql("UPDATE arena_replies SET user_rating = ? WHERE id = ?").param(v).param(replyId).update();
        }
        return toReply(jdbc.sql("SELECT * FROM arena_replies WHERE id = ?").param(r.id()).query(REPLY).single(), new HashMap<>(), u.id());
    }

    // ------------------------------------------------------------------ stats

    /** Per-model scoreboard for one compare chat, or for all of the user's compare chats when sessionId is null. */
    public Stats stats(AuthUser u, Long sessionId) {
        requireUse(u);
        if (sessionId != null) requireOwned(u, sessionId);
        Map<String, Object> p = new HashMap<>();
        p.put("ws", u.workspaceId());
        p.put("uid", u.id());
        p.put("sid", sessionId == null ? -1L : sessionId);
        String scope = sessionId != null
                ? " s.id = :sid "
                : " EXISTS (SELECT 1 FROM users u WHERE u.id = s.owner_id AND u.workspace_id = :ws) AND s.owner_id = :uid ";
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT r.model_id,
                       count(*) FILTER (WHERE r.status = 'COMPLETE') AS answers,
                       count(*) FILTER (WHERE r.status = 'FAILED') AS failed,
                       avg(r.latency_ms) FILTER (WHERE r.status = 'COMPLETE') AS avg_latency,
                       avg(r.judge_score) AS avg_judge,
                       count(r.judge_score) AS judged,
                       count(*) FILTER (WHERE t.judge_best_model_id = r.model_id) AS judge_wins,
                       count(*) FILTER (WHERE t.best_model_id = r.model_id) AS user_best,
                       count(*) FILTER (WHERE r.user_rating = 1) AS thumbs_up,
                       count(*) FILTER (WHERE r.user_rating = -1) AS thumbs_down,
                       avg(length(r.content)) FILTER (WHERE r.status = 'COMPLETE') AS avg_chars,
                       count(*) FILTER (WHERE t.judge_model_id = r.model_id AND t.judge_status = 'DONE') > 0 AS self_judged
                FROM arena_replies r JOIN arena_turns t ON t.id = r.turn_id JOIN arena_sessions s ON s.id = t.session_id
                WHERE""" + scope + " GROUP BY r.model_id").params(p).query().listOfRows();
        Map<Long, Map<String, Object>> usageByModel = new HashMap<>();
        for (Map<String, Object> row : jdbc.sql("""
                SELECT ur.model_id, COALESCE(sum(ur.input_tokens),0) AS input_tokens, COALESCE(sum(ur.output_tokens),0) AS output_tokens,
                       COALESCE(sum(ur.total_tokens),0) AS total_tokens, COALESCE(sum(cr.total_cost),0) AS cost
                FROM usage_records ur LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id
                JOIN arena_replies r ON r.id = ur.arena_reply_id JOIN arena_turns t ON t.id = r.turn_id JOIN arena_sessions s ON s.id = t.session_id
                WHERE""" + scope + " GROUP BY ur.model_id").params(p).query().listOfRows()) {
            usageByModel.put(((Number) row.get("model_id")).longValue(), row);
        }
        List<ModelStats> ms = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            long mid = ((Number) row.get("model_id")).longValue();
            ModelInfo m = models.get(mid);
            Map<String, Object> us = usageByModel.getOrDefault(mid, Map.of());
            ms.add(new ModelStats(mid, m.providerCode(), m.modelIdentifier(), m.displayName(), num(row, "answers"), num(row, "failed"),
                    dbl(row, "avg_latency"), num(us, "input_tokens"), num(us, "output_tokens"), num(us, "total_tokens"),
                    us.get("cost") == null ? BigDecimal.ZERO : new BigDecimal(us.get("cost").toString()),
                    dbl(row, "avg_judge"), num(row, "judged"), num(row, "judge_wins"), num(row, "user_best"),
                    num(row, "thumbs_up"), num(row, "thumbs_down"), dbl(row, "avg_chars"), Boolean.TRUE.equals(row.get("self_judged"))));
        }
        // rank: what the user picked first (human preference), then the judge's view, then reliability and cost
        ms.sort((a, b) -> {
            int c = Long.compare(b.userBestPicks(), a.userBestPicks());
            if (c != 0) return c;
            c = Double.compare(b.avgJudgeScore() == null ? 0 : b.avgJudgeScore(), a.avgJudgeScore() == null ? 0 : a.avgJudgeScore());
            if (c != 0) return c;
            c = Long.compare(b.judgeWins(), a.judgeWins());
            if (c != 0) return c;
            c = Long.compare(a.failed(), b.failed());
            return c != 0 ? c : a.cost().compareTo(b.cost());
        });
        Map<String, Object> totals = jdbc.sql("""
                SELECT count(DISTINCT s.id) AS sessions,
                       count(t.id) FILTER (WHERE NOT t.is_manual) AS turns,
                       count(t.id) FILTER (WHERE NOT t.is_manual AND t.judge_status = 'DONE') AS judged,
                       count(t.id) FILTER (WHERE t.best_model_id IS NOT NULL OR t.golden_answer IS NOT NULL) AS golden,
                       count(t.id) FILTER (WHERE t.best_model_id IS NOT NULL AND t.judge_status = 'DONE') AS both_rated,
                       count(t.id) FILTER (WHERE t.best_model_id IS NOT NULL AND t.best_model_id = t.judge_best_model_id) AS agree
                FROM arena_sessions s LEFT JOIN arena_turns t ON t.session_id = s.id
                WHERE""" + scope).params(p).query().singleRow();
        Map<String, Object> judge = jdbc.sql("""
                SELECT count(*) AS calls, COALESCE(sum(ur.total_tokens),0) AS tokens, COALESCE(sum(cr.total_cost),0) AS cost
                FROM usage_records ur LEFT JOIN cost_records cr ON cr.usage_record_id = ur.id
                JOIN arena_turns t ON t.id = ur.judge_arena_turn_id JOIN arena_sessions s ON s.id = t.session_id
                WHERE""" + scope).params(p).query().singleRow();
        long both = num(totals, "both_rated");
        boolean anySelfJudged = ms.stream().anyMatch(ModelStats::selfJudged);
        return new Stats(num(totals, "sessions"), num(totals, "turns"), num(totals, "judged"), num(totals, "golden"), both,
                both == 0 ? null : num(totals, "agree") / (double) both, num(judge, "calls"), num(judge, "tokens"),
                new BigDecimal(judge.get("cost").toString()), anySelfJudged, ms);
    }

    private static OffsetDateTime toTime(Object v) {
        if (v instanceof OffsetDateTime o) return o;
        if (v instanceof java.sql.Timestamp ts) return ts.toInstant().atOffset(ZoneOffset.UTC);
        return null;
    }

    private static long num(Map<String, Object> row, String k) {
        Object v = row.get(k);
        return v == null ? 0 : ((Number) v).longValue();
    }

    private static Double dbl(Map<String, Object> row, String k) {
        Object v = row.get(k);
        return v == null ? null : Math.round(((Number) v).doubleValue() * 100) / 100.0;
    }

    // ------------------------------------------------------------------ golden set

    /** Turns where the user picked a best answer, edited it, or added a manual golden Q&A. */
    public List<GoldenItem> golden(AuthUser u, Long sessionId, boolean allTeam) {
        requireUse(u);
        if (sessionId != null) requireOwned(u, sessionId);
        boolean showAll = sessionId != null || (allTeam && u.isAdmin());
        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT t.id AS turn_id, t.session_id, s.title, t.question, t.is_manual, t.best_model_id,
                       t.golden_source, t.golden_answer, r.content AS reply_content, r.original_content, r.edited AS reply_edited,
                       r.judge_score, t.created_at
                FROM arena_turns t
                JOIN arena_sessions s ON s.id = t.session_id
                JOIN users u ON u.id = s.owner_id
                LEFT JOIN arena_replies r ON r.turn_id = t.id AND r.model_id = t.best_model_id AND r.status = 'COMPLETE'
                WHERE u.workspace_id = :ws
                  AND (:showAll OR s.owner_id = :uid)
                  AND (:sid = -1 OR s.id = :sid)
                  AND (t.best_model_id IS NOT NULL OR t.golden_answer IS NOT NULL)
                ORDER BY t.id DESC LIMIT 500""")
                .param("ws", u.workspaceId()).param("showAll", showAll).param("uid", u.id())
                .param("sid", sessionId == null ? -1L : sessionId).query().listOfRows();
        List<GoldenItem> out = new ArrayList<>();
        Map<Long, ModelInfo> cache = new HashMap<>();
        for (Map<String, Object> row : rows) {
            long turnId = ((Number) row.get("turn_id")).longValue();
            long sid = ((Number) row.get("session_id")).longValue();
            boolean isManual = Boolean.TRUE.equals(row.get("is_manual"));
            List<String> earlier = isManual ? List.of() : new ArrayList<>(jdbc.sql(
                            "SELECT question FROM arena_turns WHERE session_id = ? AND NOT is_manual AND id < ? ORDER BY id DESC LIMIT 3")
                    .param(sid).param(turnId).query(String.class).list());
            if (!earlier.isEmpty()) Collections.reverse(earlier);
            Object bestObj = row.get("best_model_id");
            Long best = bestObj == null ? null : ((Number) bestObj).longValue();
            ModelInfo m = best == null ? null : cache.computeIfAbsent(best, models::get);
            String goldenAnswer = (String) row.get("golden_answer");
            String replyContent = (String) row.get("reply_content");
            String ref = goldenAnswer != null ? goldenAnswer : replyContent;
            if (ref == null) continue;
            boolean replyEdited = Boolean.TRUE.equals(row.get("reply_edited"));
            String src = (String) row.get("golden_source");
            if (src == null || src.equals("NONE")) src = isManual ? "MANUAL" : (goldenAnswer != null || replyEdited ? "EDITED" : "MODEL");
            boolean edited = !isManual && (goldenAnswer != null || replyEdited);
            String orig = (String) row.get("original_content");
            if (orig == null && goldenAnswer != null) orig = replyContent;
            Object js = row.get("judge_score");
            out.add(new GoldenItem(turnId, sid, (String) row.get("title"), earlier, (String) row.get("question"), best,
                    m != null ? m.displayName() : "Manual entry", src, edited, orig, ref,
                    js == null ? null : ((Number) js).intValue(), toTime(row.get("created_at"))));
        }
        return out;
    }

    /**
     * Turns the golden set into an LLM eval suite. The suite uses a shared prompt, {@value #GOLDEN_PROMPT_NAME}, whose
     * only variable is {@code question}; each golden turn becomes a test case whose reference answer is the answer the
     * user picked, graded by an LLM judge against that reference. New models can then be checked on real questions.
     */
    public EvalService.SuiteDetail exportToEvalSuite(AuthUser u, String name, Long sessionId, boolean allTeam) {
        requireUse(u);
        if (sessionId != null && requireOwned(u, sessionId).ownerId() != u.id()) {
            throw ApiException.forbidden("Exporting to an eval suite only includes your own compare chat sessions");
        }
        // Admins may inspect team sessions, but exporting to a shared eval suite only includes the exporter's own sessions.
        List<GoldenItem> items = golden(u, sessionId, false);
        if (items.isEmpty()) throw ApiException.badRequest("No golden answers yet: pick the best answer on some questions first");
        List<GoldenItem> chosen = items.subList(0, Math.min(items.size(), EvalService.MAX_CASES));
        long promptId = goldenPrompt(u);
        String suiteName = name == null || name.isBlank()
                ? "Golden set " + OffsetDateTime.now(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                : name.trim();
        List<EvalService.CaseRequest> cases = new ArrayList<>();
        for (int i = 0; i < chosen.size(); i++) {
            GoldenItem g = chosen.get(chosen.size() - 1 - i);
            String q = g.question();
            if (!g.earlierQuestions().isEmpty()) {
                q = "Earlier in the conversation the user asked:\n" + String.join("\n", g.earlierQuestions().stream().map(x -> "- " + x).toList())
                    + "\n\nNow the user asks:\n" + g.question();
            }
            String caseName = g.question().replaceAll("\\s+", " ");
            if (caseName.length() > 150) caseName = caseName.substring(0, 147) + "…";
            JsonNode checks = Jsons.MAPPER.createArrayNode().add(Jsons.MAPPER.createObjectNode()
                    .put("type", "llm_judge").put("criteria", GOLDEN_CRITERIA).put("minScore", 4));
            cases.add(new EvalService.CaseRequest(caseName, Map.of("question", q), g.referenceAnswer(), checks, i));
        }
        return evals.createSuite(u, new EvalService.SuiteRequest(promptId,
                suiteName, "Built from " + cases.size() + " compare-chat answers picked as best by " + u.displayName()
                + ". Each case's reference answer is the picked answer; an LLM judge grades new answers against it.", cases));
    }

    private long goldenPrompt(AuthUser u) {
        Optional<Long> existing = jdbc.sql("""
                SELECT id FROM prompts WHERE workspace_id = ? AND lower(name) = lower(?) AND status <> 'ARCHIVED'""")
                .param(u.workspaceId()).param(GOLDEN_PROMPT_NAME).query(Long.class).optional();
        if (existing.isPresent()) return existing.get();
        if (!prompts.canCreate(u))
            throw ApiException.forbidden("You don't have Prompt Creator access to create \"" + GOLDEN_PROMPT_NAME
                    + "\" (requires Admin or Prompt Creator). Ask an admin to grant permission in Team & Roles, or ask an admin/Prompt Creator to export once.");
        return prompts.create(u, GOLDEN_PROMPT_NAME, "Holds golden-set eval suites exported from Compare chat. The question variable "
                        + "carries the user's question (with earlier questions for context).",
                new PromptService.Content("", "{{question}}", List.of(new PromptVariable("question", "The user's question", true, null)),
                        "TEXT", null), "Created by Compare chat golden-set export").id();
    }
}
