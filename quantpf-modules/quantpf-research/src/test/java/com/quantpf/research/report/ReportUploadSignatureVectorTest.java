package com.quantpf.research.report;

import com.quantpf.research.integration.security.HmacCanonical;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * PS-1 multipart 十二段签名向量（手册 §6.6，测试 secret 仅供自测）。
 *
 * <p>签的是“文件 SHA-256 + 12 个字段值”，不含 boundary、不含整包 body hash。</p>
 */
class ReportUploadSignatureVectorTest {

    private static final String SECRET = "qpf-selftest-secret-0123456789abcdef";
    private static final String FILE_TEXT = "# 测试报告\n\n结论：中性。\n";
    private static final String FILE_SHA256 = "37ffe0218117617458755178abe7e2c187bc1399a671ce6c5738f45dfc7fcdfc";
    private static final String EXPECTED_SIGNATURE =
        "1ddebcb5478cfd4a2b11f71645aa6694efaa28e749056b431813c29357317384";

    @Test
    @DisplayName("文件字节 → sha256 命中向量（35 字节）")
    void fileHashMatchesVector() {
        byte[] bytes = FILE_TEXT.getBytes(StandardCharsets.UTF_8);
        assertEquals(35, bytes.length, "向量文件固定 35 字节");
        assertEquals(FILE_SHA256, HmacCanonical.sha256Hex(bytes));
    }

    @Test
    @DisplayName("十二段 canonical → X-Signature 命中向量")
    void signatureMatchesVector() {
        String canonical = HmacCanonical.multipart("1796374800", "fedcba9876543210fedcba9876543210",
            FILE_SHA256, "2026120402000000001", "2026120420101000018", "RPT-20261204-001",
            "report-600000-001", "1", "600000", "a_share");
        assertEquals(EXPECTED_SIGNATURE, HmacCanonical.hmacSha256Hex(SECRET.getBytes(StandardCharsets.US_ASCII), canonical));
    }

    @Test
    @DisplayName("canonical 首段固定 POST、第二段固定上传路径、末尾无换行")
    void canonicalShape() {
        String canonical = HmacCanonical.multipart("1796374800", "fedcba9876543210fedcba9876543210",
            FILE_SHA256, "2026120402000000001", "2026120420101000018", "RPT-20261204-001",
            "report-600000-001", "1", "600000", "a_share");
        assertEquals(12, canonical.split("\n", -1).length);
        assertEquals("POST", canonical.split("\n", -1)[0]);
        assertEquals("/api/quant/integration/dify/v1/reports", canonical.split("\n", -1)[1]);
        assertEquals(false, canonical.endsWith("\n"));
    }
}