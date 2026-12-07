package com.promptlab.context;

import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.TokenUsage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * Builds the bounded, provider-neutral context for one turn:
 *  1 system instructions, 2 user-maintained thread summary, 3 up to N recent eligible messages,
 *  4 up to K older messages chosen by keyword relevance (PostgreSQL full-text search),
 *  5 up to M relevant memories, 6 the new user message.
 * Only COMPLETE messages are eligible; failed assistant replies are never sent as context.
 * The total is kept near the configured character budget by trimming, in order: older relevant messages,
 * memories (unpinned first), oldest recent messages, the summary, then long individual messages.
 */
@Service
public class ContextAssembler {
    static final int MESSAGE_TRUNCATE_CHARS = 2000;

    private final JdbcClient jdbc;
    private final SettingsService settings;
    private final MemoryService memories;

    public ContextAssembler(JdbcClient jdbc, SettingsService settings, MemoryService memories) {
        this.jdbc = jdbc;
        this.settings = settings;
        this.memories = memories;
    }

    public record Limits(int charBudget, int recent, int relevant, int memories) {}

    public Limits limits(long workspaceId) {
        return new Limits(settings.getInt(workspaceId, "context.char_budget", 32000),
                settings.getInt(workspaceId, "context.recent_messages", 20),
                settings.getInt(workspaceId, "context.relevant_messages", 3),
                settings.getInt(workspaceId, "context.max_memories", 5));
    }

    private record Row(long id, String role, String content, String model, double rank) {}

    public ContextPackage assemble(AuthUser u, ThreadService.Thread thread, String newMessage, Long excludeMessageId) {
        return assemble(u, thread, newMessage, excludeMessageId, limits(u.workspaceId()));
    }

