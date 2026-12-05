package com.quantpf.research.integration.security;

import com.quantpf.research.seminar.TaContentHashService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 契约向量测试（详设 §4.2 / §4.3 / B2）。
 *
 * <p>期望值来自对外契约与《TA 侧开发实施手册》§4.8、§6.6，已由独立实现复算。
 * <b>不允许为了让实现通过而修改期望值</b>——算不出来说明 canonical 拼错了。</p>
 */
class IntegrationProtocolVectorTest {

    /** 测试 secret，非真实 KEY。 */
    private static final byte[] TEST_SECRET = "qpf-selftest-secret-0123456789abcdef".getBytes(StandardCharsets.UTF_8);

    /** TA-1 请求体，357 字节，键按字典序、无空白。 */
    private static final String TA1_BODY = "{\"PCode\":\"2026120402000000001\",\"analysisDate\":\"2026-12-04\","
        + "\"asOf\":\"2026-12-04T01:00:00Z\",\"assets\":[{\"assetClass\":\"STOCK\","
        + "\"instrumentRef\":\"1761400000000028111\",\"symbol\":\"600000\",\"venue\":\"SSE\"}],"
        + "\"contentHash\":\"82015b6da1976622216dd61618f8e086eda14abe4467619e40e7acb399c8ca33\","
        + "\"grantId\":\"grant-20261204-001\",\"market\":\"a_share\",\"schemaVersion\":\"qpf.ta.task.v1\"}";

    @Test
    @DisplayName("TA-1 请求体 sha256 与契约一致（357 字节）")
    void ta1BodySha256() {
        byte[] body = TA1_BODY.getBytes(StandardCharsets.UTF_8);
        assertEquals(357, body.length, "请求体字节数必须为 357");
        assertEquals("cee8df0e0e053d1b6b3dadfb9fef360ebfec158053fc1bc8435003e42dc8a5bd",
            HmacCanonical.sha256Hex(body));
    }

    @Test
    @DisplayName("JSON 五段 canonical 的 HMAC 与契约一致")
    void jsonSignature() {
        byte[] body = TA1_BODY.getBytes(StandardCharsets.UTF_8);
        String canonical = HmacCanonical.json("POST", "/api/dify/tasks/receive",
            "1796374800", "0123456789abcdef0123456789abcdef", body);
        assertEquals("0bd476f9b1da55d5595f48f73303a8fc43981059c2f11ff406b108a50ccd6e32",
            HmacCanonical.hmacSha256Hex(TEST_SECRET, canonical));
    }

    @Test
    @DisplayName("ta_content_hash 与契约一致（pcode 小写、assets 按 symbol 排序）")
    void contentHash() {
        TaContentHashService service = new TaContentHashService();
        String actual = service.hash("2026120402000000001", "a_share", "2026-12-04",
            "2026-12-04T01:00:00Z", "grant-20261204-001",
            List.of(new TaContentHashService.Asset("600000", "SSE", "STOCK", "1761400000000028111")));
        assertEquals("82015b6da1976622216dd61618f8e086eda14abe4467619e40e7acb399c8ca33", actual);
        assertEquals("{\"analysisDate\":\"2026-12-04\",\"asOf\":\"2026-12-04T01:00:00Z\","
                + "\"assets\":[{\"assetClass\":\"STOCK\",\"instrumentRef\":\"1761400000000028111\","
                + "\"symbol\":\"600000\",\"venue\":\"SSE\"}],\"grantId\":\"grant-20261204-001\","
                + "\"market\":\"a_share\",\"pcode\":\"2026120402000000001\"}",
            service.canonicalJson("2026120402000000001", "a_share", "2026-12-04",
                "2026-12-04T01:00:00Z", "grant-20261204-001",
                List.of(new TaContentHashService.Asset("600000", "SSE", "STOCK", "1761400000000028111"))));
    }

    @Test
    @DisplayName("PS-1 multipart 十二段 canonical 的 HMAC 与契约一致")
    void multipartSignature() {
        byte[] file = "# 测试报告\n\n结论：中性。\n".getBytes(StandardCharsets.UTF_8);
        assertEquals(35, file.length, "测试文件必须为 35 字节");
        assertEquals("37ffe0218117617458755178abe7e2c187bc1399a671ce6c5738f45dfc7fcdfc",
            HmacCanonical.sha256Hex(file));
        String canonical = HmacCanonical.multipart("1796374800", "fedcba9876543210fedcba9876543210",
            HmacCanonical.sha256Hex(file), "2026120402000000001", "2026120420101000018",
            "RPT-20261204-001", "report-600000-001", "1", "600000", "a_share");
        assertEquals("1ddebcb5478cfd4a2b11f71645aa6694efaa28e749056b431813c29357317384",
            HmacCanonical.hmacSha256Hex(TEST_SECRET, canonical));
    }

    @Test
    @DisplayName("无 body 请求固定使用空串哈希，不得用空字符串代替")
    void emptyBodyUsesConstant() {
        String canonical = HmacCanonical.json("GET",
            "/api/quant/integration/dify/v1/reports/2026120402000000001/TAS20261204A1B2C3D4",
            "1796374800", "0123456789abcdef0123456789abcdef", new byte[0]);
        assertTrue(canonical.endsWith(HmacCanonical.EMPTY_BODY_SHA256));
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            HmacCanonical.EMPTY_BODY_SHA256);
    }

    @Test
    @DisplayName("签名段含换行必须拒绝，防止 canonical 注入")
    void rejectsNewlineInSegment() {
        assertThrows(IllegalArgumentException.class, () -> HmacCanonical.json("POST",
            "/api/dify/tasks/receive\nX", "1796374800", "0123456789abcdef0123456789abcdef", new byte[0]));
    }

    @Test
    @DisplayName("symbol 带交易所后缀必须拒绝")
    void rejectsSymbolSuffix() {
        TaContentHashService service = new TaContentHashService();
        assertThrows(IllegalArgumentException.class, () -> service.hash("2026120402000000001", "a_share",
            "2026-12-04", "2026-12-04T01:00:00Z", "grant-20261204-001",
            List.of(new TaContentHashService.Asset("600000.SH", "SSE", "STOCK", "1761400000000028111"))));
    }
}
