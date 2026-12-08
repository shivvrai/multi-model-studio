package com.promptlab.unit;

import com.promptlab.experiments.AskAnswerSupport;
import com.promptlab.experiments.ExperimentService;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class AskAnswerSupportTest {

    @Test
    void extractsConfidenceFromPlainAndFencedJson() {
        assertThat(AskAnswerSupport.extractConfidence("{\"confidence\": 0.92, \"answer\": \"High\"}"))
                .isCloseTo(0.92, within(1e-6));
        assertThat(AskAnswerSupport.extractConfidence("```json\n{\"confidenceScore\": 85}\n```"))
                .isCloseTo(0.85, within(1e-6));
        assertThat(AskAnswerSupport.extractConfidence("{\"summary\": \"no score\"}")).isNull();
        assertThat(AskAnswerSupport.extractConfidence("Plain text response")).isNull();
        assertThat(AskAnswerSupport.extractConfidence("{\"confidence\": 150}")).isNull();
        assertThat(AskAnswerSupport.extractConfidence("{\"confidence\": -0.1}")).isNull();
    }

    @Test
    void sortsHighestConfidenceFirstThenCompletionOrderThenFailuresLast() {
        OffsetDateTime t0 = OffsetDateTime.parse("2026-12-08T10:00:00Z");
        var failedFirst = run(1, "FAILED", null, t0);
        var noConfLater = run(2, "SUCCEEDED", null, t0.plusSeconds(8));
        var noConfEarlier = run(3, "SUCCEEDED", null, t0.plusSeconds(3));
        var confLow = run(4, "SUCCEEDED", 0.58, t0.plusSeconds(1));
        var confHigh = run(5, "SUCCEEDED", 0.94, t0.plusSeconds(5));
        var active = run(6, "RUNNING", null, null);
        var timeout = run(7, "TIMEOUT", null, t0.plusSeconds(10));

        List<ExperimentService.RunView> sorted = AskAnswerSupport.sortRunsForAsk(
                List.of(failedFirst, noConfLater, noConfEarlier, confLow, confHigh, active, timeout));

        assertThat(sorted).extracting(ExperimentService.RunView::id)
                .containsExactly(5L, 4L, 3L, 2L, 6L, 1L, 7L);
    }

    private static ExperimentService.RunView run(long id, String status, Double confidence, OffsetDateTime completedAt) {
        return new ExperimentService.RunView(
                id, 1L, "openai", "gpt-6-luna", "GPT-6 Luna", 1, null, false,
                status, true, status.equals("SUCCEEDED") ? "ok" : null, null, null, 120,
                null, "NOT_APPLICABLE", null, false, "NOT_APPLICABLE",
                null, null, null, null, null, completedAt, confidence, null, null);
    }
}
