package com.promptlab.providers;

import com.promptlab.config.AppProperties;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProviderRetryTest {

    private static AppProperties props(String openaiBase, String anthropicBase) {
        return new AppProperties("LIVE", "sk-test", "ant-test", openaiBase, anthropicBase, null, null, false, false, "pw", "*");
    }

    private static ProviderRequest req(String provider, String model) {
        return new ProviderRequest(provider, model, null, List.of(ChatMessage.user("hi")), "TEXT", null, 64, false, false, 1, null);
    }

    @Test
    void retryAfterHeaderParsesSecondsDatesAndCapsCorrectly() {
        Clock fixed = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC);
        assertThat(ProviderRetries.parseRetryAfterMillis("2", 10_000, fixed)).contains(2_000L);
        assertThat(ProviderRetries.parseRetryAfterMillis("60", 10_000, fixed)).contains(10_000L);
        assertThat(ProviderRetries.parseRetryAfterMillis("Mon, 07 Dec 2026 12:00:03 GMT", 10_000, fixed)).contains(3_000L);
        assertThat(ProviderRetries.parseRetryAfterMillis("-1", 10_000, fixed)).isEmpty();
        assertThat(ProviderRetries.parseRetryAfterMillis("garbage", 10_000, fixed)).isEmpty();
        assertThat(ProviderRetries.delayMillis(0, null, 100, 10_000, fixed)).isBetween(100L, 150L);
        assertThat(ProviderRetries.delayMillis(1, null, 100, 10_000, fixed)).isBetween(200L, 300L);
    }

    @Test
    void openAiRetries429WithRetryAfterAnd503ThenSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                ex.getResponseHeaders().add("Retry-After", "2");
                respond(ex, 429, "{\"error\":{\"message\":\"rate limited\"}}");
            } else if (n == 2) {
                respond(ex, 503, "{\"error\":{\"message\":\"unavailable\"}}");
            } else {
                respond(ex, 200, "{\"id\":\"c1\",\"model\":\"gpt-6-luna\",\"choices\":[{\"message\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":2}}");
            }
        });
        server.start();
        try {
            List<Long> sleeps = new ArrayList<>();
            OpenAiAdapter adapter = new OpenAiAdapter(props("http://127.0.0.1:" + server.getAddress().getPort(), null),
                    2, 100, 10_000, sleeps::add);
            ProviderResult out = adapter.execute(req("openai", "gpt-6-luna"));
            assertThat(out.text()).isEqualTo("ok");
            assertThat(calls.get()).isEqualTo(3);
            assertThat(sleeps).hasSize(2);
            assertThat(sleeps.get(0)).isEqualTo(2_000L);
            assertThat(sleeps.get(1)).isBetween(200L, 300L);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void openAiStopsAfterMaxRetriesAndDoesNotRetry400() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/chat/completions", ex -> {
            int n = calls.incrementAndGet();
            if (n <= 3) {
                respond(ex, 502, "{\"error\":{\"message\":\"bad gateway\"}}");
            } else {
                respond(ex, 400, "{\"error\":{\"message\":\"bad request\"}}");
            }
        });
        server.start();
        try {
            List<Long> sleeps = new ArrayList<>();
            OpenAiAdapter adapter = new OpenAiAdapter(props("http://127.0.0.1:" + server.getAddress().getPort(), null),
                    2, 100, 10_000, sleeps::add);
            assertThatThrownBy(() -> adapter.execute(req("openai", "gpt-6-luna")))
                    .isInstanceOf(ProviderException.class)
                    .hasMessageContaining("bad gateway");
            assertThat(calls.get()).isEqualTo(3);
            assertThat(sleeps).hasSize(2);

            calls.set(10);
            sleeps.clear();
            assertThatThrownBy(() -> adapter.execute(req("openai", "gpt-6-luna")))
                    .isInstanceOf(ProviderException.class)
                    .extracting(e -> ((ProviderException) e).type())
                    .isEqualTo(ProviderException.Type.INVALID_REQUEST);
            assertThat(calls.get()).isEqualTo(11);
            assertThat(sleeps).isEmpty();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void anthropicRetries429WithRetryAfterAnd503ThenSucceeds() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", ex -> {
            int n = calls.incrementAndGet();
            if (n == 1) {
                ex.getResponseHeaders().add("Retry-After", "1");
                respond(ex, 429, "{\"type\":\"error\",\"error\":{\"type\":\"rate_limit_error\",\"message\":\"slow down\"}}");
            } else if (n == 2) {
                respond(ex, 503, "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"temporarily unavailable\"}}");
            } else {
                respond(ex, 200, """
                        {"id":"msg_1","type":"message","role":"assistant","model":"claude-haiku-5-5",
                         "content":[{"type":"text","text":"hello back"}],"stop_reason":"end_turn",
                         "usage":{"input_tokens":5,"output_tokens":3}}""");
            }
        });
        server.start();
        try {
            List<Long> sleeps = new ArrayList<>();
            AnthropicAdapter adapter = new AnthropicAdapter(props(null, "http://127.0.0.1:" + server.getAddress().getPort()),
                    2, 100, 10_000, sleeps::add);
            ProviderResult out = adapter.execute(req("anthropic", "claude-haiku-5-5"));
            assertThat(out.text()).isEqualTo("hello back");
            assertThat(calls.get()).isEqualTo(3);
            assertThat(sleeps).hasSize(2);
            assertThat(sleeps.get(0)).isEqualTo(1_000L);
            assertThat(sleeps.get(1)).isBetween(200L, 300L);
        } finally {
            server.stop(0);
        }
    }

    private static void respond(com.sun.net.httpserver.HttpExchange ex, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }
}
