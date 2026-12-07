package com.promptlab.common;

import com.promptlab.providers.StreamCancellation;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.Map;

/** Thread-safe helper wrapping Spring's {@link SseEmitter} and cooperative {@link StreamCancellation}. */
public final class SseStreams {
    private SseStreams() {}

    public static final class Session {
        private final SseEmitter emitter;
        private final StreamCancellation cancel = new StreamCancellation();
        private final Object sendLock = new Object();
        private volatile boolean closed = false;

        public Session(long timeoutMs) {
            this.emitter = new SseEmitter(timeoutMs);
            this.emitter.onCompletion(() -> {
                closed = true;
                cancel.cancel();
            });
            this.emitter.onTimeout(() -> {
                closed = true;
                cancel.cancel();
                safeComplete();
            });
            this.emitter.onError(ex -> {
                closed = true;
                cancel.cancel();
            });
        }

        public SseEmitter emitter() { return emitter; }

        public StreamCancellation cancellation() { return cancel; }

        public boolean isClosed() { return closed || cancel.isCancelled(); }

        public void send(Map<String, Object> payload) {
            synchronized (sendLock) {
                if (closed) return;
                try {
                    emitter.send(SseEmitter.event().data(payload, MediaType.APPLICATION_JSON));
                } catch (IOException | IllegalStateException e) {
                    closed = true;
                    cancel.cancel();
                }
            }
        }

        public void complete() {
            synchronized (sendLock) {
                if (closed) return;
                closed = true;
                safeComplete();
            }
        }

        private void safeComplete() {
            try {
                emitter.complete();
            } catch (Exception ignored) {
            }
        }
    }
}
