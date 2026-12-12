package com.santhula.rms.printagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.logging.Logger;

/** A live connection that delivers this terminal's print jobs. */
public interface JobStream {

    /**
     * Connects, calls {@code onConnected} once the subscription is in place, hands every PRINT_JOB's job to {@code onJob},
     * and returns (or throws) when the connection ends.
     */
    void run(Consumer<JsonNode> onJob, Runnable onConnected) throws Exception;

    /** STOMP over WebSocket to {serverUrl}/ws (ADR-009: CONNECT with X-Terminal-Id + X-Device-Token, subscribe /topic/print.{id}). */
    final class Stomp implements JobStream {
        private static final Logger log = Logger.getLogger(Stomp.class.getName());
        private static final ObjectMapper JSON = new ObjectMapper();
        private final AgentConfig config;

        public Stomp(AgentConfig config) {
            this.config = config;
        }

        @Override
        public void run(Consumer<JsonNode> onJob, Runnable onConnected) throws Exception {
            CompletableFuture<Void> closed = new CompletableFuture<>();
            WebSocket ws = HttpClient.newHttpClient().newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                    .buildAsync(config.webSocketUrl(), new Listener(onJob, onConnected, closed)).get();
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("accept-version", "1.2");
            headers.put("host", config.serverUrl().getHost());
            headers.put("heart-beat", "0,0");
            headers.put("X-Terminal-Id", config.terminalId().toString());
            headers.put("X-Device-Token", config.deviceToken());
            ws.sendText(new StompFrame("CONNECT", headers, "").serialize(), true).get();
            try {
                closed.get();
            } finally {
                ws.abort();
            }
        }

        private final class Listener implements WebSocket.Listener {
            private final Consumer<JsonNode> onJob;
            private final Runnable onConnected;
            private final CompletableFuture<Void> closed;
            private final StringBuilder buffer = new StringBuilder();

            Listener(Consumer<JsonNode> onJob, Runnable onConnected, CompletableFuture<Void> closed) {
                this.onJob = onJob;
                this.onConnected = onConnected;
                this.closed = closed;
            }

            @Override
            public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
                buffer.append(data);
                int end;
                while ((end = buffer.indexOf(String.valueOf(StompFrame.NUL))) >= 0) {
                    String raw = buffer.substring(0, end);
                    buffer.delete(0, end + 1);
                    handle(ws, StompFrame.parse(raw));
                }
                ws.request(1);
                return null;
            }

            private void handle(WebSocket ws, StompFrame frame) {
                if (frame == null) {
                    return;
                }
                switch (frame.command()) {
                    case "CONNECTED" -> {
                        ws.sendText(new StompFrame("SUBSCRIBE", Map.of("id", "print-0", "destination",
                                "/topic/print." + config.terminalId()), "").serialize(), true);
                        log.info("Connected to " + config.webSocketUrl());
                        onConnected.run();
                    }
                    case "MESSAGE" -> {
                        try {
                            JsonNode envelope = JSON.readTree(frame.body());
                            if ("PRINT_JOB".equals(envelope.path("event").asText())) {
                                onJob.accept(envelope.path("data"));
                            }
                        } catch (Exception e) {
                            log.warning("Unreadable message: " + e.getMessage());
                        }
                    }
                    case "ERROR" -> closed.completeExceptionally(new IllegalStateException("Server refused: " + frame.headers().getOrDefault("message", frame.body())));
                    default -> { }
                }
            }

            @Override
            public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
                closed.complete(null);
                return null;
            }

            @Override
            public void onError(WebSocket ws, Throwable error) {
                closed.completeExceptionally(error);
            }
        }
    }
}
