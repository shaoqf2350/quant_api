package com.quantpf.research.message.cninfo;

import com.quantpf.research.data.provider.NewsAnnouncementsProvider;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.DatasetNotReadyException;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ResearchContext;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 来源公告连库集成测试（设计 §10，2026-12-14）。
 *
 * <p>依赖环境变量 {@code QPF_RESEARCH_ACCEPTANCE_JDBC} 指向已重放全部迁移的隔离库；
 * 未设置时跳过，保证默认构建不受影响。只操作本测试自建的行，结束按外键反序清理。</p>
 */
class SourceAnnouncementReadIntegrationTest {

    private static final String SOURCE_CODE = "CNINFO_IT";
    private static final long SOURCE_ID = 998001L;
    private static final long SNAPSHOT_ID = 998002L;
    private static final long MESSAGE_ID = 998003L;
    private static final long VERSION_ID = 998004L;
    private static final long TICKER_ID = 998005L;
    private static final long POLICY_ID = 998006L;
    private static final String EXTERNAL_ID = "IT-998001";
    private static final String SYMBOL = "600519";
    private static final String AS_OF = "2026-12-13T07:00:00Z";

    private JdbcTemplate jdbc() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null && !url.isBlank(),
            "未设置 QPF_RESEARCH_ACCEPTANCE_JDBC，跳过连库用例");
        return new JdbcTemplate(new DriverManagerDataSource(url, "root", ""));
    }

    private void seed(JdbcTemplate jdbc) {
        cleanup(jdbc);
        jdbc.update("""
            INSERT INTO quantpf_data_source(pk_id,source_code,source_name,status)
            VALUES(?,?,'cninfo-it','PENDING_CONFIRMATION')
            ON DUPLICATE KEY UPDATE source_name='cninfo-it'
            """, SOURCE_ID, SOURCE_CODE);
        final Long uid = jdbc.queryForObject("SELECT MIN(user_id) FROM sys_user", Long.class);
        Assumptions.assumeTrue(uid != null, "sys_user 无可用审批人，跳过");
        final long sid = jdbc.queryForObject(
            "SELECT pk_id FROM quantpf_data_source WHERE source_code=?", Long.class, SOURCE_CODE);
        jdbc.update("""
            INSERT INTO quantpf_data_raw_snapshot(pk_id,snapshot_id,source_id,external_id,observed_at,
               available_at,content_hash,parser_version,authorization_status,idempotency_key,create_time)
            VALUES(?,'IT-998001',?,?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),REPEAT('a',64),'it','AUTHORIZED','IT-998001',UTC_TIMESTAMP(3))
            """, SNAPSHOT_ID, sid, EXTERNAL_ID);
        jdbc.update("""
            INSERT INTO quantpf_research_message(pk_id,msg_code,source_external_id,msg_type,title,region_scope,
               country_code,msg_time,display_timezone,available_at,source_id,raw_snapshot_id,authorization_status,
               quality_status,origin_type,validation_state,source_url,status,content_version,published_version_no,
               row_version,create_time,update_time)
            VALUES(?,'2026121399999999999',?,'announcements','集成测试公告','DOMESTIC','CN',
               '2026-12-12 16:00:00','Asia/Shanghai','2026-12-13 01:00:00',?,?,'AUTHORIZED','AVAILABLE',
               'SOURCE','PASSED','https://www.cninfo.com.cn/x','DRAFT',1,NULL,0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, MESSAGE_ID, EXTERNAL_ID, sid, SNAPSHOT_ID);
        jdbc.update("""
            INSERT INTO quantpf_research_message_version(pk_id,message_id,version_no,payload_schema_version,
               full_payload,content_hash,published_at,available_at,origin_type,validation_state,published_by,
               create_time,update_time)
            VALUES(?,?,1,'qpf.message.v1',
               JSON_OBJECT('metadata',JSON_OBJECT(),'detail',JSON_OBJECT(),'references',JSON_ARRAY()),
               REPEAT('b',64),'2026-12-13 01:00:00','2026-12-13 01:00:00','SOURCE','PASSED',?,
               UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, VERSION_ID, MESSAGE_ID, uid);
        jdbc.update("""
            INSERT INTO quantpf_research_message_ticker(pk_id,message_version_id,instrument_pk_id,ticker,
               relation,weight,create_time)
            VALUES(?,?,NULL,?,'PRIMARY',1.000000,UTC_TIMESTAMP(3))
            """, TICKER_ID, VERSION_ID, SYMBOL);
        jdbc.update("""
            UPDATE quantpf_research_message SET status='PUBLISHED',published_version_no=1,content_version=1,
               row_version=row_version+1 WHERE pk_id=? AND status='DRAFT'
            """, MESSAGE_ID);
        jdbc.update("""
            INSERT INTO quantpf_research_message_source_policy(pk_id,source_id,endpoint_name,fetch_allowed,
               store_allowed,display_allowed,research_allowed,store_days,expires_at,closed,policy_version,
               evidence_ref,reviewed_by,create_time,update_time)
            VALUES(?,?,'hisAnnouncement',1,1,1,1,0,NULL,0,'v1','IT-EVIDENCE-001',?,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, POLICY_ID, sid, uid);
    }

    private void cleanup(JdbcTemplate jdbc) {
        jdbc.update("DELETE FROM quantpf_research_message_source_policy WHERE pk_id=?", POLICY_ID);
        jdbc.update("DELETE FROM quantpf_research_message_ticker WHERE pk_id=?", TICKER_ID);
        jdbc.update("DELETE FROM quantpf_research_message_ref WHERE message_version_id=?", VERSION_ID);
        // 复合外键要求先解除发布指针，再删版本。
        jdbc.update("UPDATE quantpf_research_message SET published_version_no=NULL,status='DRAFT' WHERE pk_id=?",
            MESSAGE_ID);
        jdbc.update("DELETE FROM quantpf_research_message_version WHERE pk_id=?", VERSION_ID);
        jdbc.update("DELETE FROM quantpf_research_message WHERE pk_id=?", MESSAGE_ID);
        jdbc.update("DELETE FROM quantpf_data_raw_snapshot WHERE pk_id=?", SNAPSHOT_ID);
        // 本测试使用专用 source_code=CNINFO_IT，不碰生产 CNINFO 行；清理只删自己。
        jdbc.update("DELETE FROM quantpf_data_source WHERE pk_id=? AND source_code=?", SOURCE_ID, SOURCE_CODE);
    }

    private NewsAnnouncementsProvider provider(JdbcTemplate jdbc) {
        CninfoPilotProperties pilot = new CninfoPilotProperties();
        pilot.setResearchEgressEnabled(true);
        pilot.setDisplayEnabled(true);
        return new NewsAnnouncementsProvider(jdbc, 5, pilot, new MessageSourcePolicyService(jdbc), SOURCE_CODE);
    }

    private ResearchContext context() {
        return new ResearchContext("PCODE-IT", "grant-it", "TEST", AS_OF, "2026-12-13",
            Instant.parse("2026-12-13T07:30:00Z"));
    }

    @Test
    void permittedReadReturnsSeededDocIdAndRevocationClosesIt() {
        JdbcTemplate jdbc = jdbc();
        try {
            seed(jdbc);
            NewsAnnouncementsProvider provider = provider(jdbc);
            AgentDataRequest request = new AgentDataRequest("news.announcements", "a_share", SYMBOL, AS_OF,
                "2026-12-13", null, null, null, null, null, context());
            ProviderSlice slice = provider.load(request);
            assertEquals("READY", slice.dataStatus());
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) slice.data();
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = (List<Map<String, Object>>) data.get("items");
            assertTrue(items.stream().anyMatch(i -> "2026121399999999999".equals(i.get("docId"))),
                "应返回夹具公告的 docId，实际=" + items);

            // 撤权：把策略置为 closed，下一次请求必须拒绝
            jdbc.update("UPDATE quantpf_research_message_source_policy SET closed=1 WHERE pk_id=?", POLICY_ID);
            assertThrows(DatasetNotReadyException.class, () -> provider.load(request));

            // 无凭证：回退人工路径，来源消息不可见。
            // 验收库可能已有该标的人工消息，因此“抛 NOT_READY（无人工消息）”与
            // “返回 READY 但列表中没有来源 docId”都算正确；关键是绝不能出现夹具 docId。
            AgentDataRequest legacy = new AgentDataRequest("news.announcements", "a_share", SYMBOL, AS_OF,
                "2026-12-13");
            try {
                ProviderSlice legacySlice = provider.load(legacy);
                @SuppressWarnings("unchecked")
                Map<String, Object> legacyData = (Map<String, Object>) legacySlice.data();
                @SuppressWarnings("unchecked")
                List<Map<String, Object>> legacyItems = (List<Map<String, Object>>) legacyData.get("items");
                assertTrue(legacyItems.stream().noneMatch(
                        i -> "2026121399999999999".equals(i.get("docId"))),
                    "无凭证路径不得返回来源公告 docId，实际=" + legacyItems);
            } catch (DatasetNotReadyException ex) {
                // 验收库没有该标的人工消息时，NOT_READY 也是正确行为。
            }
        } finally {
            cleanup(jdbc);
        }
    }

    @Test
    void asOfBeforeAvailabilityIsRejected() {
        JdbcTemplate jdbc = jdbc();
        try {
            seed(jdbc);
            NewsAnnouncementsProvider provider = provider(jdbc);
            String early = "2026-12-12T00:00:00Z";
            ResearchContext earlyContext = new ResearchContext("PCODE-IT", "grant-it", "TEST", early,
                "2026-12-12", Instant.parse("2026-12-12T00:30:00Z"));
            AgentDataRequest request = new AgentDataRequest("news.announcements", "a_share", SYMBOL, early,
                "2026-12-12", null, null, null, null, null, earlyContext);
            DatasetNotReadyException ex = assertThrows(DatasetNotReadyException.class, () -> provider.load(request));
            assertTrue(ex.getMessage().contains("无获准公告") || ex.getMessage().contains("未采集"), ex.getMessage());
        } finally {
            cleanup(jdbc);
        }
    }

    private static String utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC).toString();
    }
}
