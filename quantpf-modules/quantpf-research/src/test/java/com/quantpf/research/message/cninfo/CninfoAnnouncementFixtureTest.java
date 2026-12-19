package com.quantpf.research.message.cninfo;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 巨潮公告 JSON/PDF 离线夹具：字段、日期、PDF 直链、空值、重复、异常。 */
class CninfoAnnouncementFixtureTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final CninfoAnnouncementClient.PilotInstrument INSTRUMENT =
        new CninfoAnnouncementClient.PilotInstrument("SSE", "600519");

    private static String fixture(String name) throws Exception {
        try (var in = CninfoAnnouncementFixtureTest.class.getResourceAsStream("/fixtures/cninfo/" + name)) {
            if (in == null) {
                throw new IllegalStateException("fixture missing: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static CninfoAnnouncementClient client() {
        return new CninfoAnnouncementClient(new CninfoPilotProperties(), millis -> { },
            new Random(1), 10, Duration.ofMinutes(1));
    }

    private static List<CninfoAnnouncement> parse(String json) {
        JsonNode root = JSON.readTree(json);
        JsonNode rows = root.path("announcements");
        if (!rows.isArray()) {
            throw new IllegalArgumentException("announcements 必须是数组");
        }
        var client = client();
        var unique = new LinkedHashMap<String, CninfoAnnouncement>();
        for (JsonNode row : rows) {
            var item = client.toAnnouncement(row, INSTRUMENT);
            unique.putIfAbsent(item.externalId(), item);
        }
        return new ArrayList<>(unique.values());
    }

    @Test
    @DisplayName("CNINFO-1 字段映射、UTC/Asia-Shanghai 日期口径、PDF 直链")
    void mapsFieldsDateAndPdf() throws Exception {
        var items = parse(fixture("announcements-600519-20261212.json"));
        assertEquals(1, items.size());

        var item = items.get(0);
        assertEquals("1225720858", item.externalId());
        assertEquals("600519", item.symbol());
        assertEquals("gssh0600519", item.orgId());
        assertEquals("贵州茅台2026年中期权益分派实施公告", item.title());
        assertEquals(Instant.parse("2026-12-11T16:00:00Z"), item.publishedAtUtc());
        assertEquals(LocalDate.of(2026, 12, 12), item.disclosureDate());
        assertEquals("DAY", item.timePrecision(), "零点披露按 DAY");
        assertTrue(item.detailUrl().contains("stockCode=600519"));
        assertTrue(item.detailUrl().contains("announcementId=1225720858"));
        assertEquals("https://static.cninfo.com.cn/finalpage/2026-12-12/1225720858.PDF",
            item.attachmentUrl());
        System.out.println("EVIDENCE-CNINFO-1 DOC=" + item.externalId()
            + " UTC=" + item.publishedAtUtc() + " DATE=" + item.disclosureDate()
            + " PDF=" + item.attachmentUrl());
    }

    @Test
    @DisplayName("CNINFO-2 空 announcements -> 0 行；重复 externalId 只保留 1 行")
    void handlesEmptyAndDuplicate() throws Exception {
        assertEquals(0, parse(fixture("announcements-empty.json")).size());

        var items = parse(fixture("announcements-duplicate.json"));
        assertEquals(1, items.size(), "同一 externalId 必须去重");
        System.out.println("EVIDENCE-CNINFO-2 EMPTY=0 DUPLICATE=1");
    }

    @Test
    @DisplayName("CNINFO-3 缺 id/标题/时间、非法附件路径 -> IllegalStateException")
    void rejectsMalformed() throws Exception {
        var client = client();

        JsonNode base = JSON.readTree(fixture("announcements-600519-20261212.json"));
        ObjectNode row = (ObjectNode) base.path("announcements").get(0);

        ObjectNode noId = row.deepCopy();
        noId.remove("announcementId");
        assertThrows(IllegalStateException.class, () -> client.toAnnouncement(noId, INSTRUMENT));

        ObjectNode noTime = row.deepCopy();
        noTime.remove("announcementTime");
        assertThrows(IllegalStateException.class, () -> client.toAnnouncement(noTime, INSTRUMENT));

        ObjectNode noTitle = row.deepCopy();
        noTitle.remove("announcementTitle");
        assertThrows(IllegalStateException.class, () -> client.toAnnouncement(noTitle, INSTRUMENT));

        ObjectNode badPdf = row.deepCopy();
        badPdf.put("adjunctUrl", "https://evil.example/x.pdf");
        assertThrows(IllegalStateException.class, () -> client.toAnnouncement(badPdf, INSTRUMENT));

        ObjectNode traversal = row.deepCopy();
        traversal.put("adjunctUrl", "../x.pdf");
        assertThrows(IllegalStateException.class, () -> client.toAnnouncement(traversal, INSTRUMENT));

        ObjectNode noPdf = row.deepCopy();
        noPdf.put("adjunctUrl", "");
        assertEquals(null, client.toAnnouncement(noPdf, INSTRUMENT).attachmentUrl(),
            "无附件时返回 null，不编造 PDF");
        System.out.println("EVIDENCE-CNINFO-3 MALFORMED=IllegalStateException EMPTY_PDF=null");
    }
}
