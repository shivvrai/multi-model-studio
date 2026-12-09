package com.promptlab.memory;

import com.promptlab.auth.CurrentUser;
import com.promptlab.common.SseStreams;
import com.promptlab.experiments.CostEstimateService;
import com.promptlab.memory.MemoryModels.AskConversationSummary;
import com.promptlab.memory.MemoryModels.AskMessageDto;
import com.promptlab.prompts.PromptService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ask")
@Tag(name = "Consumer Ask Chat")
public class AskChatController {
    private final AskChatService chat;
    private final PromptService prompts;

    public AskChatController(AskChatService chat, PromptService prompts) {
        this.chat = chat;
        this.prompts = prompts;
    }

    public record PrimaryModelRequest(long modelId) {}
    public record AssistantRequest(long promptId) {}
    public record UpdateConversationRequest(String title, Boolean pinned) {}
    public record RetryRequest(String responseDetail, String outputFormat) {}
    public record RatingRequest(Integer vote) {}
    public record JudgeTurnRequest(Long judgeModelId, String rubric) {}
    public record PersonalAssistantRequest(String name, String description, String systemInstructions,
                                           List<String> memoryTypes, Boolean memoryWrite) {}

    @GetMapping("/assistants")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "List approved shared assistants plus caller's own personal assistants")
    public List<PromptService.ConsumerPrompt> assistants(@RequestParam(required = false) String q,
                                                         @RequestParam(required = false) String category) {
        return chat.listAssistants(CurrentUser.get(), q, category);
    }

    @GetMapping("/personal-assistants")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "List only the caller's own private personal assistants")
    public List<PromptService.PersonalAssistant> listPersonalAssistants() {
        return prompts.listPersonalAssistants(CurrentUser.get());
    }

    @PostMapping("/personal-assistants")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Create a private personal assistant visible and usable only by the caller")
    public PromptService.PersonalAssistant createPersonalAssistant(@RequestBody PersonalAssistantRequest req) {
        if (req == null) throw com.promptlab.common.ApiException.badRequest("Request body required");
        return prompts.createPersonalAssistant(CurrentUser.get(), req.name(), req.description(),
                req.systemInstructions(), req.memoryTypes(), req.memoryWrite());
    }

    @PutMapping("/personal-assistants/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Update one of the caller's own personal assistants (404 for anyone else)")
    public PromptService.PersonalAssistant updatePersonalAssistant(@PathVariable long id, @RequestBody PersonalAssistantRequest req) {
        if (req == null) throw com.promptlab.common.ApiException.badRequest("Request body required");
        return prompts.updatePersonalAssistant(CurrentUser.get(), id, req.name(), req.description(),
                req.systemInstructions(), req.memoryTypes(), req.memoryWrite());
    }

    @DeleteMapping("/personal-assistants/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Delete one of the caller's own personal assistants (404 for anyone else)")
    public Map<String, Object> deletePersonalAssistant(@PathVariable long id) {
        prompts.deletePersonalAssistant(CurrentUser.get(), id);
        return Map.of("deleted", true);
    }

    @GetMapping("/form-prefill")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Pre-fill mapped form variable values from caller's confirmed memories")
    public Map<String, String> formPrefill(@RequestParam long promptId) {
        return chat.formPrefill(CurrentUser.get(), promptId);
    }

    @PostMapping("/estimate")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Estimate input/output tokens and cost for 1-4 selected models before sending")
    public CostEstimateService.Estimate estimate(@RequestBody AskChatService.EstimateRequest req) {
        return chat.estimateTurn(CurrentUser.get(), req);
    }

    @GetMapping("/conversations")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "List the caller's own Ask conversations with token and cost totals")
    public List<AskConversationSummary> listConversations() {
        return chat.listConversations(CurrentUser.get());
    }

    @PostMapping("/conversations")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Start a regular or temporary Ask conversation from an approved assistant")
    public AskChatService.StartResponse startConversation(@RequestBody AskChatService.StartRequest req) {
        return chat.startConversation(CurrentUser.get(), req);
    }

    @GetMapping("/conversations/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Get one Ask conversation with messages (404 if owned by another user, even ADMIN)")
    public AskConversationSummary getConversation(@PathVariable long id) {
        return chat.getConversation(CurrentUser.get(), id);
    }

    @PutMapping("/conversations/{id}/primary-model")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Set the primary model for continuing a conversation")
    public AskConversationSummary setPrimaryModel(@PathVariable long id, @RequestBody PrimaryModelRequest req) {
        return chat.setPrimaryModel(CurrentUser.get(), id, req.modelId());
    }

    @PutMapping("/conversations/{id}/assistant")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Switch the active assistant (system prompt & memory scope) in a conversation")
    public AskConversationSummary setAssistant(@PathVariable long id, @RequestBody AssistantRequest req) {
        return chat.setAssistant(CurrentUser.get(), id, req.promptId());
    }

    @PatchMapping("/conversations/{id}")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Rename or pin/unpin one of the caller's Ask conversations")
    public AskConversationSummary updateConversation(@PathVariable long id, @RequestBody UpdateConversationRequest req) {
        if (req == null) throw com.promptlab.common.ApiException.badRequest("Request body required");
        return chat.updateConversation(CurrentUser.get(), id, req.title(), req.pinned());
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
    @Operation(summary = "Fetch one Ask message along with async extraction status")
    public AskChatService.MessageStatusResponse messageStatus(@PathVariable long id, @PathVariable long messageId) {
        return chat.getMessageStatus(CurrentUser.get(), id, messageId);
    }

    @PutMapping("/messages/{messageId}/rating")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Rate an assistant reply (1 = upvote, -1 = downvote, null = clear)")
    public AskMessageDto rateMessage(@PathVariable long messageId, @RequestBody RatingRequest req) {
        return chat.rateMessage(CurrentUser.get(), messageId, req.vote());
    }

    @PostMapping("/conversations/{id}/turns/{userMessageId}/judge")
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Run anonymised LLM-as-judge rubric comparison across 2-4 model replies in a turn")
    public AskChatService.JudgeTurnResponse judgeTurn(@PathVariable long id,
                                                      @PathVariable long userMessageId,
                                                      @RequestBody(required = false) JudgeTurnRequest req) {
        return chat.judgeTurn(CurrentUser.get(), id, userMessageId,
                req == null ? null : req.judgeModelId(),
                req == null ? null : req.rubric());
    }

    @PostMapping(value = "/conversations/{id}/messages/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Stream replies for 1-4 selected models concurrently and trigger async memory extraction")
    public SseEmitter streamMessage(@PathVariable long id,
                                    @RequestBody(required = false) AskChatService.StreamTurnRequest req) {
        SseStreams.Session sse = new SseStreams.Session(180_000L);
        chat.streamTurn(CurrentUser.get(), id, req, sse);
        return sse.emitter();
    }

    @PostMapping(value = "/conversations/{id}/messages/{messageId}/retry/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAnyRole('CONSUMER','ADMIN','PROMPT_CREATOR')")
    @Operation(summary = "Retry a single failed/timed-out model response in place")
    public SseEmitter retryMessage(@PathVariable long id, @PathVariable long messageId,
                                   @RequestBody(required = false) RetryRequest req) {
        SseStreams.Session sse = new SseStreams.Session(180_000L);
        chat.retryMessage(CurrentUser.get(), id, messageId,
                req == null ? null : req.responseDetail(), req == null ? null : req.outputFormat(), sse);
        return sse.emitter();
    }
}
