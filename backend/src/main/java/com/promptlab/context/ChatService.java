package com.promptlab.context;

import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.common.ApiException;
import com.promptlab.models.ModelInfo;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.providers.*;
import com.promptlab.usage.UsageService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Runs one conversation turn against any registered model using the shared, PostgreSQL-owned context. */
@Service
public class ChatService {
    private static final Pattern COMMAND = Pattern.compile("(?is)^\\s*(remember|decision|project memory|constraint)\\s*:\\s*(.+)$");

    private final ThreadService threads;
    private final MemoryService memories;
    private final ContextAssembler assembler;
    private final ModelRegistryService models;
    private final ProviderGateway gateway;
    private final UsageService usage;
    private final SettingsService settings;

    public ChatService(ThreadService threads, MemoryService memories, ContextAssembler assembler, ModelRegistryService models,
                       ProviderGateway gateway, UsageService usage, SettingsService settings) {
        this.threads = threads;
        this.memories = memories;
        this.assembler = assembler;
        this.models = models;
        this.gateway = gateway;
        this.usage = usage;
        this.settings = settings;
    }

    public record CommandResult(String command, MemoryService.Memory memory, String error) {}

    public record TurnResult(ThreadService.Message userMessage, ThreadService.Message assistantMessage,
                             ContextPackage.Summary context, Map<String, Object> usage, CommandResult command) {}

    public ContextPackage preview(AuthUser u, long threadId, String message) {
        ThreadService.Thread t = threads.requireOwned(u, threadId);
        if (message == null || message.isBlank()) throw ApiException.badRequest("message is required for a context preview");
        return assembler.assemble(u, t, message.trim(), null);
    }

    public TurnResult send(AuthUser u, long threadId, String content, long modelId) {
        ThreadService.Thread t = threads.requireOwned(u, threadId);
        if (content == null || content.isBlank()) throw ApiException.badRequest("Message content must not be empty");
        if (content.length() > 50_000) throw ApiException.badRequest("Message is limited to 50,000 characters");
        ModelInfo model = models.requireUsable(modelId);
        String text = content.trim();

        // the user's message is persisted first, so a model failure can never lose it
        long userMsgId = threads.insertUserMessage(threadId, text, "APP", null);
        threads.autoTitle(threadId, text);
        CommandResult cmd = handleCommand(u, t, text, userMsgId);

        ContextPackage ctx = assembler.assemble(u, t, text, userMsgId);
        String mode = settings.executionMode(u.workspaceId());
        boolean demo = mode.equals("DEMO");
        int maxOut = Math.min(model.maxOutputTokens(), settings.getInt(u.workspaceId(), "execution.max_output_tokens", 4096));
        if (ctx.summary().approxTokens() + maxOut > model.contextWindowTokens()) {
            long failedId = threads.insertAssistantMessage(threadId, "", "FAILED",
                    "Assembled context (~" + ctx.summary().approxTokens() + " tokens) exceeds " + model.modelIdentifier() + "'s context window",
                    model.id(), model.providerCode(), model.modelIdentifier(), demo, "APP", null, 0, ctx.summary());
            return new TurnResult(threads.message(userMsgId), threads.message(failedId), ctx.summary(), null, cmd);
        }
        // chat uses the model's own default effort: answer quality matters more here than in side-by-side test runs
        ProviderRequest req = new ProviderRequest(model.providerCode(), model.modelIdentifier(), ctx.system(), ctx.messages(), "TEXT",
                null, maxOut, model.supportsNativeJsonSchema(), model.supportsJsonMode());
        int timeout = settings.getInt(u.workspaceId(), "execution.timeout_seconds", 60);
        long start = System.nanoTime();
        try {
            ProviderResult res = gateway.call(req, demo, Duration.ofSeconds(timeout));
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            String reply = res.text() == null ? "" : res.text().strip();
            boolean truncated = Boolean.TRUE.equals(res.metadata() == null ? null : res.metadata().get("truncated"));
            if (reply.isEmpty()) {
                // an empty bubble is not an answer: keep the turn (and its billed tokens) but show why, and never reuse it as context
                long aid = threads.insertAssistantMessage(threadId, "", "FAILED", truncated
                                ? "EMPTY_REPLY: the model used its whole output budget (" + maxOut + " tokens) before writing an answer, "
                                  + "which reasoning models can do. Raise \"Max output tokens\" in Settings or pick another model."
                                : "EMPTY_REPLY: the model returned no text.",
                        model.id(), model.providerCode(), model.modelIdentifier(), res.demo(), "APP", null, latency, ctx.summary());
                usage.record(u.id(), model.id(), null, null, aid, res.usage());
                return new TurnResult(threads.message(userMsgId), threads.message(aid), ctx.summary(), usageView(aid), cmd);
            }
            if (truncated) reply += "\n\n*(Reply cut off at the output limit of " + maxOut + " tokens. Ask me to continue.)*";
            long aid = threads.insertAssistantMessage(threadId, reply, "COMPLETE", null, model.id(),
                    model.providerCode(), model.modelIdentifier(), res.demo(), "APP", null, latency, ctx.summary());
            usage.record(u.id(), model.id(), null, null, aid, res.usage());
            return new TurnResult(threads.message(userMsgId), threads.message(aid), ctx.summary(), usageView(aid), cmd);
        } catch (ProviderException e) {
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            // stored as FAILED so the UI can show it; FAILED replies are never used as context
            long aid = threads.insertAssistantMessage(threadId, "", "FAILED", e.type() + ": " + e.getMessage(), model.id(),
                    model.providerCode(), model.modelIdentifier(), demo, "APP", null, latency, ctx.summary());
            return new TurnResult(threads.message(userMsgId), threads.message(aid), ctx.summary(), null, cmd);
        }
    }

