package com.quantpf.web.controller;

import com.quantpf.research.seminar.SeminarDifyGateway;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Dedicated Dify Workflow app, not the legacy research or chat app. No redirects or automatic business retries. */
@Component
@ConditionalOnProperty(prefix = "quantpf.research.seminar.gateway", name = "enabled", havingValue = "true")
class DifySeminarWorkflowTransport implements SeminarDifyGateway {
    private static final int MAX_REPLY_BYTES = 64 * 1024;
    private final URI workflowRun;
    private final String accessToken;
    private final Target target;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    DifySeminarWorkflowTransport(@Value("${quantpf.research.seminar.gateway.base-url:}") String baseUrl,
                                 @Value("${quantpf.research.seminar.gateway.api-key:}") String accessToken,
                                 @Value("${quantpf.research.seminar.gateway.environment:}") String environment,
                                 @Value("${quantpf.research.seminar.gateway.principal:}") String principal,
                                 @Value("${quantpf.research.seminar.gateway.workflow-version:}") String workflowVersion,
                                 @Value("${quantpf.research.seminar.gateway.prompt-version:}") String promptVersion) {
        this.workflowRun = workflowUri(baseUrl);
        if (accessToken.isBlank() || accessToken.codePoints().anyMatch(Character::isISOControl)) throw new IllegalStateException("Seminar Workflow API key required");
        this.accessToken = accessToken;
        this.target = new Target(environment, "dify", principal, workflowVersion, promptVersion);
    }

    @Override public Target target() { return target; }

    @Override
    public Acknowledgement submit(String idempotencyKey, Map<String, Object> request) {
        var envelope = Map.of("inputs", Map.of("request_json", json.writeValueAsString(request)), "response_mode", "blocking",
            "user", idempotencyKey);
        var call = HttpRequest.newBuilder(workflowRun).timeout(Duration.ofSeconds(25)).header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + accessToken).header("Idempotency-Key", idempotencyKey)
            .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(envelope))).build();
        try (var executor = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            // BodyHandlers.ofInputStream returns at headers. Bound the remaining read as well.
            var response = http.send(call, HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                if (response.statusCode() != 200) throw unknown();
                var read = executor.submit(() -> body.readNBytes(MAX_REPLY_BYTES + 1));
                try {
                    byte[] bytes = read.get(10, TimeUnit.SECONDS);
                    if (bytes.length > MAX_REPLY_BYTES) throw unknown();
                    return acknowledgement(json.readTree(bytes), idempotencyKey);
                } catch (TimeoutException | java.util.concurrent.ExecutionException e) {
                    read.cancel(true);
                    throw unknown();
                }
            }
        } catch (IOException ex) {
            throw unknown();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw unknown();
        }
    }

    static Acknowledgement acknowledgement(JsonNode response, String expectedKey) {
        var data = response.path("data");
        var ack = data.path("outputs");
        String run = response.path("workflow_run_id").asText();
        String agentRun = ack.path("agent_run_id").asText();
        if (!"succeeded".equals(data.path("status").asText()) || !ack.path("accepted").isBoolean() || !ack.path("accepted").asBoolean()
            || !expectedKey.equals(ack.path("idempotency_key").asText()) || run.isBlank() || agentRun.isBlank()) throw unknown();
        try { return new Acknowledgement(run, agentRun, Instant.parse(ack.path("accepted_at").asText())); }
        catch (java.time.format.DateTimeParseException ex) { throw unknown(); }
    }

    static URI workflowUri(String baseUrl) {
        try {
            var base = URI.create(baseUrl);
            boolean loopback = "127.0.0.1".equals(base.getHost()) || "localhost".equals(base.getHost());
            if (base.getHost() == null || base.getRawUserInfo() != null || base.getRawQuery() != null || base.getRawFragment() != null
                || !("https".equals(base.getScheme()) || loopback && "http".equals(base.getScheme()))
                || !base.getPath().matches("/v1/?")) throw new IllegalArgumentException();
            return base.resolve("/v1/workflows/run");
        } catch (IllegalArgumentException ex) { throw new IllegalStateException("A dedicated Dify HTTPS /v1 base URL is required"); }
    }

    private static ServiceException unknown() { return new ServiceException("Dify 受理未确认；不得直接重发", 503); }
}
