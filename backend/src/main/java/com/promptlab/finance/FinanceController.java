package com.promptlab.finance;

import com.promptlab.auth.CurrentUser;
import com.promptlab.common.SseStreams;
import com.promptlab.finance.FinanceModels.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/finance")
@Tag(name = "Finance Ask & Profile")
public class FinanceController {
    private final FinanceProfileService profile;
    private final FinanceChatService chat;

    public FinanceController(FinanceProfileService profile, FinanceChatService chat) {
        this.profile = profile;
        this.chat = chat;
    }

    // ------------------------------------------------------------------ Field catalogue

    @GetMapping("/fields")
    @Operation(summary = "List the personal finance field catalogue with synonyms")
    public List<FinanceField> fields() {
        return profile.listFields();
    }

    @PostMapping("/fields")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add or update a finance field catalogue entry (admin only)")
    public FinanceField upsertField(@RequestBody FinanceField req) {
        return profile.upsertField(req);
    }

    // ------------------------------------------------------------------ Consent

    public record ConsentRequest(boolean rememberFacts) {}

    @GetMapping("/consent")
    @Operation(summary = "Get current user's fact memory consent preference")
    public FinanceProfileService.ConsentView getConsent() {
        return profile.getConsent(CurrentUser.get().id());
    }

    @PutMapping("/consent")
    @Operation(summary = "Set current user's fact memory consent preference")
    public FinanceProfileService.ConsentView setConsent(@RequestBody ConsentRequest req) {
        return profile.setConsent(CurrentUser.get(), req.rememberFacts());
    }

    // ------------------------------------------------------------------ Facts (user profile)

    public record UpsertManualRequest(String fieldKey, String rawValue, String period) {}
    public record EditFactRequest(String rawValue, String period) {}
    public record ConfirmSuggestionRequest(long messageId, String fieldKey, String rawValue, String period) {}
    public record DismissSuggestionRequest(long messageId, String fieldKey) {}
    public record UndoResult(boolean undone, FinanceFact restoredFact) {}

    @GetMapping("/facts")
    @Operation(summary = "List the caller's ACTIVE finance facts along with per-field SUPERSEDED history")
    public List<FinanceFact> listFacts() {
        return profile.listFactsWithHistory(CurrentUser.get().id());
    }

    @PostMapping("/facts")
    @Operation(summary = "Manually add or update one of the caller's finance facts")
    public FinanceFact addFact(@RequestBody UpsertManualRequest req) {
        return profile.addManualFact(CurrentUser.get(), req.fieldKey(), req.rawValue(), req.period());
    }

    @PutMapping("/facts/{id}")
    @Operation(summary = "Manually edit one of the caller's active finance facts (404 if owned by another user)")
    public FinanceFact editFact(@PathVariable long id, @RequestBody EditFactRequest req) {
        return profile.editManualFact(CurrentUser.get(), id, req.rawValue(), req.period());
    }

    @DeleteMapping("/facts/{id}")
    @Operation(summary = "Delete one of the caller's finance facts (404 if owned by another user)")
    public Map<String, Object> deleteFact(@PathVariable long id) {
        profile.deleteFact(CurrentUser.get(), id);
        return Map.of("deleted", true);
    }

    @PostMapping("/facts/{id}/undo")
    @Operation(summary = "Undo a saved fact, restoring its superseded predecessor to ACTIVE if one exists")
    public UndoResult undoFact(@PathVariable long id) {
        return new UndoResult(true, profile.undoFact(CurrentUser.get(), id).orElse(null));
    }

    @PostMapping("/facts/{id}/confirm")
    @Operation(summary = "Confirm a VAGUE fact as CLEAR (404 if owned by another user)")
    public FinanceFact confirmFact(@PathVariable long id) {
        return profile.confirmFact(CurrentUser.get(), id);
    }

    @PostMapping("/facts/confirm-suggestion")
    @Operation(summary = "Confirm and save a low-confidence memory suggestion chip")
    public FinanceFact confirmSuggestion(@RequestBody ConfirmSuggestionRequest req) {
        return profile.confirmSuggestedFact(CurrentUser.get(), req.messageId(), req.fieldKey(), req.rawValue(), req.period());
    }

    @PostMapping("/facts/dismiss-suggestion")
    @Operation(summary = "Ignore a low-confidence memory suggestion chip")
    public Map<String, Object> dismissSuggestion(@RequestBody DismissSuggestionRequest req) {
        profile.dismissSuggestedFact(CurrentUser.get(), req.messageId(), req.fieldKey());
        return Map.of("dismissed", true);
    }

    @DeleteMapping("/all")
    @Operation(summary = "Wipe all of the caller's finance facts, Ask chats, and consent preference")
    public Map<String, Object> deleteAll() {
        profile.deleteAllUserData(CurrentUser.get());
        return Map.of("deletedAll", true);
    }

    // ------------------------------------------------------------------ Prefill & Ask Chats

    @GetMapping("/form-prefill")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Pre-fill mapped form variable values from the caller's ACTIVE finance profile")
    public Map<String, String> formPrefill(@RequestParam long promptId) {
        return chat.formPrefill(CurrentUser.get(), promptId);
    }

    @GetMapping("/conversations")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "List the caller's own Ask conversations")
    public List<AskConversation> listConversations() {
        return chat.listConversations(CurrentUser.get());
    }

    @PostMapping("/conversations")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Start an Ask conversation from an approved task form, persisting mapped FORM facts")
    public FinanceChatService.StartResponse startConversation(@RequestBody FinanceChatService.StartRequest req) {
        return chat.startConversation(CurrentUser.get(), req);
    }

    @GetMapping("/conversations/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Get one Ask conversation with messages (404 if owned by another user, even for ADMIN)")
    public AskConversation getConversation(@PathVariable long id) {
        return chat.getConversation(CurrentUser.get(), id);
    }

    @DeleteMapping("/conversations/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Delete one of the caller's Ask conversations")
    public Map<String, Object> deleteConversation(@PathVariable long id) {
        chat.deleteConversation(CurrentUser.get(), id);
        return Map.of("deleted", true);
    }

    @GetMapping("/conversations/{id}/messages/{messageId}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Check one Ask message along with async extraction status")
    public FinanceChatService.MessageStatusResponse messageStatus(@PathVariable long id, @PathVariable long messageId) {
        return chat.getMessageStatus(CurrentUser.get(), id, messageId);
    }

    @PostMapping(value = "/conversations/{id}/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Stream a grounded Finance Ask reply and trigger async fact extraction")
    public SseEmitter streamMessage(@PathVariable long id, @RequestBody(required = false) FinanceChatService.StreamTurnRequest req) {
        SseStreams.Session sse = new SseStreams.Session(180_000L);
        chat.streamTurn(CurrentUser.get(), id, req, sse);
        return sse.emitter();
    }

    @PostMapping(value = "/conversations/{id}/compare/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Compare 1 to 3 models side-by-side grounded in the caller's finance profile")
    public SseEmitter streamCompare(@PathVariable long id, @RequestBody FinanceChatService.CompareStreamRequest req) {
        SseStreams.Session sse = new SseStreams.Session(180_000L);
        chat.streamCompareTurn(CurrentUser.get(), id, req, sse);
        return sse.emitter();
    }

    // ------------------------------------------------------------------ Admin aggregate counts only

    @GetMapping("/admin/stats")
    @PreAuthorize("hasAnyRole('ADMIN','ANALYST')")
    @Operation(summary = "Workspace-wide aggregate counts only (zero user values or PII)")
    public FinanceProfileService.AdminFinanceStats adminStats() {
        return profile.adminStats(CurrentUser.get());
    }
}
