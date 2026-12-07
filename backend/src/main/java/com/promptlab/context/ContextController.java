package com.promptlab.context;

import com.promptlab.auth.AuthUser;
import com.promptlab.auth.CurrentUser;
import com.promptlab.common.ApiException;
import com.promptlab.common.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api")
@Tag(name = "Shared context: threads, messages, memories")
public class ContextController {
    private final ThreadService threads;
    private final MemoryService memories;
    private final ChatService chat;
    private final ContextAssembler assembler;

    public ContextController(ThreadService threads, MemoryService memories, ChatService chat, ContextAssembler assembler) {
        this.threads = threads;
        this.memories = memories;
        this.chat = chat;
        this.assembler = assembler;
    }

    private final ThreadService.MemoryAccess access() { return memories::requireProjectMember; }

    // ------------------------------------------------------------------ threads
    public record CreateThreadRequest(@Size(max = 200) String title, Long projectId) {}
    public record UpdateThreadRequest(@Size(max = 200) String title, Boolean archived, Long projectId, Boolean clearProject) {}
    public record SummaryRequest(@NotNull @Size(max = 4000) String summary) {}
    public record SendRequest(@NotBlank String content, @NotNull Long modelId) {}
    public record PreviewRequest(@NotBlank String message) {}
    public record ExternalMessageRequest(@NotBlank String role, @NotBlank String content, String clientName, String modelLabel) {}

    @GetMapping("/threads")
    public PageResponse<ThreadService.Thread> listThreads(@RequestParam(required = false) String q, @RequestParam(required = false) Long projectId,
                                                          @RequestParam(defaultValue = "false") boolean includeArchived,
                                                          @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return threads.list(CurrentUser.get(), q, projectId, includeArchived, page, size);
    }

    @PostMapping("/threads")
    @ResponseStatus(HttpStatus.CREATED)
    public ThreadService.Thread createThread(@Valid @RequestBody CreateThreadRequest r) {
        return threads.create(CurrentUser.get(), r.title(), r.projectId(), access());
    }

    @GetMapping("/threads/{id}")
    public Map<String, Object> getThread(@PathVariable long id, @RequestParam(required = false) Integer limit) {
        AuthUser u = CurrentUser.get();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("thread", threads.requireOwned(u, id));
        List<Map<String, Object>> msgs = new ArrayList<>();
        for (ThreadService.Message m : threads.messages(u, id, limit, null)) {
            Map<String, Object> mm = new LinkedHashMap<>(com.promptlab.common.Jsons.MAPPER.convertValue(m, Map.class));
            if (m.role().equals("ASSISTANT") && m.modelId() != null) mm.put("usage", chat.usageView(m.id()));
            msgs.add(mm);
        }
        out.put("messages", msgs);
        return out;
    }

    @PatchMapping("/threads/{id}")
    public ThreadService.Thread updateThread(@PathVariable long id, @Valid @RequestBody UpdateThreadRequest r) {
        boolean setProject = r.projectId() != null || Boolean.TRUE.equals(r.clearProject());
        return threads.update(CurrentUser.get(), id, r.title(), r.archived(), r.projectId(), setProject, access());
    }

    @PutMapping("/threads/{id}/summary")
    @Operation(summary = "Edit the user-maintained thread summary (no AI call)")
    public ThreadService.Thread summary(@PathVariable long id, @Valid @RequestBody SummaryRequest r) {
        return threads.updateSummary(CurrentUser.get(), id, r.summary());
    }

    @GetMapping("/threads/{id}/messages")
    public List<ThreadService.Message> messages(@PathVariable long id, @RequestParam(required = false) Integer limit,
                                                @RequestParam(required = false) Long beforeId) {
        return threads.messages(CurrentUser.get(), id, limit, beforeId);
    }

    @PostMapping("/threads/{id}/messages")
    @Operation(summary = "Send a turn to any model; the thread may switch providers on every turn")
    public ChatService.TurnResult send(@PathVariable long id, @Valid @RequestBody SendRequest r) {
        return chat.send(CurrentUser.get(), id, r.content(), r.modelId());
    }

    @PostMapping("/threads/{id}/messages/external")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Append a user/assistant message produced by an external (MCP) client")
    public ThreadService.Message appendExternal(@PathVariable long id, @Valid @RequestBody ExternalMessageRequest r) {
        return chat.appendExternal(CurrentUser.get(), id, r.role(), r.content(), r.clientName(), r.modelLabel());
    }

    @PostMapping("/threads/{id}/context-preview")
    @Operation(summary = "Show exactly what context would be sent for this message (no model call)")
    public ContextPackage preview(@PathVariable long id, @Valid @RequestBody PreviewRequest r) {
        return chat.preview(CurrentUser.get(), id, r.message());
    }

    // ------------------------------------------------------------------ context for external tools
    public record RelevantRequest(@NotBlank @Size(max = 10000) String task, Long threadId, Long projectId, Integer maxMemories) {}

