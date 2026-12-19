package com.quantpf.research.message.cninfo;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 巨潮适配器纯解析测试（设计 §4.1）。不发网络请求、不连库。
 */
class CninfoAnnouncementClientTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final CninfoAnnouncementClient client = new CninfoAnnouncementClient(new CninfoPilotProperties());

    @Test
    void resolveAcceptsOnlyShanghaiAndShenzhenSixDigitCodes() {
        assertTrue(client.resolve("SSE:600519").isPresent());
        assertTrue(client.resolve("szse:000002").isPresent());
        assertEquals("SSE", client.resolve("SSE:600519").orElseThrow().venue());
        assertTrue(client.resolve("SSE:60051").isEmpty());
        assertTrue(client.resolve("BSE:830799").isEmpty());
        assertTrue(client.resolve("XXXX:600519").isEmpty());
        assertTrue(client.resolve("600519").isEmpty());
        assertTrue(client.resolve(null).isEmpty());
    }

    @Test
    void announcementMapsDayPrecisionAndBuildsOfficialLinks() {
        ObjectNode row = sampleRow("1225720858", "600519", "gssh0600519",
            "<em>贵州茅台</em>2026年中期权益分派实施公告", 1_797_004_800_000L,
            "finalpage/2026-12-12/1225720858.PDF");
        CninfoAnnouncement item = client.toAnnouncement(row,
            new CninfoAnnouncementClient.PilotInstrument("SSE", "600519"));
        assertEquals("1225720858", item.externalId());
        assertEquals("贵州茅台2026年中期权益分派实施公告", item.title());
        assertEquals("DAY", item.timePrecision());
        assertEquals(LocalDate.of(2026, 12, 12), item.disclosureDate());
        assertEquals("2026-12-11T16:00:00Z", item.publishedAtUtc().atOffset(ZoneOffset.UTC).toInstant().toString());
        assertTrue(item.detailUrl().startsWith("https://www.cninfo.com.cn/new/disclosure/detail?stockCode=600519"));
        assertEquals("https://static.cninfo.com.cn/finalpage/2026-12-12/1225720858.PDF", item.attachmentUrl());
    }

    @Test
    void minutePrecisionWhenSourceTimeIsNotMidnight() {
        ObjectNode row = sampleRow("1225720974", "000002", "gssz0000002", "关于持有人会议的提示性公告",
            1_797_043_200_000L, "finalpage/2026-12-12/1225720974.PDF");
        CninfoAnnouncement item = client.toAnnouncement(row,
            new CninfoAnnouncementClient.PilotInstrument("SZSE", "000002"));
        assertEquals("MINUTE", item.timePrecision());
    }

    @Test
    void rejectsMismatchedSymbolAndMissingId() {
        ObjectNode wrong = sampleRow("1", "000001", "gssz0000001", "标题", 1_797_004_800_000L, null);
        assertThrows(IllegalStateException.class, () -> client.toAnnouncement(wrong,
            new CninfoAnnouncementClient.PilotInstrument("SZSE", "000002")));
        ObjectNode noId = sampleRow("", "000002", "gssz0000002", "标题", 1_797_004_800_000L, null);
        assertThrows(IllegalStateException.class, () -> client.toAnnouncement(noId,
            new CninfoAnnouncementClient.PilotInstrument("SZSE", "000002")));
    }

    @Test
    void attachmentUrlRejectsCrossSiteAndTraversal() {
        assertNull(CninfoAnnouncementClient.attachmentUrl(""));
        assertNull(CninfoAnnouncementClient.attachmentUrl("finalpage/x/1.HTML"));
        assertThrows(IllegalStateException.class,
            () -> CninfoAnnouncementClient.attachmentUrl("//evil.example.com/a.pdf"));
        assertThrows(IllegalStateException.class,
            () -> CninfoAnnouncementClient.attachmentUrl("finalpage/../../a.pdf"));
        assertThrows(IllegalStateException.class,
            () -> CninfoAnnouncementClient.attachmentUrl("https://evil.example.com/a.pdf"));
    }

    @Test
    void plainTextStripsTagsAndCapsLength() {
        assertEquals("甲 乙", CninfoAnnouncementClient.plainText("<b>甲</b>&nbsp;乙"));
        assertEquals(500, CninfoAnnouncementClient.plainText("x".repeat(800)).length());
    }

    private ObjectNode sampleRow(String id, String secCode, String orgId, String title, long millis,
                                 String adjunctUrl) {
        ObjectNode row = json.createObjectNode();
        row.put("announcementId", id);
        row.put("secCode", secCode);
        row.put("orgId", orgId);
        row.put("announcementTitle", title);
        row.put("announcementTime", millis);
        row.put("adjunctUrl", adjunctUrl);
        return row;
    }
}
