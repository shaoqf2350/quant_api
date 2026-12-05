package com.quantpf.web.controller;

import com.quantpf.research.integration.security.IntegrationAuthException;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.seminar.TaSeminarEvent;
import com.quantpf.research.seminar.TaSeminarEventInbox;
import com.quantpf.web.integration.IntegrationErrorWriter;
import com.quantpf.web.integration.IntegrationInboundVerifier;
import jakarta.servlet.http.HttpServletRequest;
import org.dromara.common.web.interceptor.SuppressRequestParameterLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * PS-2 结果回调入口（详设 §5.9；本段只做入口，不推进业务）。
 *
 * <p>顺序固定：取报文（503）→ TA_PS 验签（401）→ 请求 ID → 解析与字段校验（400）→
 * 入站回执（202 / 409）。全链路 {@code cache-control: no-store}。</p>
 *
 * <p>验签失败一律对外 {@code UNAUTHORIZED}：{@code AUTH_*} 内部码只进日志，不透给 TA。</p>
 */
@RestController
@SuppressRequestParameterLog
@ConditionalOnProperty(prefix = "quantpf.research.seminar.ta.callback", name = "enabled", havingValue = "true")
public class TaSeminarEventController {

    private static final Logger LOG = LoggerFactory.getLogger(TaSeminarEventController.class);

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    private final IntegrationInboundVerifier verifier;
    private final IntegrationErrorWriter errors;
    private final TaSeminarEventInbox inbox;

    public TaSeminarEventController(IntegrationInboundVerifier verifier, IntegrationErrorWriter errors,
                                    TaSeminarEventInbox inbox) {
        this.verifier = verifier;
        this.errors = errors;
        this.inbox = inbox;
    }

    /**
     * 接收 TA 结果回调。
     *
     * @param request HTTP 请求（报文由过滤器缓存）
     * @return 202 回执或契约 envelope
     */
    @PostMapping(SeminarCallbackSignature.PATH)
    public ResponseEntity<?> receive(HttpServletRequest request) {
        long start = System.nanoTime();
        String headerRequestId = request.getHeader("X-Request-Id");
        if (!(request.getAttribute(TaSeminarEventFilterConfig.RAW_BYTES) instanceof byte[] raw)) {
            LOG.warn("PS-2 入口缺少报文缓存：requestId={}", headerRequestId);
            return errors.write(503, "UNAVAILABLE", "服务暂不可用", true, headerRequestId);
        }
        IntegrationHmacService.Verified verified;
        try {
            verified = verifier.verifyJson(request, raw);
        } catch (IntegrationAuthException ex) {
            LOG.warn("PS-2 验签失败：internalCode={}，requestId={}，path={}，bytes={}", ex.code(), headerRequestId,
                request.getRequestURI(), raw.length);
            return errors.write(401, "UNAUTHORIZED", "未授权", false, headerRequestId);
        }
        String requestId = headerRequestId == null || headerRequestId.isBlank()
            ? "evt-" + String.format("%016x", ThreadLocalRandom.current().nextLong())
            : headerRequestId;
        String keyId = verified.key().keyId();
        LOG.info("PS-2 入口：requestId={}，keyId={}，remoteAddr={}，bytes={}，path={}", requestId, keyId,
            request.getRemoteAddr(), raw.length, request.getRequestURI());
        TaSeminarEvent event;
        try {
            event = TaSeminarEvent.parse(raw, JSON);
        } catch (TaSeminarEvent.Invalid ex) {
            LOG.warn("PS-2 报文校验失败：code={}，field={}，requestId={}，rawBodySha256={}", ex.code(), ex.field(),
                requestId, com.quantpf.research.integration.security.HmacCanonical.sha256Hex(raw));
            return errors.write(400, ex.code(), "报文不符合契约（字段 " + ex.field() + "）", false, requestId);
        }
        LOG.info("PS-2 报文：requestId={}，eventId={}，eventSequence={}，pcode={}，tasCode={}，status={}，attempt={}",
            requestId, event.eventId(), event.eventSequence(), event.pcode(), event.tasCode(), event.status(),
            event.attempt());
        var caller = new TaSeminarEventInbox.Caller(verified.key().environment(), verified.key().provider(),
            verified.key().principal(), keyId, verified.signedAt(), verified.nonce(), requestId,
            com.quantpf.research.integration.security.HmacCanonical.sha256Hex(raw), signatureHash(request),
            headersHash(request));
        Map<String, String> receipt;
        try {
            receipt = inbox.receive(caller, event);
        } catch (org.dromara.common.core.exception.ServiceException ex) {
            if (Integer.valueOf(409).equals(ex.getCode())) {
                LOG.warn("PS-2 内容冲突：eventId={}，requestId={}", event.eventId(), requestId);
                return errors.write(409, "EVENT_CONTENT_CONFLICT", "同一 eventId 的内容与首次不一致", false,
                    requestId);
            }
            LOG.warn("PS-2 入站回执失败：eventId={}，code={}，requestId={}", event.eventId(), ex.getCode(), requestId);
            return errors.write(503, "UNAVAILABLE", "服务暂不可用", true, requestId);
        } catch (org.springframework.dao.DataAccessException ex) {
            LOG.warn("PS-2 入站回执存储不可用：{}，eventId={}，requestId={}", ex.getClass().getSimpleName(),
                event.eventId(), requestId);
            return errors.write(503, "UNAVAILABLE", "服务暂不可用", true, requestId);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("receiptId", receipt.get("receiptId"));
        body.put("status", receipt.get("status"));
        LOG.info("PS-2 出口：status={}，receiptId={}，eventId={}，requestId={}，durationMs={}", receipt.get("status"),
            receipt.get("receiptId"), event.eventId(), requestId, (System.nanoTime() - start) / 1_000_000);
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(body);
    }

    /** 签名头摘要（不存原始签名）。 */
    private static String signatureHash(HttpServletRequest request) {
        String signature = request.getHeader("X-Signature");
        return com.quantpf.research.integration.security.HmacCanonical.sha256Hex(
            (signature == null ? "" : signature).getBytes(StandardCharsets.US_ASCII));
    }

    /** 参与签名的头摘要（固定顺序，不含 Authorization）。 */
    private static String headersHash(HttpServletRequest request) {
        String canonical = "X-Key-Id=" + header(request, "X-Key-Id") + "\nX-Timestamp="
            + header(request, "X-Timestamp") + "\nX-Nonce=" + header(request, "X-Nonce") + "\nX-Request-Id="
            + header(request, "X-Request-Id");
        return com.quantpf.research.integration.security.HmacCanonical.sha256Hex(
            canonical.getBytes(StandardCharsets.UTF_8));
    }

    private static String header(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value == null ? "" : value;
    }
}