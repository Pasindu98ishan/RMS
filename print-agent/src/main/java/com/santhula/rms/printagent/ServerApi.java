package com.santhula.rms.printagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The agent's two REST calls (ADR-009): its waiting jobs and the ack. Every call carries X-Terminal-Id + X-Device-Token. */
public interface ServerApi {

    List<JsonNode> waitingJobs() throws IOException;

    void ack(String jobId, boolean printed, String error) throws IOException;

    /** The real server over HTTP(S). */
    final class Http implements ServerApi {
        private static final ObjectMapper JSON = new ObjectMapper();
        private final AgentConfig config;
        private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

        public Http(AgentConfig config) {
            this.config = config;
        }

        @Override
        public List<JsonNode> waitingJobs() throws IOException {
            HttpResponse<String> res = send(request("/api/v1/print-agent/jobs").GET().build());
            List<JsonNode> jobs = new ArrayList<>();
            JSON.readTree(res.body()).forEach(jobs::add);
            return jobs;
        }

        @Override
        public void ack(String jobId, boolean printed, String error) throws IOException {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("status", printed ? "PRINTED" : "FAILED");
            if (!printed) {
                body.put("error", error == null || error.isBlank() ? "Print failed" : error.length() > 500 ? error.substring(0, 500) : error);
            }
            send(request("/api/v1/print-jobs/" + jobId + "/ack").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build());
        }

        private HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create(config.serverUrl() + path)).timeout(Duration.ofSeconds(15))
                    .header("X-Terminal-Id", config.terminalId().toString()).header("X-Device-Token", config.deviceToken());
        }

        private HttpResponse<String> send(HttpRequest request) throws IOException {
            try {
                HttpResponse<String> res = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() >= 300) {
                    throw new IOException("Server answered " + res.statusCode() + " to " + request.uri().getPath() + ": " + res.body());
                }
                return res;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted", e);
            }
        }
    }
}
