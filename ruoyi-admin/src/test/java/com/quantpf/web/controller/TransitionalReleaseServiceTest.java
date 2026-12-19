package com.quantpf.web.controller;

import com.quantpf.research.data.release.TransitionalReleaseProperties;
import com.quantpf.research.data.release.TransitionalReleaseService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 过渡期数据放行判定单测：开关默认关闭、白名单精确匹配、派生来源 `#DERIVED` 归基底来源、
 * 告警标签格式、关闭时不产生告警。本机制不改任何数据行与快照状态。
 */
class TransitionalReleaseServiceTest {

    private TransitionalReleaseService service(boolean enabled, List<String> sources, boolean warn) {
        TransitionalReleaseProperties p = new TransitionalReleaseProperties();
        p.setEnabled(enabled);
        p.setAllowedSources(sources);
        p.setAppendWarning(warn);
        return new TransitionalReleaseService(p);
    }

    @Test
    @DisplayName("默认关闭：不放行、不告警")
    void disabledByDefault() {
        TransitionalReleaseService s = service(false, List.of("SINA"), true);
        assertFalse(s.active());
        assertFalse(s.isReleased("SINA"));
        assertTrue(s.warningsFor("market.bars", List.of("SINA")).isEmpty());
    }

    @Test
    @DisplayName("开启但白名单为空：仍然不放行（避免空名单被误读为放行全部）")
    void enabledButEmptyAllowlist() {
        TransitionalReleaseService s = service(true, List.of(), true);
        assertFalse(s.active());
        assertFalse(s.isReleased("SINA"));
    }

    @Test
    @DisplayName("白名单命中：放行并生成 TRANSITIONAL_SOURCE 标签")
    void releasedSourceProducesWarning() {
        TransitionalReleaseService s = service(true, List.of("SINA"), true);
        assertTrue(s.active());
        assertTrue(s.isReleased("SINA"));
        assertFalse(s.isReleased("EASTMONEY"));
        List<String> w = s.warningsFor("market.bars", List.of("SINA"));
        assertEquals(1, w.size());
        assertEquals("TRANSITIONAL_SOURCE:market.bars=SINA(TEST/UNVERIFIED)", w.get(0));
    }

    @Test
    @DisplayName("派生来源 SINA#DERIVED 按基底 SINA 判定")
    void derivedSourceMatchesBase() {
        TransitionalReleaseService s = service(true, List.of("SINA"), true);
        assertTrue(s.isReleased("SINA#DERIVED"));
        List<String> w = s.warningsFor("market.bars", List.of("SINA#DERIVED"));
        assertEquals(1, w.size());
        assertTrue(w.get(0).contains("SINA#DERIVED"));
    }

    @Test
    @DisplayName("大小写不敏感")
    void caseInsensitive() {
        TransitionalReleaseService s = service(true, List.of("SINA"), true);
        assertTrue(s.isReleased("sina"));
    }

    @Test
    @DisplayName("关闭告警：仍放行但不追加标签")
    void noWarningWhenDisabledFlag() {
        TransitionalReleaseService s = service(true, List.of("SINA"), false);
        assertTrue(s.isReleased("SINA"));
        assertTrue(s.warningsFor("market.bars", List.of("SINA")).isEmpty());
    }

    @Test
    @DisplayName("多来源：只为已放行的来源出标签，去重")
    void multipleSourcesDedup() {
        TransitionalReleaseService s = service(true, List.of("SINA", "EASTMONEY"), true);
        List<String> w = s.warningsFor("market.bars", List.of("SINA", "SINA", "TUSHARE_PRO"));
        assertEquals(1, w.size());
        assertTrue(w.get(0).contains("SINA"));
    }
}
