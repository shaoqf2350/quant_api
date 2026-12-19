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
            return errors.write(503, "INBOX_STORAGE_UNAVAILABLE", "入站报文缓存缺失（网关/过滤器未就绪），请重试", true, headerRequestId);
        }
        IntegrationHmacService.Verified verified;
        try {
            verified = verifier.verifyJson(request, raw);
        } catch (IntegrationAuthException ex) {
            LOG.warn("PS-2 验签失败：internalCode={}，requestId={}，path={}，bytes={}", ex.code(), headerRequestId,
                request.getRequestURI(), raw.length);
            return errors.write(401, "UNAUTHORIZED", authMessage(ex.code()), false, headerRequestId);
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
            // R37：草稿态任务的回传属于「调用方状态错」，与 PS-1 对齐直接 409 失败，让 TA 立刻停手转人工
            if ("TASK_NOT_SUBMITTED".equals(receipt.get("reason"))) {
                LOG.warn("PS-2 拒绝草稿任务回传：eventId={}，requestId={}，receiptId={}", event.eventId(), requestId,
                    receipt.get("receiptId"));
                return errors.write(409, "TASK_NOT_SUBMITTED",
                    "任务仍为草稿态（未提交），不能接收 TA 的结果回传；请先在系统内提交该任务后再推送", false, requestId);
            }
        } catch (org.dromara.common.core.exception.ServiceException ex) {
            if (Integer.valueOf(409).equals(ex.getCode())) {
                LOG.warn("PS-2 内容冲突：eventId={}，requestId={}", event.eventId(), requestId);
                return errors.write(409, "EVENT_CONTENT_CONFLICT", "同一 eventId 的内容与首次不一致", false,
                    requestId);
            }
            LOG.warn("PS-2 入站回执失败：eventId={}，code={}，requestId={}", event.eventId(), ex.getCode(), requestId);
            return errors.write(503, "QUEUE_UNAVAILABLE", "入站队列/派发暂不可用（code=" + ex.getCode() + "），请重试", true, requestId);
        } catch (org.springframework.dao.DataAccessException ex) {
            LOG.warn("PS-2 入站回执存储不可用：{}，eventId={}，requestId={}", ex.getClass().getSimpleName(),
                event.eventId(), requestId);
            return errors.write(503, "INBOX_STORAGE_UNAVAILABLE", "入站存储暂不可用（" + ex.getClass().getSimpleName() + "），请重试", true, requestId);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        // 成功回执显式透出 requestId：此前 TA 只能按 receiptId 反查（追加字段，向后兼容）
        body.put("requestId", requestId);
        body.put("receiptId", receipt.get("receiptId"));
        body.put("status", receipt.get("status"));
        if (receipt.get("reason") != null) {
            // R36：被隔离时把具体原因回给 TA（如 TASK_NOT_SUBMITTED / TASK_ARCHIVED / UNKNOWN_SUBJECT）
            body.put("reason", receipt.get("reason"));
        }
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

    /**
     * 鉴权失败的具体原因（R35）：契约码仍为 UNAUTHORIZED（不改 TA 侧分支），
     * 但 message 必须说清是时钟、签名、nonce 还是 keyId 的问题；只回事实，不回签名值与 secret。
     *
     * @param internalCode 内部错误码（AUTH_*）
     * @return 面向 TA 的原因文案
     */
    private static String authMessage(String internalCode) {
        return switch (internalCode == null ? "" : internalCode) {
            case "AUTH_TIMESTAMP_INVALID" -> "签名时间戳缺失或超出 ±5 分钟（请校准 NTP）";
            case "AUTH_SIGNATURE_INVALID" -> "签名不匹配（请核对五段原文：METHOD/路径/时间戳/nonce/body 哈希）";
            case "AUTH_NONCE_REPLAY" -> "nonce 重放（同一 nonce 只能使用一次）";
            case "AUTH_KEY_UNKNOWN" -> "X-Key-Id 未注册或不属于本作用域（或该 key 的 secret 未注入）";
            default -> "未通过集成鉴权（internalCode=" + (internalCode == null ? "null" : internalCode) + "）";
        };
    }
}
