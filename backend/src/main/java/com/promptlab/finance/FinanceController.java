package com.promptlab.finance;

import com.promptlab.auth.CurrentUser;
import com.promptlab.common.SseStreams;
import com.promptlab.finance.FinanceModels.*;
import com.promptlab.memory.*;
import com.promptlab.memory.MemoryModels.AdminMemoryStats;
import com.promptlab.memory.MemoryModels.AskConversationSummary;
import com.promptlab.memory.MemoryModels.MemoryItem;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * Compatibility API facade under /api/finance delegating directly to the general {@link MemoryService} and
 * {@link AskChatService} (all rows live in user_memories / ask_conversations).
 */
@RestController
@RequestMapping("/api/finance")
@Tag(name = "Finance Ask & Profile")
public class FinanceController {
    private final MemoryService memory;
    private final AskChatService chat;

    public FinanceController(MemoryService memory, AskChatService chat) {
        this.memory = memory;
        this.chat = chat;
    }

    @GetMapping("/fields")
    @Operation(summary = "List the personal finance field catalogue with synonyms")
    public List<FinanceField> fields() {
        return memory.listFinanceFields();
    }

    @PostMapping("/fields")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add or update a finance field catalogue entry (admin only)")
    public FinanceField upsertField(@RequestBody FinanceField req) {
        return memory.upsertFinanceField(req);
    }

    public record ConsentRequest(boolean rememberFacts) {}
    public record ConsentView(boolean rememberFacts, Object updatedAt) {}

    @GetMapping("/consent")
    public ConsentView getConsent() {
        return new ConsentView(memory.isMemoryEnabled(CurrentUser.get().id()), null);
    }

    @PutMapping("/consent")
    public ConsentView setConsent(@RequestBody ConsentRequest req) {
        var res = memory.setMemoryEnabled(CurrentUser.get(), req.rememberFacts());
        return new ConsentView(res.memoryEnabled(), null);
    }

    public record UpsertManualRequest(String fieldKey, String rawValue, String period) {}
    public record EditFactRequest(String rawValue, String period) {}
    public record ConfirmSuggestionRequest(long messageId, String fieldKey, String rawValue, String period) {}
    public record DismissSuggestionRequest(long messageId, String fieldKey) {}
    public record UndoResult(boolean undone, FinanceFact restoredFact) {}
    public record AdminFinanceStats(long usersWithSavedFacts, long activeFactsCount,
                                    long clearFactsCount, long vagueFactsCount, long askConversationsCount) {}

    @GetMapping("/facts")
    public List<FinanceFact> listFacts() {
        return memory.listActiveFinanceFacts(CurrentUser.get().id(), true);
    }

    @PostMapping("/facts")
    public FinanceFact addFact(@RequestBody UpsertManualRequest req) {
        MemoryItem saved = memory.addManualMemory(CurrentUser.get(), "FINANCE", req.fieldKey(), req.rawValue(), req.period(), false);
        return saved.toFinanceFact(null);
    }

    @PutMapping("/facts/{id}")
    public FinanceFact editFact(@PathVariable long id, @RequestBody EditFactRequest req) {
        return memory.editManualMemory(CurrentUser.get(), id, req.rawValue(), req.period()).toFinanceFact(null);
    }

    @DeleteMapping("/facts/{id}")
    public Map<String, Object> deleteFact(@PathVariable long id) {
        memory.deleteMemory(CurrentUser.get(), id);
        return Map.of("deleted", true);
    }

    @PostMapping("/facts/{id}/undo")
    public UndoResult undoFact(@PathVariable long id) {
        FinanceFact restored = memory.undoMemory(CurrentUser.get(), id).map(m -> m.toFinanceFact(null)).orElse(null);
        return new UndoResult(true, restored);
    }

    @PostMapping("/facts/{id}/confirm")
    public FinanceFact confirmFact(@PathVariable long id) {
        return memory.confirmMemory(CurrentUser.get(), id).toFinanceFact(null);
    }

    @PostMapping("/facts/confirm-suggestion")
    public FinanceFact confirmSuggestion(@RequestBody ConfirmSuggestionRequest req) {
        return memory.confirmSuggestion(CurrentUser.get(), req.messageId(), "FINANCE", req.fieldKey(),
                req.rawValue(), req.period(), false).toFinanceFact(null);
    }

    @PostMapping("/facts/dismiss-suggestion")
    public Map<String, Object> dismissSuggestion(@RequestBody DismissSuggestionRequest req) {
        memory.dismissSuggestion(CurrentUser.get(), req.messageId(), req.fieldKey());
        return Map.of("dismissed", true);
    }

    @DeleteMapping("/all")
    public Map<String, Object> deleteAll() {
        memory.deleteAllUserData(CurrentUser.get());
        return Map.of("deletedAll", true);
    }

    @GetMapping("/form-prefill")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public Map<String, String> formPrefill(@RequestParam long promptId) {
        return chat.formPrefill(CurrentUser.get(), promptId);
    }

    @GetMapping("/conversations")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public List<AskConversationSummary> listConversations() {
        return chat.listConversations(CurrentUser.get());
    }

    @PostMapping("/conversations")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskChatService.StartResponse startConversation(@RequestBody AskChatService.StartRequest req) {
        return chat.startConversation(CurrentUser.get(), req);
    }

    @GetMapping("/conversations/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskConversationSummary getConversation(@PathVariable long id) {
        return chat.getConversation(CurrentUser.get(), id);
    }

    @DeleteMapping("/conversations/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public Map<String, Object> deleteConversation(@PathVariable long id) {
        chat.deleteConversation(CurrentUser.get(), id);
        return Map.of("deleted", true);
    }

    @GetMapping("/conversations/{id}/messages/{messageId}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public AskChatService.MessageStatusResponse messageStatus(@PathVariable long id, @PathVariable long messageId) {
        return chat.getMessageStatus(CurrentUser.get(), id, messageId);
    }

    @PostMapping(value = "/conversations/{id}/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public SseEmitter streamMessage(@PathVariable long id, @RequestBody(required = false) AskChatService.StreamTurnRequest req) {
        SseStreams.Session sse = new SseStreams.Session(180_000L);
        chat.streamTurn(CurrentUser.get(), id, req, sse);
        return sse.emitter();
    }

    @PostMapping(value = "/conversations/{id}/compare/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    public SseEmitter streamCompare(@PathVariable long id, @RequestBody AskChatService.CompareStreamRequest req) {
        SseStreams.Session sse = new SseStreams.Session(180_000L);
        chat.streamCompareTurn(CurrentUser.get(), id, req, sse);
        return sse.emitter();
    }

    @GetMapping("/admin/stats")
    @PreAuthorize("hasAnyRole('ADMIN','ANALYST')")
    public AdminFinanceStats adminStats() {
        AdminMemoryStats stats = memory.adminStats(CurrentUser.get());
        long fin = stats.memoriesByType().getOrDefault("FINANCE", 0L);
        long total = stats.memoriesByType().values().stream().mapToLong(Long::longValue).sum();
        long clear = Math.max(0L, total - stats.vagueCount());
        return new AdminFinanceStats(stats.usersWithMemoryOn(), Math.max(fin, total), clear, stats.vagueCount(), 0L);
    }
}
