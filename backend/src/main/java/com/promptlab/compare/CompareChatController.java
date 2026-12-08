package com.promptlab.compare;

import com.promptlab.auth.CurrentUser;
import com.promptlab.evals.EvalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;

@RestController
@RequestMapping("/api/compare-chats")
@Tag(name = "Compare chat: ask several models the same questions and grade them without a golden set")
public class CompareChatController {
    private final CompareChatService svc;

    public CompareChatController(CompareChatService svc) { this.svc = svc; }

    public record CreateRequest(@Size(max = 200) String title, String systemPrompt, List<Long> modelIds, Long judgeModelId, Long promptId) {}
    public record UpdateRequest(@Size(max = 200) String title, String systemPrompt, List<Long> modelIds, Long judgeModelId,
                                Boolean clearJudge, Boolean archived, Long promptId, Boolean clearPrompt) {}
    public record AskRequest(@NotBlank String question) {}
    public record JudgeRequest(Long judgeModelId) {}
    public record BestRequest(Long modelId) {}
    public record EditReplyRequest(String content, Boolean reset) {}
    public record GoldenRequest(String goldenAnswer, Long bestModelId) {}
    public record ManualGoldenRequest(@NotBlank String question, @NotBlank String referenceAnswer) {}
    public record RatingRequest(Integer rating, @Size(max = 500) String comment) {}
    public record ExportRequest(@Size(max = 160) String name, Long sessionId, Boolean allTeam) {}