    /** Explicit save commands: "Remember:", "Decision:", "Project memory:", "Constraint:". Nothing else is saved automatically. */
    CommandResult handleCommand(AuthUser u, ThreadService.Thread t, String text, long messageId) {
        Matcher m = COMMAND.matcher(text);
        if (!m.matches()) return null;
        String cmd = m.group(1).toLowerCase();
        String body = m.group(2).trim();
        Long project = t.projectId();
        try {
            MemoryService.Memory mem = switch (cmd) {
                case "remember" -> memories.create(u, MemoryService.Scope.USER, MemoryService.Category.NOTE, body, null, null, false,
                        MemoryService.Source.COMMAND, messageId);
                case "decision" -> memories.create(u, project != null ? MemoryService.Scope.PROJECT : MemoryService.Scope.USER,
                        MemoryService.Category.DECISION, body, project, null, false, MemoryService.Source.COMMAND, messageId);
                case "constraint" -> memories.create(u, project != null ? MemoryService.Scope.PROJECT : MemoryService.Scope.USER,
                        MemoryService.Category.CONSTRAINT, body, project, null, false, MemoryService.Source.COMMAND, messageId);
                default -> {
                    if (project == null) throw ApiException.badRequest("This thread is not linked to a project; link it first to save project memory");
                    yield memories.create(u, MemoryService.Scope.PROJECT, MemoryService.Category.PROJECT_FACT, body, project, null, false,
                            MemoryService.Source.COMMAND, messageId);
                }
            };
            return new CommandResult(cmd, mem, null);
        } catch (ApiException e) {
            return new CommandResult(cmd, null, e.getMessage());
        }
    }

    /** External (MCP) clients append their own user/assistant turns; no model is called and no usage is recorded. */
    public ThreadService.Message appendExternal(AuthUser u, long threadId, String role, String content, String clientName, String modelLabel) {
        threads.requireOwned(u, threadId);
        if (content == null || content.isBlank()) throw ApiException.badRequest("content must not be empty");
        if (content.length() > 50_000) throw ApiException.badRequest("content is limited to 50,000 characters");
        String client = clientName == null || clientName.isBlank() ? "external" : clientName.trim();
        if (client.length() > 80) client = client.substring(0, 80);
        String r = role == null ? "" : role.trim().toUpperCase();
        long id = switch (r) {
            case "USER" -> threads.insertUserMessage(threadId, content.trim(), "MCP", client);
            case "ASSISTANT" -> threads.insertAssistantMessage(threadId, content.trim(), "COMPLETE", null, null, null,
                    modelLabel == null || modelLabel.isBlank() ? null : modelLabel.trim(), false, "MCP", client, null, null);
            default -> throw ApiException.badRequest("role must be USER or ASSISTANT");
        };
        return threads.message(id);
    }

    public Map<String, Object> usageView(long messageId) {
        Map<String, Object> raw = usage.forMessage(messageId);
        if (raw == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inputTokens", raw.get("input_tokens"));
        out.put("outputTokens", raw.get("output_tokens"));
        out.put("totalTokens", raw.get("total_tokens"));
        out.put("source", raw.get("usage_source"));
        out.put("totalCost", raw.get("total_cost"));
        out.put("costBasis", raw.get("cost_basis"));
        out.put("pricingVersion", raw.get("pricing_version"));
        return out;
    }
}