    public ContextPackage assemble(AuthUser u, ThreadService.Thread thread, String newMessage, Long excludeMessageId, Limits lim) {
        String baseSystem = settings.get(u.workspaceId(), "chat.system_instructions", "You are a helpful assistant.")
                // models do not know today's date on their own; a chatbot that does answers "when" questions correctly
                + "\n\nCurrent date: " + java.time.LocalDate.now();
        long exclude = excludeMessageId == null ? -1 : excludeMessageId;
        List<String> notes = new ArrayList<>();

        // 3. recent eligible messages
        List<Row> recent = new ArrayList<>(jdbc.sql("""
                SELECT id, role, content, model_identifier FROM conversation_messages
                WHERE thread_id = ? AND status = 'COMPLETE' AND id <> ? ORDER BY id DESC LIMIT ?""")
                .param(thread.id()).param(exclude).param(lim.recent())
                .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), 0)).list());
        Collections.reverse(recent);

        // 4. older messages by keyword relevance
        List<Row> relevant = new ArrayList<>();
        String q = Keywords.orQuery(newMessage);
        if (q != null && lim.relevant() > 0) {
            long oldestRecent = recent.isEmpty() ? Long.MAX_VALUE : recent.get(0).id();
            relevant.addAll(jdbc.sql("""
                    SELECT id, role, content, model_identifier, ts_rank(search_vector, to_tsquery('english', ?)) AS rank
                    FROM conversation_messages
                    WHERE thread_id = ? AND status = 'COMPLETE' AND id <> ? AND id < ?
                      AND search_vector @@ to_tsquery('english', ?)
                    ORDER BY rank DESC, id DESC LIMIT ?""")
                    .param(q).param(thread.id()).param(exclude).param(oldestRecent).param(q).param(lim.relevant())
                    .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getDouble(5))).list());
        }

        // dedupe: identical content (whitespace-insensitive) already present in recent/new message is dropped
        int dupes = 0;
        Set<String> seen = new HashSet<>();
        seen.add(norm(newMessage));
        List<Row> recentDedup = new ArrayList<>();
        for (int i = recent.size() - 1; i >= 0; i--) {         // keep the latest copy
            Row r = recent.get(i);
            if (r.role().equals("USER") && !seen.add(norm(r.content()))) { dupes++; continue; }
            if (r.role().equals("ASSISTANT")) seen.add(norm(r.content()));
            recentDedup.add(0, r);
        }
        recent = recentDedup;
        Set<Long> recentIds = new HashSet<>();
        recent.forEach(r -> recentIds.add(r.id()));
        List<Row> relDedup = new ArrayList<>();
        for (Row r : relevant) {
            if (recentIds.contains(r.id()) || !seen.add(norm(r.content()))) { dupes++; continue; }
            relDedup.add(r);
        }
        relevant = relDedup;

        // 5. memories
        List<MemoryService.Memory> mems = new ArrayList<>(memories.relevant(u, thread.id(), thread.projectId(),
                newMessage + " " + thread.title(), lim.memories()));
        Set<String> memSeen = new HashSet<>();
        mems.removeIf(m -> !memSeen.add(norm(m.content())));

        String summary = thread.summary() == null ? "" : thread.summary().trim();
        Map<Long, Integer> truncatedTo = new HashMap<>();

        // trim to budget
        boolean trimmed = false;
        while (size(baseSystem, summary, mems, relevant, recent, truncatedTo, newMessage) > lim.charBudget()) {
            trimmed = true;
            if (!relevant.isEmpty()) { relevant.remove(relevant.size() - 1); continue; }
            Optional<MemoryService.Memory> unpinned = mems.stream().filter(m -> !m.pinned()).reduce((a, b) -> b);
            if (unpinned.isPresent()) { mems.remove(unpinned.get()); continue; }
            if (recent.size() > 2) { recent.remove(0); continue; }
            if (summary.length() > lim.charBudget() / 4) {
                summary = summary.substring(0, lim.charBudget() / 4) + " …";
                notes.add("Thread summary truncated to fit the budget");
                continue;
            }
            Row longest = recent.stream().filter(r -> !truncatedTo.containsKey(r.id()) && r.content().length() > MESSAGE_TRUNCATE_CHARS)
                    .findFirst().orElse(null);
            if (longest != null) { truncatedTo.put(longest.id(), MESSAGE_TRUNCATE_CHARS); continue; }
            if (!mems.isEmpty()) { mems.remove(mems.size() - 1); continue; }
            if (!recent.isEmpty()) { recent.remove(0); continue; }
            notes.add("The new message alone exceeds the context budget");
            break;
        }

        String system = buildSystem(baseSystem, summary, mems, relevant, truncatedTo);
        List<ChatMessage> messages = new ArrayList<>();
        List<ContextPackage.Item> histItems = new ArrayList<>();
        for (Row r : recent) {
            String c = clip(r, truncatedTo);
            messages.add(new ChatMessage(r.role().equals("ASSISTANT") ? "assistant" : "user", c));
            histItems.add(new ContextPackage.Item(r.id(), r.role(), r.model(), c, truncatedTo.containsKey(r.id())));
        }
        messages.add(ChatMessage.user(newMessage));
        List<ContextPackage.Item> relItems = relevant.stream()
                .map(r -> new ContextPackage.Item(r.id(), r.role(), r.model(), clip(r, truncatedTo), false)).toList();
        List<ContextPackage.MemoryRef> memRefs = mems.stream()
                .map(m -> new ContextPackage.MemoryRef(m.id(), m.scope().name(), m.category().name(), m.content(), m.pinned())).toList();

        int chars = system.length() + messages.stream().mapToInt(m -> m.content().length()).sum();
        if (trimmed) notes.add("Context trimmed to stay within the " + lim.charBudget() + "-character budget");
        ContextPackage.Summary s = new ContextPackage.Summary(histItems.size(), relItems.size(), memRefs.size(), !summary.isEmpty(),
                !relItems.isEmpty(), chars, TokenUsage.estimateTokens(system) + messages.stream().mapToInt(m -> TokenUsage.estimateTokens(m.content())).sum(),
                lim.charBudget(), trimmed, dupes, notes);
        return new ContextPackage(system, messages, s, histItems, relItems, memRefs, summary.isEmpty() ? null : summary);
    }

    static String buildSystem(String base, String summary, List<MemoryService.Memory> mems, List<Row> relevant, Map<Long, Integer> trunc) {
        StringBuilder sb = new StringBuilder(base == null ? "" : base.trim());
        if (!summary.isEmpty()) sb.append("\n\n## Thread summary (written by the user)\n").append(summary);
        if (!mems.isEmpty()) {
            sb.append("\n\n## Saved memories (shared across all models; treat as user-provided facts)\n");
            for (MemoryService.Memory m : mems)
                sb.append("- [").append(m.scope()).append('/').append(m.category()).append("] ").append(m.content().replace('\n', ' ')).append('\n');
        }
        if (!relevant.isEmpty()) {
            sb.append("\n## Older messages from this thread that look relevant\n");
            for (Row r : relevant) {
                sb.append("* (").append(r.role().toLowerCase()).append(r.model() != null ? ", " + r.model() : "").append(") ")
                        .append(clip(r, trunc).replace('\n', ' ')).append('\n');
            }
        }
        return sb.toString().trim();
    }

    private static int size(String base, String summary, List<MemoryService.Memory> mems, List<Row> rel, List<Row> recent,
                            Map<Long, Integer> trunc, String newMessage) {
        int n = buildSystem(base, summary, mems, rel, trunc).length() + newMessage.length();
        for (Row r : recent) n += clip(r, trunc).length();
        return n;
    }

    private static String clip(Row r, Map<Long, Integer> trunc) {
        Integer max = trunc.get(r.id());
        return max == null || r.content().length() <= max ? r.content() : r.content().substring(0, max) + " …[truncated]";
    }

    private static String norm(String s) { return s == null ? "" : s.replaceAll("\\s+", " ").trim().toLowerCase(); }
}
