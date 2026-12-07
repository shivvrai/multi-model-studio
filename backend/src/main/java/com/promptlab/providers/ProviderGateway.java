package com.promptlab.providers;

import com.promptlab.models.ModelRegistryService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;

/**
 * Picks the adapter for a call: DEMO mode always uses {@link DemoAdapter}; LIVE mode uses the real provider adapter
 * and never falls back to simulated output. Enforces the per-call timeout.
 */
@Service
public class ProviderGateway {
    private final List<ModelAdapter> adapters;
    private final DemoAdapter demo;
    private final ModelRegistryService models;
    private final ExecutorService executor;

    public ProviderGateway(List<ModelAdapter> adapters, DemoAdapter demo, ModelRegistryService models, ExecutorService modelCallExecutor) {
        this.adapters = adapters;
        this.demo = demo;
        this.models = models;
        this.executor = modelCallExecutor;
    }

    public ProviderResult call(ProviderRequest r, boolean demoMode, Duration timeout) {
        ModelAdapter adapter;
        if (demoMode) {
            adapter = demo;
        } else {
            if (!models.providerEnabled(r.providerCode()))
                throw new ProviderException(ProviderException.Type.PROVIDER_DISABLED, "Provider '" + r.providerCode() + "' is disabled by an admin");
            adapter = adapters.stream().filter(a -> a != demo && r.providerCode().equals(a.providerCode())).findFirst().orElse(null);
            if (adapter == null)
                throw new ProviderException(ProviderException.Type.UNSUPPORTED, "No adapter for provider '" + r.providerCode() + "'");
        }
        Future<ProviderResult> f = executor.submit(() -> adapter.execute(r));
        try {
            return f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new ProviderException(ProviderException.Type.TIMEOUT,
                    "No response from " + r.modelIdentifier() + " within " + timeout.toSeconds() + "s", null, e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ProviderException pe) throw pe;
            throw new ProviderException(ProviderException.Type.PROVIDER_ERROR, "Unexpected adapter error: " + e.getCause(), null, e.getCause());
        } catch (InterruptedException e) {
            f.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderException(ProviderException.Type.TIMEOUT, "Call interrupted", null, e);
        }
    }
}
