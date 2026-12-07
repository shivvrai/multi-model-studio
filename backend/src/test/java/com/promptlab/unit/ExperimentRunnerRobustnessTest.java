package com.promptlab.unit;

import com.promptlab.admin.SettingsService;
import com.promptlab.experiments.ExperimentRepository;
import com.promptlab.experiments.ExperimentRunner;
import com.promptlab.json.JsonValidationService;
import com.promptlab.models.ModelRegistryService;
import com.promptlab.providers.ProviderGateway;
import com.promptlab.usage.UsageService;
import com.promptlab.models.ModelInfo;
import com.promptlab.providers.ProviderResult;
import com.promptlab.providers.TokenUsage;
import com.promptlab.providers.UsageSource;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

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

    @Test
    void aFailedUsageRowDoesNotThrowAwayTheProvidersAnswer() {
        ExperimentRepository repo = mock(ExperimentRepository.class);
        ModelRegistryService models = mock(ModelRegistryService.class);
        ProviderGateway gateway = mock(ProviderGateway.class);
        UsageService usage = mock(UsageService.class);
        SettingsService settings = mock(SettingsService.class);
        when(settings.getInt(anyLong(), anyString(), anyInt())).thenAnswer(i -> i.getArgument(2));
        when(repo.run(7L)).thenReturn(Optional.of(new ExperimentRepository.RunRow(7L, 3L, 1L, "openai", "m", "M", 1, null, false,
                "PENDING", true, null, null, null, null, null, null, null, false, null, null, null, null, null, null)));
        when(repo.find(3L)).thenReturn(Optional.of(new ExperimentRepository.ExperimentRow(3L, 9L, "u", null, null, null, null, "t",
                "", "hi", "hi", null, "TEXT", null, "DEMO", null)));
        when(models.requireUsable(1L)).thenReturn(new ModelInfo(1L, "openai", "m", "M", false, false, false, 8192, 1000, true, true,
                "MANUAL", null, null, null));
        when(gateway.call(any(), anyBoolean(), any())).thenReturn(
                new ProviderResult("answer", new TokenUsage(1, 1, 0, 0, UsageSource.DEMO), "TEXT", Map.of(), true));
        when(usage.record(anyLong(), anyLong(), any(), any(), any(), any())).thenThrow(new IllegalStateException("db"));

        new ExperimentRunner(repo, gateway, models, mock(JsonValidationService.class), usage, settings).execute(7L, 1L);

        verify(repo).markSucceeded(eq(7L), eq("answer"), anyInt(), any(), any(), any(), anyBoolean(), any(), any(), any());
        verify(repo, never()).markFailedIfUnfinished(anyLong(), anyString(), anyString());
    }

    @Test
    void oversizedPromptFailsPreFlightWithoutCallingProvider() {
        ExperimentRepository repo = mock(ExperimentRepository.class);
        ModelRegistryService models = mock(ModelRegistryService.class);
        ProviderGateway gateway = mock(ProviderGateway.class);
        SettingsService settings = mock(SettingsService.class);
        when(settings.getInt(anyLong(), anyString(), anyInt())).thenAnswer(i -> i.getArgument(2));
        when(repo.run(8L)).thenReturn(Optional.of(new ExperimentRepository.RunRow(8L, 4L, 1L, "openai", "m", "M", 1, null, false,
                "PENDING", false, null, null, null, null, null, null, null, false, null, null, null, null, null, null)));
        when(repo.find(4L)).thenReturn(Optional.of(new ExperimentRepository.ExperimentRow(4L, 9L, "u", null, null, null, null, "t",
                "", "x", "x".repeat(4_000), null, "TEXT", null, "LIVE", null)));
        when(models.requireUsable(1L)).thenReturn(new ModelInfo(1L, "openai", "m", "M", false, false, false, 2000, 1500, true, true,
                "MANUAL", null, null, null));

        new ExperimentRunner(repo, gateway, models, mock(JsonValidationService.class), mock(UsageService.class), settings).execute(8L, 1L);

        verify(gateway, never()).call(any(), anyBoolean(), any());
        verify(repo).markFailed(eq(8L), eq("FAILED"), eq("CONTEXT_WINDOW_EXCEEDED"), contains("context window"), eq(0), eq(Map.of()));
    }
}
