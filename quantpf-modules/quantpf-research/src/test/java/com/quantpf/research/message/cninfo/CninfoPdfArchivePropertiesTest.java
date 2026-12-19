package com.quantpf.research.message.cninfo;

import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 2 小时口径的默认值断言，防止 Scheduler/Properties/YAML 再次漂移。 */
class CninfoPdfArchivePropertiesTest {

    @Test
    void defaultsAreTwoHoursAndFiveMinutes() throws Exception {
        var properties = new CninfoPdfArchiveProperties();
        assertTrue(properties.isEnabled());
        assertEquals(7_200_000L, properties.getIntervalMs());
        assertEquals(300_000L, properties.getInitialDelayMs());
        assertEquals("cninfo-pdf-archive", properties.getLockName());
        assertEquals(15, properties.getLockLeaseMinutes());

        var method = CninfoPdfArchiveScheduler.class.getDeclaredMethod("archive");
        Scheduled scheduled = method.getAnnotation(Scheduled.class);
        assertNotNull(scheduled);
        assertEquals("${quantpf.research.data.cninfo.pdf-archive.interval-ms:7200000}",
            scheduled.fixedDelayString());
        assertEquals("${quantpf.research.data.cninfo.pdf-archive.initial-delay-ms:300000}",
            scheduled.initialDelayString());
        System.out.println("EVIDENCE-PDF-ARCHIVE-DEFAULTS intervalMs=7200000 initialDelayMs=300000");
    }
}
