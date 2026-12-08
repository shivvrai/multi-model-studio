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
        ModelAdapter adapter = resolveAdapter(r, demoMode);
        Future<ProviderResult> f = executor.submit(() -> adapter.execute(r));
        return awaitFuture(f, r, timeout, null);
    }

    public ProviderResult callStreaming(ProviderRequest r, boolean demoMode, Duration timeout,
                                        ModelAdapter.StreamListener listener, StreamCancellation cancel) {
        if (cancel != null && cancel.isCancelled()) {
            throw new ProviderException(ProviderException.Type.TIMEOUT, "Call was cancelled");
        }
        ModelAdapter adapter = resolveAdapter(r, demoMode);
        Future<ProviderResult> f = executor.submit(() -> adapter.stream(r, listener, cancel));
        if (cancel != null) {
            cancel.register(() -> f.cancel(true));
        }
        return awaitFuture(f, r, timeout, cancel);
    }

    private ModelAdapter resolveAdapter(ProviderRequest r, boolean demoMode) {
        if (demoMode) return demo;
        if (!models.providerEnabled(r.providerCode())) {
            throw new ProviderException(ProviderException.Type.PROVIDER_DISABLED,
                    "Provider '" + r.providerCode() + "' is disabled by an admin");
        }
        ModelAdapter adapter = adapters.stream()
                .filter(a -> a != demo && r.providerCode().equals(a.providerCode()))
                .findFirst().orElse(null);
        if (adapter == null) {
            throw new ProviderException(ProviderException.Type.UNSUPPORTED,
                    "No adapter for provider '" + r.providerCode() + "'");
        }
        return adapter;
    }

    private ProviderResult awaitFuture(Future<ProviderResult> f, ProviderRequest r, Duration timeout, StreamCancellation cancel) {
        try {
            return f.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            if (cancel != null) cancel.cancel();
            f.cancel(true);
            throw new ProviderException(ProviderException.Type.TIMEOUT,
                    "No response from " + r.modelIdentifier() + " within " + timeout.toSeconds() + "s", null, e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof ProviderException pe) throw pe;
            throw new ProviderException(ProviderException.Type.PROVIDER_ERROR, "Unexpected adapter error: " + e.getCause(), null, e.getCause());
        } catch (InterruptedException e) {
            if (cancel != null) cancel.cancel();
            f.cancel(true);
            Thread.currentThread().interrupt();
            throw new ProviderException(ProviderException.Type.TIMEOUT, "Call interrupted", null, e);
        } catch (CancellationException e) {
            throw new ProviderException(ProviderException.Type.TIMEOUT, "Call was cancelled", null, e);
        }
    }
}
