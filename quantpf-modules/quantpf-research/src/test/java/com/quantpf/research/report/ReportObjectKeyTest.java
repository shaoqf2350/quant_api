package com.quantpf.research.report;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 对象键形态（详设 §5.7）：环境必须小写且与 artifact.environment 同值。
 */
class ReportObjectKeyTest {

    @Test
    @DisplayName("TEST 必须落成小写 test，且 {env} 与列值一致")
    void environmentLowercased() {
        String key = ReportObjectKey.of("TEST", 1761400000000000001L, "2026120120101000018",
            "9f2c".concat("0".repeat(60)), "text/markdown");
        assertTrue(key.startsWith("quant/research/test/seminars/1761400000000000001/"));
        assertEquals("test", ReportObjectKey.environment("TEST"));
        assertEquals("test", ReportObjectKey.environment(" test "));
    }

    @Test
    @DisplayName("三种白名单 MIME 的扩展名")
    void extensions() {
        assertEquals(".md", ReportObjectKey.ext("text/markdown"));
        assertEquals(".txt", ReportObjectKey.ext("text/plain"));
        assertEquals(".json", ReportObjectKey.ext("application/json"));
    }

    @Test
    @DisplayName("非白名单 MIME 直接 400 MIME_NOT_ALLOWED")
    void rejectsOtherMime() {
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> ReportObjectKey.ext("application/zip"));
        assertEquals("MIME_NOT_ALLOWED", ex.code());
        assertEquals(400, ex.status());
    }

    @Test
    @DisplayName("路径分隔符等非法环境值必须拒绝，防止对象键穿越")
    void rejectsUnsafeEnvironment() {
        ReportUploadException ex = assertThrows(ReportUploadException.class,
            () -> ReportObjectKey.environment("../prod"));
        assertEquals("INVALID_PARAM", ex.code());
    }
}