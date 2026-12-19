package com.quantpf.collector.adapter.shfe;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** 上期所正式 adapter 的最小边界：标识正确、默认关闭时 fail-closed（不发请求）。 */
class ShfeDailyAdapterTest {

    @Test
    @DisplayName("SHFE-ADAPTER 默认关闭时拒绝 fetch")
    void disabledByDefault() {
        var props = new ShfeProperties();
        var adapter = new ShfeDailyAdapter(props);

        assertEquals("shfe-daily", adapter.parserKey());
        assertEquals("v1", adapter.parserVersion());
        assertThrows(IllegalStateException.class, () -> adapter.fetch(null));
        System.out.println("EVIDENCE-SHFE-ADAPTER KEY=shfe-daily VERSION=v1 DEFAULT=closed");
    }
}
