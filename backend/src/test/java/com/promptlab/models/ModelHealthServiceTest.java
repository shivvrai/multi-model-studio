package com.promptlab.models;

import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.auth.Role;
import com.promptlab.providers.*;
import com.promptlab.usage.UsageService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Unit test for {@link ModelHealthService}: probes enabled models and optionally disables failing ones. */
class ModelHealthServiceTest {

    @Test
    void checkIdentifiesFailingModelsAndDisablesOnlyWhenRequested() {
        ModelRegistryService registry = mock(ModelRegistryService.class);
        ProviderGateway gateway = mock(ProviderGateway.class);
        SettingsService settings = mock(SettingsService.class);
        JdbcClient jdbc = mock(JdbcClient.class);
        JdbcClient.StatementSpec stmt = mock(JdbcClient.StatementSpec.class);

        ModelInfo good = new ModelInfo(1L, "openai", "gpt-5-nano", "GPT-5 nano", true, true, false,
                272000, 16384, true, true, "CONFIGURED", null, null, null);
        ModelInfo bad = new ModelInfo(2L, "openai", "broken-model", "Broken Model", false, false, false,
                128000, 8192, true, true, "CONFIGURED", null, null, null);
        ModelInfo busy = new ModelInfo(3L, "openai", "busy-model", "Busy Model", false, false, false,
                128000, 8192, true, true, "CONFIGURED", null, null, null);

        when(registry.list(false)).thenReturn(List.of(good, bad, busy));
        when(settings.executionMode(1L)).thenReturn("LIVE");
        when(gateway.call(argThat(r -> r != null && "gpt-5-nano".equals(r.modelIdentifier())), eq(false), any(Duration.class)))
                .thenReturn(new ProviderResult("OK", new TokenUsage(4, 1, 0, 0, UsageSource.PROVIDER), "NONE", Map.of(), false));
        when(gateway.call(argThat(r -> r != null && "broken-model".equals(r.modelIdentifier())), eq(false), any(Duration.class)))
                .thenThrow(new ProviderException(ProviderException.Type.INVALID_REQUEST, "OpenAI: model does not exist", 404, null));
        // a temporary outage must never switch a model off
        when(gateway.call(argThat(r -> r != null && "busy-model".equals(r.modelIdentifier())), eq(false), any(Duration.class)))
                .thenThrow(new ProviderException(ProviderException.Type.PROVIDER_ERROR, "OpenAI: Model overloaded", 503, null));
        when(jdbc.sql(anyString())).thenReturn(stmt);
        when(stmt.param(2L)).thenReturn(stmt);
        when(stmt.update()).thenReturn(1);

        UsageService usage = mock(UsageService.class);
        ModelHealthService svc = new ModelHealthService(registry, gateway, settings, jdbc, Executors.newVirtualThreadPerTaskExecutor(), usage);
        AuthUser admin = new AuthUser(1L, 1L, "admin", "Admin", "hash", true, Set.of(Role.ADMIN));

        // Check only: does not disable
        ModelHealthService.HealthCheckReport checkOnly = svc.check(admin, new ModelHealthService.HealthCheckRequest(false, null));
        assertThat(checkOnly.totalChecked()).isEqualTo(3);
        assertThat(checkOnly.healthyCount()).isEqualTo(1);
        assertThat(checkOnly.failingCount()).isEqualTo(2);
        // the successful probe is a billed call and is recorded as usage
        verify(usage).recordOther(eq(1L), eq(1L), eq("HEALTH_CHECK"), any());
        assertThat(checkOnly.disabledCount()).isZero();
        verify(stmt, never()).update();

        // Check + disableFailing=true: disables failing model
        ModelHealthService.HealthCheckReport pruned = svc.check(admin, new ModelHealthService.HealthCheckRequest(true, null));
        assertThat(pruned.failingCount()).isEqualTo(2);
        assertThat(pruned.disabledCount()).isEqualTo(1);
        assertThat(pruned.results().stream().filter(r -> r.modelId() == 2L).findFirst().orElseThrow().disabled()).isTrue();
        assertThat(pruned.results().stream().filter(r -> r.modelId() == 3L).findFirst().orElseThrow().disabled()).isFalse();
        verify(stmt).param(2L);
        verify(stmt).update();
    }
}
