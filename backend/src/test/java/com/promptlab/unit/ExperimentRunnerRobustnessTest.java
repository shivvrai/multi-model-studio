package com.promptlab.unit;

import com.promptlab.admin.SettingsService;
import com.promptlab.experiments.ExperimentRepository;
import com.promptlab.experiments.ExperimentRunner;
import com.promptlab.json.JsonValidationService;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.providers.ProviderGateway;
import com.promptlab.usage.UsageService;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

/** A failure inside the runner must end the run as FAILED, never leave it PENDING/RUNNING (the UI would poll forever). */
class ExperimentRunnerRobustnessTest {

    @Test
    void unexpectedErrorMarksTheRunFailedInsteadOfLeavingItPending() {
        ExperimentRepository repo = mock(ExperimentRepository.class);
        when(repo.run(42L)).thenThrow(new IllegalStateException("database unavailable"));
        ExperimentRunner runner = new ExperimentRunner(repo, mock(ProviderGateway.class), mock(ModelRegistryService.class),
                mock(JsonValidationService.class), mock(UsageService.class), mock(SettingsService.class));

        assertThatCode(() -> runner.execute(42L, 1L)).doesNotThrowAnyException();
        verify(repo).markFailedIfUnfinished(eq(42L), eq("INTERNAL_ERROR"), anyString());
    }
}
