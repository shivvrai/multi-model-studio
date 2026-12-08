package com.promptlab.models;

import com.promptlab.providers.ProviderResult;
import com.promptlab.usage.UsageService;
import com.promptlab.admin.SettingsService;
import com.promptlab.auth.AuthUser;
import com.promptlab.providers.ChatMessage;
import com.promptlab.providers.ProviderException;
import com.promptlab.providers.ProviderGateway;
import com.promptlab.providers.ProviderRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * Probes registered models with a minimal prompt to verify they actually respond, and optionally
 * disables failing models so broken entries stop appearing in Playground and Compare Chat pickers.
 */
@Service
public class ModelHealthService {
    private static final Logger log = LoggerFactory.getLogger(ModelHealthService.class);
    private static final int PROBE_TIMEOUT_SECONDS = 20;

    public record HealthCheckRequest(Boolean disableFailing, List<Long> modelIds) {}

    public record ModelHealth(
            long modelId,
            String providerCode,
            String modelIdentifier,
            String displayName,
            boolean ok,
            Integer latencyMs,
            String errorType,
            String errorMessage,
            boolean disabled) {}

    public record HealthCheckReport(
            String executionMode,
            int totalChecked,
            int healthyCount,
            int failingCount,
            int disabledCount,
            List<ModelHealth> results) {}

    private final ModelRegistryService registry;
    private final ProviderGateway gateway;
    private final SettingsService settings;
    private final JdbcClient jdbc;
    private final ExecutorService executor;
    private final UsageService usage;

    /** Errors that mean the model itself is unusable. Rate limits, timeouts and outages are temporary: never disable on those. */
    static final Set<ProviderException.Type> PERMANENT_FAILURES = EnumSet.of(ProviderException.Type.MISSING_CREDENTIALS,
            ProviderException.Type.AUTHENTICATION, ProviderException.Type.INVALID_REQUEST,
            ProviderException.Type.PROVIDER_DISABLED, ProviderException.Type.UNSUPPORTED);

    public ModelHealthService(ModelRegistryService registry, ProviderGateway gateway, SettingsService settings,
                              JdbcClient jdbc, ExecutorService modelCallExecutor, UsageService usage) {
        this.usage = usage;
        this.registry = registry;
        this.gateway = gateway;
        this.settings = settings;
        this.jdbc = jdbc;
        this.executor = modelCallExecutor;
    }

    public HealthCheckReport check(AuthUser u, HealthCheckRequest req) {
        boolean disableFailing = req != null && Boolean.TRUE.equals(req.disableFailing());
        Set<Long> targetIds = req != null && req.modelIds() != null && !req.modelIds().isEmpty()
                ? new HashSet<>(req.modelIds())
                : null;
        String mode = settings.executionMode(u.workspaceId());
        boolean demo = "DEMO".equals(mode);

        List<ModelInfo> candidates = registry.list(false).stream()
                .filter(ModelInfo::available)
                .filter(m -> targetIds == null ? m.enabled() : targetIds.contains(m.id()))
                .toList();

        List<CompletableFuture<ModelHealth>> futures = candidates.stream()
                .map(m -> CompletableFuture.supplyAsync(() -> probeOne(m, demo, disableFailing, u.id()), executor))
                .toList();

        List<ModelHealth> results = futures.stream().map(CompletableFuture::join).toList();
        int healthy = (int) results.stream().filter(ModelHealth::ok).count();
        int failing = results.size() - healthy;
        int disabled = (int) results.stream().filter(ModelHealth::disabled).count();
        return new HealthCheckReport(mode, results.size(), healthy, failing, disabled, results);
    }

    private ModelHealth probeOne(ModelInfo m, boolean demo, boolean disableFailing, long userId) {
        int maxOut = Math.max(1, Math.min(16, m.maxOutputTokens()));
        ProviderRequest probe = new ProviderRequest(
                m.providerCode(),
                m.modelIdentifier(),
                null,
                List.of(ChatMessage.user("Reply with OK")),
                "TEXT",
                null,
                maxOut,
                false,
                false,
                1,
                null
        );
        long start = System.nanoTime();
        try {
            ProviderResult res = gateway.call(probe, demo, Duration.ofSeconds(PROBE_TIMEOUT_SECONDS));
            try {
                usage.recordOther(userId, m.id(), "HEALTH_CHECK", res.usage()); // probes are billed calls too
            } catch (RuntimeException e) {
                log.warn("Health check usage for {} could not be recorded: {}", m.modelIdentifier(), e.toString());
            }
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            return new ModelHealth(m.id(), m.providerCode(), m.modelIdentifier(), m.displayName(),
                    true, latency, null, null, false);
        } catch (ProviderException e) {
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            boolean disabled = false;
            if (disableFailing && PERMANENT_FAILURES.contains(e.type())) {
                disabled = jdbc.sql("UPDATE models SET enabled = FALSE WHERE id = ? AND enabled")
                        .param(m.id()).update() > 0;
            }
            log.info("Health check failed for {} ({}): {} - {}", m.modelIdentifier(), m.providerCode(), e.type(), e.getMessage());
            return new ModelHealth(m.id(), m.providerCode(), m.modelIdentifier(), m.displayName(),
                    false, latency, e.type().name(), e.getMessage(), disabled);
        } catch (RuntimeException e) {
            int latency = (int) ((System.nanoTime() - start) / 1_000_000);
            boolean disabled = false;
            log.warn("Health check unexpected error for {} ({}): {}", m.modelIdentifier(), m.providerCode(), e.toString());
            return new ModelHealth(m.id(), m.providerCode(), m.modelIdentifier(), m.displayName(),
                    false, latency, "INTERNAL_ERROR", e.getMessage(), disabled);
        }
    }
}
