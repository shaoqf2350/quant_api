package com.quantpf.web.controller;

import jakarta.servlet.http.HttpServletRequest;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import static com.quantpf.research.seminar.SeminarResultPayload.hash;

/** Authenticates the exact callback path and body. Key identity scopes the caller; forwarded headers are ignored. */
final class SeminarCallbackSignature {
    static final String PATH = "/api/quant/integration/dify/v1/seminar-events";
    private static final Pattern TOKEN = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}");
    private static final Pattern NONCE = Pattern.compile("[a-zA-Z0-9_-]{22,128}");

    private SeminarCallbackSignature() {}

    static Verified check(HttpServletRequest request, Clock clock, String keyId, byte[] secret, byte[] body) {
        String timestamp = single(request, "X-Timestamp"), nonce = single(request, "X-Nonce");
        String supplied = single(request, "X-Signature"), requestId = single(request, "X-Request-Id");
        if (!"POST".equals(request.getMethod()) || !PATH.equals(request.getRequestURI()) || request.getQueryString() != null
            || !keyId.equals(single(request, "X-Key-Id")) || !timestamp.matches("[0-9]{10}") || !NONCE.matcher(nonce).matches()
            || !TOKEN.matcher(requestId).matches() || !supplied.matches("[a-f0-9]{64}")) throw new SecurityException();
        var signedAt = Instant.ofEpochSecond(Long.parseLong(timestamp));
        if (Duration.between(signedAt, clock.instant()).abs().compareTo(Duration.ofMinutes(5)) > 0) throw new SecurityException();
        String digest = hash(body);
        byte[] signed = ("POST\n" + PATH + '\n' + timestamp + '\n' + nonce + '\n' + digest).getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(mac(secret, signed), HexFormat.of().parseHex(supplied))) throw new SecurityException();
        return new Verified(keyId, signedAt, nonce, requestId, digest, hash(supplied.getBytes(StandardCharsets.US_ASCII)), hash(signed));
    }

    private static String single(HttpServletRequest request, String name) {
        var headers = request.getHeaders(name);
        if (headers == null || !headers.hasMoreElements()) throw new SecurityException();
        String value = headers.nextElement();
        if (headers.hasMoreElements()) throw new SecurityException();
        return value;
    }

    private static byte[] mac(byte[] secret, byte[] input) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return mac.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    record Verified(String keyId, Instant signedAt, String nonce, String requestId, String rawHash, String signatureHash, String headersHash) {}
}
