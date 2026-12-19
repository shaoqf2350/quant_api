package com.quantpf.research.message.cninfo;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 出站防护测试（设计 §4.1 补充：请求头、抖动、退避、预算、403/空体）。
 * 不发真实网络请求，休眠用记录器替代。
 */
class CninfoAnnouncementClientGuardTest {

    private static CninfoAnnouncementClient client(long minIntervalMillis, List<Long> sleeps,
                                                   int maxRequests, Random random) {
        CninfoPilotProperties properties = new CninfoPilotProperties();
        properties.setMinIntervalMillis(minIntervalMillis);
        CninfoAnnouncementClient.Sleeper sleeper = sleeps::add;
        return new CninfoAnnouncementClient(properties, sleeper, random, maxRequests, Duration.ofHours(3));
    }

    @Test
    void headersCarryUserAgentRefererAndAccept() {
        HttpRequest request = CninfoAnnouncementClient.withHeaders(
                HttpRequest.newBuilder(URI.create(CninfoAnnouncementClient.SITE)))
            .GET().build();
        assertEquals("QuantPF-pilot/1.0", request.headers().firstValue("User-Agent").orElseThrow());
        assertEquals("https://www.cninfo.com.cn/new/commonUrl?url=disclosure/list/notice",
            request.headers().firstValue("Referer").orElseThrow());
        assertTrue(request.headers().firstValue("Accept").orElseThrow().contains("application/json"));
    }

    @Test
    void jitterStaysWithinContractRange() {
        List<Long> sleeps = new ArrayList<>();
        CninfoAnnouncementClient client = client(0, sleeps, 10_000, new Random(20261214L));
        for (int i = 0; i < 500; i++) {
            int jitter = client.nextJitterMillis();
            assertTrue(jitter >= 800 && jitter <= 1500, "抖动越界：" + jitter);
        }
        // 配置的最小间隔作为下限：1200 时区间为 [1200,1500]
        CninfoAnnouncementClient higher = client(1200, sleeps, 10_000, new Random(1L));
        for (int i = 0; i < 200; i++) {
            int jitter = higher.nextJitterMillis();
            assertTrue(jitter >= 1200 && jitter <= 1500, "下限未生效：" + jitter);
        }
    }

    @Test
    void beforeRequestSleepsJitterAndStopsAtBudget() {
        List<Long> sleeps = new ArrayList<>();
        CninfoAnnouncementClient client = client(0, sleeps, 2, new Random(3L));
        client.beforeRequest();
        client.beforeRequest();
        assertEquals(2, sleeps.size());
        assertTrue(sleeps.stream().allMatch(v -> v >= 800 && v <= 1500));
        assertThrows(CninfoAnnouncementClient.BudgetExhaustedException.class, client::beforeRequest);
    }

    @Test
    void backoffSequenceDoublesAndCaps() {
        assertEquals(1_000L, CninfoAnnouncementClient.backoffMillis(1));
        assertEquals(2_000L, CninfoAnnouncementClient.backoffMillis(2));
        assertEquals(4_000L, CninfoAnnouncementClient.backoffMillis(3));
        assertEquals(8_000L, CninfoAnnouncementClient.backoffMillis(4));
        assertEquals(32_000L, CninfoAnnouncementClient.backoffMillis(6));
        assertEquals(60_000L, CninfoAnnouncementClient.backoffMillis(7));
        assertEquals(60_000L, CninfoAnnouncementClient.backoffMillis(30));

        List<Long> sleeps = new ArrayList<>();
        CninfoAnnouncementClient client = client(0, sleeps, 100, new Random(5L));
        client.afterFailure();
        client.afterFailure();
        client.afterFailure();
        assertEquals(List.of(1_000L, 2_000L, 4_000L), sleeps);
        client.afterSuccess();
        client.afterFailure();
        assertEquals(1_000L, sleeps.get(sleeps.size() - 1), "成功后应重置退避");
    }

    @Test
    void forbiddenIsFailureNotEmptyPage() {
        IllegalStateException forbidden = assertThrows(IllegalStateException.class,
            () -> CninfoAnnouncementClient.decodeBody(403, "{}".getBytes(StandardCharsets.UTF_8)));
        assertTrue(forbidden.getMessage().contains("403"), forbidden.getMessage());

        IllegalStateException empty = assertThrows(IllegalStateException.class,
            () -> CninfoAnnouncementClient.decodeBody(200, new byte[0]));
        assertTrue(empty.getMessage().contains("空响应"), empty.getMessage());

        assertThrows(IllegalStateException.class,
            () -> CninfoAnnouncementClient.decodeBody(200, null));
        assertThrows(IllegalStateException.class,
            () -> CninfoAnnouncementClient.decodeBody(503, "{\"x\":1}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(CninfoAnnouncementClient.ThrottledException.class,
            () -> CninfoAnnouncementClient.decodeBody(429, new byte[0]));

        assertEquals("{\"totalAnnouncement\":0}",
            CninfoAnnouncementClient.decodeBody(200, "{\"totalAnnouncement\":0}".getBytes(StandardCharsets.UTF_8)));
    }
}
