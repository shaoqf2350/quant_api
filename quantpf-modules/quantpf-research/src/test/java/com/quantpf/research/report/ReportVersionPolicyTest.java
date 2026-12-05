package com.quantpf.research.report;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 幂等与版本策略（详设 §5.7 第 8 条）。
 */
class ReportVersionPolicyTest {

    private static final String SHA = "37ffe0218117617458755178abe7e2c187bc1399a671ce6c5738f45dfc7fcdfc";
    private static final String OTHER_SHA =
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    private static ReportVersionPolicy.Existing existing() {
        return new ReportVersionPolicy.Existing(9L, "quant/research/test/a.md", SHA,
            "RPT-1", "report-600000-001", java.time.Instant.parse("2026-12-04T08:00:00Z"));
    }

    @Test
    @DisplayName("同版本同 sha 同外部标识 → 复用原 objectKey")
    void reuse() {
        assertEquals(ReportVersionPolicy.Decision.REUSE,
            ReportVersionPolicy.decide(existing(), SHA, "RPT-1", "report-600000-001"));
    }

    @Test
    @DisplayName("同版本不同 sha → 冲突")
    void differentShaConflicts() {
        assertEquals(ReportVersionPolicy.Decision.CONFLICT,
            ReportVersionPolicy.decide(existing(), OTHER_SHA, "RPT-1", "report-600000-001"));
    }

    @Test
    @DisplayName("同 sha 但外部报告 ID 不同 → 冲突")
    void differentReportIdConflicts() {
        assertEquals(ReportVersionPolicy.Decision.CONFLICT,
            ReportVersionPolicy.decide(existing(), SHA, "RPT-2", "report-600000-001"));
    }

    @Test
    @DisplayName("同 sha 但外部产物键不同 → 冲突")
    void differentArtifactKeyConflicts() {
        assertEquals(ReportVersionPolicy.Decision.CONFLICT,
            ReportVersionPolicy.decide(existing(), SHA, "RPT-1", "report-600000-002"));
    }
}