package com.promptlab.memory;

import com.promptlab.auth.CurrentUser;
import com.promptlab.finance.FinanceModels.FinanceField;
import com.promptlab.memory.MemoryModels.AdminMemoryStats;
import com.promptlab.memory.MemoryModels.MemoryItem;
import com.promptlab.memory.MemoryModels.MemoryKey;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/memory")
@Tag(name = "Your memory")
public class MemoryController {
    private final MemoryService memory;

    public MemoryController(MemoryService memory) {
        this.memory = memory;
    }

    public record MemorySettingsRequest(boolean memoryEnabled) {}
    public record ManualMemoryRequest(String type, String key, String text, String period, Boolean sensitive) {}
    public record EditMemoryRequest(String text, String rawValue, String period) {}
    public record ConfirmSuggestionRequest(long messageId, String type, String key, String fieldKey, String rawValue, String period, Boolean sensitive) {}
    public record DismissSuggestionRequest(long messageId, String key, String fieldKey) {}
    public record UndoResult(boolean undone, MemoryItem restoredMemory) {}

    @GetMapping("/keys")
    @Operation(summary = "List the general memory keys catalogue and finance keys")
    public List<MemoryKey> listKeys() {
        return memory.listAllKeys();
    }

    @PostMapping("/finance-fields")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Add or update a finance field catalogue entry (admin only)")
    public FinanceField upsertFinanceField(@RequestBody FinanceField req) {
        return memory.upsertFinanceField(req);
    }

    @GetMapping("/settings")
    @Operation(summary = "Get whether long-term memory is enabled for the caller")
    public MemoryService.MemorySettingsView getSettings() {
        return new MemoryService.MemorySettingsView(memory.isMemoryEnabled(CurrentUser.get().id()));
    }

    @PutMapping("/settings")
    @Operation(summary = "Enable or disable long-term memory for the caller")
    public MemoryService.MemorySettingsView setSettings(@RequestBody MemorySettingsRequest req) {
        return memory.setMemoryEnabled(CurrentUser.get(), req.memoryEnabled());
    }

    @GetMapping
    @Operation(summary = "List the caller's ACTIVE memories (confirmed & vague) with edit history")
    public List<MemoryItem> listMemories(@RequestParam(required = false) String types) {
        List<String> typeFilter = null;
        if (types != null && !types.isBlank()) {
            typeFilter = Arrays.stream(types.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        }
        return memory.listActiveMemories(CurrentUser.get().id(), typeFilter, true, true);
    }

    @PostMapping
    @Operation(summary = "Manually add or update one of the caller's memories")
    public MemoryItem addMemory(@RequestBody ManualMemoryRequest req) {
        return memory.addManualMemory(CurrentUser.get(), req.type(), req.key(), req.text(), req.period(), req.sensitive());
    }

    @PutMapping("/{id}")
    @Operation(summary = "Edit one of the caller's active memories (404 if owned by another user)")
    public MemoryItem editMemory(@PathVariable long id, @RequestBody EditMemoryRequest req) {
        String txt = req.text() != null && !req.text().isBlank() ? req.text() : req.rawValue();
        return memory.editManualMemory(CurrentUser.get(), id, txt, req.period());
    }

    @DeleteMapping("/{id}")
    @Operation(summary = "Delete one of the caller's memories (404 if owned by another user)")
    public Map<String, Object> deleteMemory(@PathVariable long id) {
        memory.deleteMemory(CurrentUser.get(), id);
        return Map.of("deleted", true);
    }

    @PostMapping("/{id}/undo")
    @Operation(summary = "Undo a saved memory and restore its predecessor if one exists")
    public UndoResult undoMemory(@PathVariable long id) {
        return new UndoResult(true, memory.undoMemory(CurrentUser.get(), id).orElse(null));
    }

    @PostMapping("/{id}/confirm")
    @Operation(summary = "Confirm a VAGUE memory as CLEAR (404 if owned by another user)")
    public MemoryItem confirmMemory(@PathVariable long id) {
        return memory.confirmMemory(CurrentUser.get(), id);
    }

    @PostMapping("/confirm-suggestion")
    @Operation(summary = "Confirm and save a low-confidence or sensitive suggestion chip")
    public MemoryItem confirmSuggestion(@RequestBody ConfirmSuggestionRequest req) {
        String k = req.key() != null && !req.key().isBlank() ? req.key() : req.fieldKey();
        return memory.confirmSuggestion(CurrentUser.get(), req.messageId(), req.type(), k, req.rawValue(), req.period(), req.sensitive());
    }

    @PostMapping("/dismiss-suggestion")
    @Operation(summary = "Ignore a suggestion chip")
    public Map<String, Object> dismissSuggestion(@RequestBody DismissSuggestionRequest req) {
        String k = req.key() != null && !req.key().isBlank() ? req.key() : req.fieldKey();
        memory.dismissSuggestion(CurrentUser.get(), req.messageId(), k);
        return Map.of("dismissed", true);
    }

    @DeleteMapping("/chats")
    @Operation(summary = "Delete all of the caller's Ask chats while keeping saved memories")
    public Map<String, Object> deleteAllChats() {
        memory.deleteAllUserChats(CurrentUser.get());
        return Map.of("deletedChats", true);
    }

    @DeleteMapping("/all")
    @Operation(summary = "Forget everything: wipe all memories and all Ask chats for the caller")
    public Map<String, Object> deleteAll() {
        memory.deleteAllUserData(CurrentUser.get());
        return Map.of("deletedAll", true);
    }

    @GetMapping("/export")
    @Operation(summary = "Export all memories and conversation metadata for the caller as JSON")
    public Map<String, Object> exportMyData() {
        return memory.exportUserData(CurrentUser.get());
    }

    @GetMapping("/admin/stats")
    @PreAuthorize("hasAnyRole('ADMIN','ANALYST')")
    @Operation(summary = "Workspace-wide aggregate counts only (zero user text or PII)")
    public AdminMemoryStats adminStats() {
        return memory.adminStats(CurrentUser.get());
    }
}
