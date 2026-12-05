package com.quantpf.research.ta;

import org.dromara.common.core.exception.ServiceException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Dify Workflow 客户端（详设 §5.1 TA-1a）。
 *
 * <p>只在 {@code quantpf.research.seminar.ta.enabled=true} 时装配；未启用时
 * 本 Bean 不存在，派发链路继续走既有按 subject 分支。</p>
 *
 * <p><b>不重试</b>：本类只发一次并把结果交给调用方分类，重试节奏由
 * {@link SeminarTaOutboxWorker} 按 1/5/15 分钟统一控制，避免两处叠加。</p>
 *
 * <p><b>fail-closed</b>：{@code workflow.url}/{@code apiKey} 为空时构造期打 WARN，
 * 调用一律返回 503 {@code UNAVAILABLE}，不回退 localhost、不跳过校验。</p>
 */
@Component
@ConditionalOnProperty(prefix = "quantpf.research.seminar.ta", name = "enabled", havingValue = "true")
public class DifyTaWorkflowClient implements TaWorkflowGateway {

    private static final Logger LOG = LoggerFactory.getLogger(DifyTaWorkflowClient.class);

    /** 响应体上限：Dify 回执远小于此值，超出按结果未知处理。 */
    private static final int MAX_REPLY_BYTES = 64 * 1024;

    private final URI endpoint;
    private final String accessToken;
    private final Target target;
    private final Duration readTimeout;
    private final HttpClient http;
    private final boolean configured;

