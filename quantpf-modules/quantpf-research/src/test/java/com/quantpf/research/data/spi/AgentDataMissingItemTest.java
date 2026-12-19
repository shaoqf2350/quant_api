package com.quantpf.research.data.spi;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 5.1 missing 结构化兼容扩展：旧字段不变、新字段稳定、未知时间不伪造。
 */
class AgentDataMissingItemTest {

    @Test
    @DisplayName("5.1-1 旧 dataset/reason 保留，新字段齐全")
    void keepsLegacyFieldsAndAddsStructuredFields() {
        MissingItem item = MissingItem.of("market.bars", "turnoverRate",
            MissingReasonCode.EMPTY, "turnoverRate 本地缺值");
        Map<String, Object> row = item.toJson();

        assertEquals("market.bars", row.get("dataset"));
        assertEquals("turnoverRate 本地缺值", row.get("reason"));
        assertEquals("turnoverRate", row.get("field"));
        assertEquals("EMPTY", row.get("reason_code"));
        assertNull(row.get("as_of"));
        assertNull(row.get("expected_ready_at"));
        assertNull(row.get("alternative_dataset"));
        assertEquals(Set.of("dataset", "reason", "field", "reason_code", "as_of",
            "expected_ready_at", "alternative_dataset"), row.keySet());
        System.out.println("EVIDENCE-5.1-1 KEYS=" + row.keySet());
    }

    @Test
    @DisplayName("5.1-2 STALE 必须带实际截止时点，未知时间不伪造")
    void staleCarriesAsOf() {
        Instant at = Instant.parse("2026-12-01T00:00:00Z");
        MissingItem item = MissingItem.stale("market.bars", "turnoverRate", "行情过期", at);
        Map<String, Object> row = item.toJson();

        assertEquals("STALE", row.get("reason_code"));
        assertEquals("2026-12-01T00:00:00Z", row.get("as_of"));
        assertEquals(at, item.asOf());
        assertNull(row.get("expected_ready_at"));
        assertNull(row.get("alternative_dataset"));
        System.out.println("EVIDENCE-5.1-2 REASON_CODE=STALE AS_OF=" + row.get("as_of")
            + " EXPECTED_READY_AT=null");
    }

    @Test
    @DisplayName("5.1-3 AgentDataEnvelope 的 missing[] 输出新字段")
    void envelopeUsesStructuredMissingShape() {
        ProviderSlice slice = new ProviderSlice("PARTIAL", Map.of("items", List.of()),
            new SourceInfo(null, "tushare"),
            List.of(MissingItem.of("market.bars", "turnoverRate", MissingReasonCode.EMPTY,
                "turnoverRate 本地缺值")), List.of(), Instant.now());
        Map<String, Object> body = AgentDataEnvelope.of("market.bars", slice,
            "2026-12-17T00:00:00Z", "2026-12-17", "FREE");

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> missing = (List<Map<String, Object>>) body.get("missing");
        assertEquals(1, missing.size());
        Map<String, Object> row = missing.getFirst();
        assertEquals("market.bars", row.get("dataset"));
        assertEquals("turnoverRate 本地缺值", row.get("reason"));
        assertEquals("turnoverRate", row.get("field"));
        assertEquals("EMPTY", row.get("reason_code"));
        System.out.println("EVIDENCE-5.1-3 DATASET=" + row.get("dataset")
            + " FIELD=" + row.get("field") + " REASON_CODE=" + row.get("reason_code"));
    }

    @Test
    @DisplayName("5.1-4 reason_code 不得为空")
    void rejectsNullReasonCode() {
        assertThrows(IllegalArgumentException.class,
            () -> MissingItem.of("market.bars", (MissingReasonCode) null, "缺值"));
    }

    @Test
    @DisplayName("5.1-5 未就绪异常携带 reason_code")
    void exceptionCarriesReasonCode() {
        DatasetNotReadyException ex = new DatasetNotReadyException("news.announcements",
            "该来源未获外部模型研究许可或已过期", MissingReasonCode.NO_PERMISSION);
        assertEquals(MissingReasonCode.NO_PERMISSION, ex.reasonCode());
        assertEquals(MissingReasonCode.NOT_READY,
            new DatasetNotReadyException("news.announcements", "开关关闭").reasonCode());
        System.out.println("EVIDENCE-5.1-5 EXCEPTION_REASON_CODE=" + ex.reasonCode());
    }
}
