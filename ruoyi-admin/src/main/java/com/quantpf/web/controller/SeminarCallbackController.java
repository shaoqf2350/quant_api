package com.quantpf.web.controller;

import com.quantpf.research.seminar.SeminarCallbackInbox;
import jakarta.servlet.http.HttpServletRequest;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.web.interceptor.SuppressRequestParameterLog;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@RestController
@SuppressRequestParameterLog
@ConditionalOnProperty(prefix = "quantpf.research.seminar.callback", name = "enabled", havingValue = "true")
class SeminarCallbackController {
    private static final Logger LOG = LoggerFactory.getLogger(SeminarCallbackController.class);
    private final SeminarCallbackInbox inbox;
    private final String keyId;
    private final byte[] secret;
    private final String environment;
    private final String provider;
    private final String principal;
    private final Set<String> allowedIps;
    private final Clock clock;

    SeminarCallbackController(SeminarCallbackInbox inbox,
                              @Value("${quantpf.research.seminar.callback.key-id:}") String keyId,
                              @Value("${quantpf.research.seminar.callback.secret-base64:}") String base64,
                              @Value("${quantpf.research.seminar.callback.environment:}") String environment,
                              @Value("${quantpf.research.seminar.callback.provider:}") String provider,
                              @Value("${quantpf.research.seminar.callback.principal:}") String principal,
                              @Value("${quantpf.research.seminar.callback.allowed-ips:}") String ips) {
        this.inbox = inbox;
        this.keyId = require(keyId, 128);
        this.environment = require(environment, 32);
        this.provider = require(provider, 64);
        this.principal = require(principal, 128);
        this.allowedIps = Arrays.stream(ips.split(",")).map(String::strip).filter(ip -> !ip.isEmpty()).collect(Collectors.toUnmodifiableSet());
        this.clock = Clock.systemUTC();
        try { this.secret = Base64.getDecoder().decode(base64); }
        catch (IllegalArgumentException e) { throw new IllegalStateException("Invalid seminar callback configuration"); }
        if (secret.length < 32 || allowedIps.isEmpty()) throw new IllegalStateException("Seminar callback requires a dedicated key and explicit source IPs");
    }

    @PostMapping(SeminarCallbackSignature.PATH)
    ResponseEntity<Map<String, String>> receive(HttpServletRequest request) {
        if (!allowedIps.contains(request.getRemoteAddr())) {
            LOG.warn("Seminar callback denied: source IP not permitted");
            return error(403, "CALLBACK_SOURCE_DENIED");
        }
        if (!(request.getAttribute(SeminarCallbackFilterConfig.RAW_BYTES) instanceof byte[] raw)) return error(503, "CALLBACK_UNAVAILABLE");
        try {
            String contentType = (String) request.getAttribute(SeminarCallbackFilterConfig.JSON_TYPE);
            if (contentType == null || !MediaType.APPLICATION_JSON.isCompatibleWith(MediaType.parseMediaType(contentType))) return error(415, "CALLBACK_JSON_REQUIRED");
        } catch (IllegalArgumentException ex) { return error(415, "CALLBACK_JSON_REQUIRED"); }
        SeminarCallbackSignature.Verified verified;
        try { verified = SeminarCallbackSignature.check(request, clock, keyId, secret, raw); }
        catch (SecurityException ex) {
            LOG.warn("Seminar callback denied: invalid authentication");
            return error(401, "CALLBACK_SIGNATURE_INVALID");
        }
        var caller = new SeminarCallbackInbox.Caller(environment, provider, principal, verified.keyId(), verified.signedAt(),
            verified.requestId(), verified.nonce(), verified.rawHash(), verified.signatureHash(), verified.headersHash());
        try {
            var receipt = inbox.receive(caller, raw);
            return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(receipt);
        } catch (ServiceException ex) {
            if (Integer.valueOf(409).equals(ex.getCode())) {
                LOG.warn("Seminar callback rejected: event or nonce conflicts with existing data");
                return error(409, "CALLBACK_CONFLICT");
            }
            if (Integer.valueOf(400).equals(ex.getCode())) return error(400, "CALLBACK_SCHEMA_INVALID");
            return error(503, "CALLBACK_UNAVAILABLE");
        } catch (org.springframework.dao.DataAccessException ex) {
            LOG.warn("Seminar callback storage unavailable: {}", ex.getClass().getSimpleName());
            return error(503, "CALLBACK_UNAVAILABLE");
        }
    }

    private static ResponseEntity<Map<String, String>> error(int code, String message) {
        return ResponseEntity.status(code).cacheControl(CacheControl.noStore()).body(Map.of("error", message));
    }

    private static String require(String value, int max) {
        if (value.length() > max || !value.matches("[a-zA-Z0-9][a-zA-Z0-9._-]*")) throw new IllegalStateException("Invalid seminar callback identity configuration");
        return value;
    }
}