    @PostMapping("/context/relevant")
    @Operation(summary = "Relevant context for a new task: memories plus (if threadId) the bounded thread context")
    public Map<String, Object> relevant(@Valid @RequestBody RelevantRequest r) {
        AuthUser u = CurrentUser.get();
        Map<String, Object> out = new LinkedHashMap<>();
        int max = r.maxMemories() == null ? 5 : Math.max(1, Math.min(20, r.maxMemories()));
        if (r.threadId() != null) {
            ThreadService.Thread t = threads.requireOwned(u, r.threadId());
            ContextAssembler.Limits l = assembler.limits(u.workspaceId());
            ContextPackage pkg = assembler.assemble(u, t, r.task(), null, new ContextAssembler.Limits(l.charBudget(), l.recent(), l.relevant(), max));
            out.put("thread", Map.of("id", t.id(), "title", t.title(), "summary", t.summary()));
            out.put("memories", pkg.memories());
            out.put("recentMessages", pkg.history());
            out.put("relevantOlderMessages", pkg.relevant());
            out.put("summary", pkg.summary());
        } else {
            if (r.projectId() != null) memories.requireProjectMember(u, r.projectId());
            out.put("memories", memories.relevant(u, null, r.projectId(), r.task(), max).stream()
                    .map(m -> new ContextPackage.MemoryRef(m.id(), m.scope().name(), m.category().name(), m.content(), m.pinned())).toList());
        }
        return out;
    }

    // ------------------------------------------------------------------ memories
    public record CreateMemoryRequest(@NotNull MemoryService.Scope scope, @NotNull MemoryService.Category category,
                                      @NotBlank @Size(max = 4000) String content, Long projectId, Long threadId, Boolean pinned,
                                      String source) {}
    public record UpdateMemoryRequest(@Size(max = 4000) String content, MemoryService.Category category, Boolean pinned, Boolean active) {}
    public record SaveMessageRequest(@NotNull MemoryService.Scope scope, @NotNull MemoryService.Category category,
                                     @Size(max = 4000) String content, Long projectId, Boolean pinned) {}

    @GetMapping("/memories")
    public PageResponse<MemoryService.Memory> searchMemories(@RequestParam(required = false) String q,
                                                             @RequestParam(required = false) MemoryService.Scope scope,
                                                             @RequestParam(required = false) MemoryService.Category category,
                                                             @RequestParam(required = false) Long projectId,
                                                             @RequestParam(required = false) Long threadId,
                                                             @RequestParam(required = false) Boolean pinned,
                                                             @RequestParam(defaultValue = "false") boolean includeInactive,
                                                             @RequestParam(required = false) Integer page,
                                                             @RequestParam(required = false) Integer size) {
        return memories.search(CurrentUser.get(),
                new MemoryService.SearchFilter(q, scope, category, projectId, threadId, pinned, includeInactive), page, size);
    }

    @PostMapping("/memories")
    @ResponseStatus(HttpStatus.CREATED)
    public MemoryService.Memory createMemory(@Valid @RequestBody CreateMemoryRequest r) {
        MemoryService.Source src = "MCP".equalsIgnoreCase(r.source()) ? MemoryService.Source.MCP : MemoryService.Source.MANUAL;
        return memories.create(CurrentUser.get(), r.scope(), r.category(), r.content(), r.projectId(), r.threadId(),
                Boolean.TRUE.equals(r.pinned()), src, null);
    }

    @GetMapping("/memories/{id}")
    public MemoryService.Memory getMemory(@PathVariable long id) { return memories.get(CurrentUser.get(), id); }

    @PatchMapping("/memories/{id}")
    public MemoryService.Memory updateMemory(@PathVariable long id, @Valid @RequestBody UpdateMemoryRequest r) {
        return memories.update(CurrentUser.get(), id, r.content(), r.category(), r.pinned(), r.active());
    }

    @DeleteMapping("/memories/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMemory(@PathVariable long id) { memories.delete(CurrentUser.get(), id); }

    @PostMapping("/messages/{messageId}/memories")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Save a conversation message (or an edited excerpt of it) as a durable memory")
    public MemoryService.Memory saveMessage(@PathVariable long messageId, @Valid @RequestBody SaveMessageRequest r) {
        AuthUser u = CurrentUser.get();
        ThreadService.Message m = threads.requireOwnedMessage(u, messageId);
        if (m.status().equals("FAILED")) throw ApiException.badRequest("Failed replies cannot be saved as memory");
        String content = r.content() == null || r.content().isBlank() ? m.content() : r.content();
        Long projectId = r.projectId();
        if (r.scope() == MemoryService.Scope.PROJECT && projectId == null) projectId = threads.requireOwned(u, m.threadId()).projectId();
        Long threadId = r.scope() == MemoryService.Scope.THREAD ? m.threadId() : null;
        return memories.create(u, r.scope(), r.category(), content, projectId, threadId, Boolean.TRUE.equals(r.pinned()),
                MemoryService.Source.MESSAGE, messageId);
    }
}
