package com.promptlab.providers;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates cooperative cancellation between an SSE request and any in-flight provider HTTP streams/futures.
 * Closing a hook registered after cancellation closes it immediately.
 */
public final class StreamCancellation implements ModelAdapter.CancellationHandle {
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final List<AutoCloseable> hooks = new CopyOnWriteArrayList<>();

    @Override
    public void register(AutoCloseable cancelHook) {
        if (cancelHook == null) return;
        hooks.add(cancelHook);
        if (cancelled.get()) {
            closeQuietly(cancelHook);
        }
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get() || Thread.currentThread().isInterrupted();
    }

    public void cancel() {
        if (cancelled.compareAndSet(false, true)) {
            for (AutoCloseable h : hooks) {
                closeQuietly(h);
            }
        }
    }

    private static void closeQuietly(AutoCloseable c) {
        try {
            c.close();
        } catch (Exception ignored) {
        }
    }
}