    public DifyTaWorkflowClient(TaWorkflowProperties properties) {
        var workflow = properties.getWorkflow();
        var identity = properties.getTarget();
        this.target = new Target(identity.getEnvironment(), identity.getProvider(), identity.getPrincipal());
        this.readTimeout = workflow.getReadTimeout();
        this.accessToken = workflow.getApiKey() == null ? "" : workflow.getApiKey().strip();
        this.http = HttpClient.newBuilder()
            .connectTimeout(workflow.getConnectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
        URI parsed = null;
        boolean ok = false;
        if (workflow.getUrl() != null && !workflow.getUrl().isBlank() && !accessToken.isEmpty()) {
            try {
                parsed = workflowUri(workflow.getUrl());
                ok = true;
            } catch (IllegalArgumentException ex) {
                LOG.warn("TA-1 工作流地址非法，客户端不参与派发：endpoint={}", safe(workflow.getUrl()));
            }
        } else {
            LOG.warn("TA-1 集成配置缺失（DIFY_TA_WORKFLOW_URL / DIFY_TA_WORKFLOW_API_KEY 之一为空），派发将返回 503");
        }
        this.endpoint = parsed;
        this.configured = ok;
    }

    /**
     * 是否具备可发送配置；{@code false} 时调用方应直接拒绝派发。
     *
     * @return 配置齐备且地址合法
     */
    public boolean configured() {
        return configured;
    }

    @Override
    public Target target() {
        return target;
    }

    @Override
    public Result submit(String envelopeJson, String pcode) {
        if (!configured) {
            throw new ServiceException("UNAVAILABLE：TA-1 集成配置缺失（DIFY_TA_WORKFLOW_URL / DIFY_TA_WORKFLOW_API_KEY）", 503);
        }
        var started = System.nanoTime();
        var request = HttpRequest.newBuilder(endpoint)
            .timeout(readTimeout)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("Authorization", "Bearer " + accessToken)
            .header("Idempotency-Key", pcode)
            .POST(HttpRequest.BodyPublishers.ofString(envelopeJson, StandardCharsets.UTF_8))
            .build();
        try {
            var response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            long elapsed = millisSince(started);
            String body = response.body() == null ? "" : response.body();
            if (body.length() > MAX_REPLY_BYTES) {
                return new Result(Outcome.UNKNOWN, response.statusCode(), "", elapsed, "ACCEPTANCE_UNKNOWN");
            }
            var outcome = classify(response.statusCode());
            String errorCode = errorCode(outcome, response.statusCode());
            if (outcome != Outcome.SUCCESS) {
                LOG.warn("TA-1 派发失败：pcode={} httpStatus={} errorCode={} retryable={} durationMs={}",
                    pcode, response.statusCode(), errorCode, outcome != Outcome.NON_RETRYABLE, elapsed);
            }
            return new Result(outcome, response.statusCode(), outcome == Outcome.SUCCESS ? body : "", elapsed, errorCode);
        } catch (HttpTimeoutException ex) {
            long elapsed = millisSince(started);
            LOG.warn("TA-1 派发超时：pcode={} durationMs={} errorCode={}", pcode, elapsed, "ACCEPTANCE_UNKNOWN");
            return new Result(Outcome.UNKNOWN, 0, "", elapsed, "ACCEPTANCE_UNKNOWN");
        } catch (IOException ex) {
            long elapsed = millisSince(started);
            LOG.warn("TA-1 派发连接异常：pcode={} durationMs={} errorCode={}", pcode, elapsed, "ACCEPTANCE_UNKNOWN");
            return new Result(Outcome.UNKNOWN, 0, "", elapsed, "ACCEPTANCE_UNKNOWN");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Result(Outcome.UNKNOWN, 0, "", millisSince(started), "ACCEPTANCE_UNKNOWN");
        }
    }

    /**
     * HTTP 状态 → 可重试性。
     *
     * <p>400/401/403/404/409/413/415/422 明确拒绝；429 与 503 为“明确未受理”的可重试；
     * 500/502/504 与其余 5xx 可能已受理，按结果未知处理。</p>
     *
     * @param status HTTP 状态码
     * @return 分类
     */
    static Outcome classify(int status) {
        if (status >= 200 && status < 300) {
            return Outcome.SUCCESS;
        }
        if (status == 429 || status == 503) {
            return Outcome.RETRYABLE;
        }
        if (status >= 500) {
            return Outcome.UNKNOWN;
        }
        return Outcome.NON_RETRYABLE;
    }

    /**
     * 结果分类 → outbox 稳定错误码。
     *
     * @param outcome    分类
     * @param httpStatus HTTP 状态码
     * @return 错误码；成功时为 {@code null}
     */
    static String errorCode(Outcome outcome, int httpStatus) {
        return switch (outcome) {
            case SUCCESS -> null;
            case NON_RETRYABLE -> "DIFY_REJECTED_" + httpStatus;
            case RETRYABLE -> httpStatus == 429 ? "DIFY_RATE_LIMITED" : "DIFY_UNAVAILABLE";
            case UNKNOWN -> "ACCEPTANCE_UNKNOWN";
        };
    }

    /**
     * 校验并归一化工作流地址：必须是 http(s) 且主机非空；允许给到 {@code /v1} 或完整
     * {@code /v1/workflows/run}，其余一律拒绝，防止误配到聊天或 SSE 端点。
     *
     * @param baseUrl 配置值
     * @return 归一化后的运行端点
     * @throws IllegalArgumentException 地址非法
     */
    static URI workflowUri(String baseUrl) {
        URI uri;
        try {
            uri = URI.create(baseUrl.strip());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("工作流地址非法");
        }
        String scheme = uri.getScheme();
        String path = uri.getPath() == null ? "" : uri.getPath();
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
            || uri.getRawFragment() != null || !("https".equals(scheme) || "http".equals(scheme))) {
            throw new IllegalArgumentException("工作流地址必须是 http(s) 且不含用户信息/查询串");
        }
        if (path.endsWith("/v1/workflows/run")) {
            return uri;
        }
        if (path.endsWith("/v1") || path.endsWith("/v1/")) {
            return URI.create(uri.getScheme() + "://" + uri.getAuthority() + path.replaceAll("/+$", "") + "/workflows/run");
        }
        throw new IllegalArgumentException("工作流地址必须指向 /v1 或 /v1/workflows/run");
    }

    private static long millisSince(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }

    private static String safe(String value) {
        return value == null ? "" : value.replaceAll("[^A-Za-z0-9:/._-]", "");
    }
}