    @GetMapping
    public List<CompareChatService.Session> list(@RequestParam(defaultValue = "false") boolean includeArchived,
                                                 @RequestParam(defaultValue = "false") boolean allTeam) {
        return svc.list(CurrentUser.get(), includeArchived, allTeam);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Start a compare chat with 2-6 models and an optional judge model")
    public CompareChatService.Session create(@Valid @RequestBody CreateRequest r) {
        return svc.create(CurrentUser.get(), r.title(), r.systemPrompt(), r.modelIds(), r.judgeModelId(), r.promptId());
    }

    @GetMapping("/{id}")
    public CompareChatService.SessionDetail get(@PathVariable long id) {
        return svc.detail(CurrentUser.get(), id);
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Rename, change models, system prompt or judge, archive or restore")
    public CompareChatService.Session update(@PathVariable long id, @Valid @RequestBody UpdateRequest r) {
        return svc.update(CurrentUser.get(), id, r.title(), r.systemPrompt(), r.modelIds(), r.judgeModelId(),
                Boolean.TRUE.equals(r.clearJudge()), r.archived(), r.promptId(), Boolean.TRUE.equals(r.clearPrompt()));
    }

    @PostMapping("/{id}/turns")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Ask a question; returns the turn with one pending answer per model. Then call the answer endpoint per model")
    public CompareChatService.Turn ask(@PathVariable long id, @Valid @RequestBody AskRequest r) {
        return svc.ask(CurrentUser.get(), id, r.question());
    }

    @PostMapping(value = "/{id}/turns/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Ask a question and stream every model's answer in parallel over SSE")
    public SseEmitter askStream(@PathVariable long id, @Valid @RequestBody AskRequest r) {
        return svc.askStream(CurrentUser.get(), id, r.question());
    }

    @GetMapping("/turns/{turnId}")
    public CompareChatService.Turn turn(@PathVariable long turnId) {
        return svc.turn(CurrentUser.get(), turnId);
    }

    @PostMapping("/turns/{turnId}/answers/{modelId}")
    @Operation(summary = "Get one model's answer (blocks until it replies). retry=true asks a failed model again")
    public CompareChatService.Reply answer(@PathVariable long turnId, @PathVariable long modelId,
                                           @RequestParam(defaultValue = "false") boolean retry) {
        return svc.answer(CurrentUser.get(), turnId, modelId, retry);
    }

    @PostMapping("/turns/{turnId}/ask-model/{modelId}")
    @Operation(summary = "Ask a newly added/current model to answer an earlier question in this compare chat")
    public CompareChatService.Reply askModelForTurn(@PathVariable long turnId, @PathVariable long modelId) {
        return svc.askModelForTurn(CurrentUser.get(), turnId, modelId);
    }

    @PostMapping(value = "/turns/{turnId}/answers/{modelId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Stream one model's answer (or retry) over SSE")
    public SseEmitter answerStream(@PathVariable long turnId, @PathVariable long modelId,
                                   @RequestParam(defaultValue = "false") boolean retry) {
        return svc.answerStream(CurrentUser.get(), turnId, modelId, retry);
    }

    @PostMapping("/turns/{turnId}/judge")
    @Operation(summary = "Reference-free LLM judge: compares the anonymised, shuffled answers and scores each 1-5")
    public CompareChatService.Turn judge(@PathVariable long turnId, @RequestBody(required = false) JudgeRequest r) {
        return svc.judge(CurrentUser.get(), turnId, r == null ? null : r.judgeModelId());
    }

    @PutMapping("/turns/{turnId}/best")
    @Operation(summary = "Pick the best answer (modelId null clears it). Picked turns form the golden set")
    public CompareChatService.Turn best(@PathVariable long turnId, @RequestBody BestRequest r) {
        return svc.pickBest(CurrentUser.get(), turnId, r.modelId());
    }

    @PutMapping("/turns/{turnId}/golden")
    @Operation(summary = "Set or edit the preferred golden reference answer for a turn")
    public CompareChatService.Turn setGolden(@PathVariable long turnId, @RequestBody GoldenRequest r) {
        return svc.setGolden(CurrentUser.get(), turnId, r.goldenAnswer(), r.bestModelId());
    }

    @PostMapping("/{sessionId}/golden/manual")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Add a manual question and preferred golden answer directly to the golden set")
    public CompareChatService.GoldenItem addManualGolden(@PathVariable long sessionId, @Valid @RequestBody ManualGoldenRequest r) {
        return svc.addManualGolden(CurrentUser.get(), sessionId, r.question(), r.referenceAnswer());
    }

    @PutMapping("/answers/{replyId}")
    @Operation(summary = "Edit (or reset) a model's response in compare mode")
    public CompareChatService.Reply editReply(@PathVariable long replyId, @RequestBody EditReplyRequest r) {
        return svc.editReply(CurrentUser.get(), replyId, r.content(), Boolean.TRUE.equals(r.reset()));
    }

    @PutMapping("/answers/{replyId}/rating")
    @Operation(summary = "Thumbs up (1), thumbs down (-1) with optional comment, or clear (0)")
    public CompareChatService.Reply rate(@PathVariable long replyId, @Valid @RequestBody RatingRequest r) {
        return svc.rate(CurrentUser.get(), replyId, r.rating(), r.comment());
    }

    @GetMapping("/stats")
    @Operation(summary = "Per-model scoreboard for one compare chat (sessionId) or all of yours")
    public CompareChatService.Stats stats(@RequestParam(required = false) Long sessionId) {
        return svc.stats(CurrentUser.get(), sessionId);
    }

    @GetMapping("/golden")
    @Operation(summary = "The golden set: questions with the answer you picked, edited, or added manually")
    public List<CompareChatService.GoldenItem> golden(@RequestParam(required = false) Long sessionId,
                                                      @RequestParam(defaultValue = "false") boolean allTeam) {
        return svc.golden(CurrentUser.get(), sessionId, allTeam);
    }

    @PostMapping("/golden/eval-suite")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Export the golden set to an LLM eval suite (reference answer + LLM-judge check per question)")
    public EvalService.SuiteDetail export(@Valid @RequestBody ExportRequest r) {
        return svc.exportToEvalSuite(CurrentUser.get(), r.name(), r.sessionId(), Boolean.TRUE.equals(r.allTeam()));
    }
}
