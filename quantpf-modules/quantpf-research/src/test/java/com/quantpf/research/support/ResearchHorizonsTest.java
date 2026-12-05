package com.quantpf.research.support;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResearchHorizonsTest {
    @Test void daysAreNotYears() {
        assertEquals("SHORT", ResearchHorizons.period("20_TRADING_DAYS"));
        assertEquals("MEDIUM", ResearchHorizons.period("3M"));
        assertEquals("LONG", ResearchHorizons.period("1Y"));
        assertNull(ResearchHorizons.period("UNSPECIFIED"));
    }
}
