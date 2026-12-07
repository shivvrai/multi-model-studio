package com.promptlab.providers;

/** Common interface implemented once per provider. Implementations must be thread-safe. */
public interface ModelAdapter {
    String providerCode();

    /** Executes one non-streaming call. Throws {@link ProviderException} for any failure; never fakes success. */
    ProviderResult execute(ProviderRequest request);

    interface StreamListener {
        void onDelta(String text);
        default void onFirstToken(int ttftMs) {}
    }

    interface CancellationHandle {
        void register(AutoCloseable cancelHook);
        boolean isCancelled();
    }

    /**
     * Streams a call, pushing text chunks to {@code listener} and returning the final {@link ProviderResult}
     * (including final usage and {@code ttftMs} in metadata). Implementations retry only before the first token arrives.
     */
    default ProviderResult stream(ProviderRequest request, StreamListener listener, CancellationHandle cancel) {
        long start = System.nanoTime();
        ProviderResult res = execute(request);
        if (cancel != null && cancel.isCancelled()) {
            throw new ProviderException(ProviderException.Type.TIMEOUT, "Call was cancelled");
        }
        int ttft = (int) ((System.nanoTime() - start) / 1_000_000);
        if (res.text() != null && !res.text().isEmpty()) {
            listener.onFirstToken(ttft);
            listener.onDelta(res.text());
        }
        return res;
    }
}
