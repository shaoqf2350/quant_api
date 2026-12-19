package com.quantpf.research.message.cninfo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 公告试点专用持久化（设计 §5）。只写消息域既有表，不新增事实表。
 *
 * <p>事务边界由 {@link CninfoAnnouncementCollector} 按单条公告控制；本类不自行开事务。</p>
 */
@Repository
public class SourceAnnouncementRepository {

    private static final ZoneId CODE_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter CODE_PREFIX = DateTimeFormatter.ofPattern("yyyyMMddHHmm");

    private final JdbcTemplate jdbc;

    public SourceAnnouncementRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 来源数据源 ID（目录登记，不等于已启用）。 */
    public Optional<Long> sourceId(String sourceCode) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT pk_id FROM quantpf_data_source WHERE source_code=? LIMIT 1", sourceCode);
        return rows.isEmpty() ? Optional.empty() : Optional.of(((Number) rows.get(0).get("pk_id")).longValue());
    }

    /** 本地标的 ID；匹配不到返回空，不猜、不新建。 */
    public Optional<Long> instrumentId(String venue, String code) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT pk_id FROM quantpf_instrument WHERE instrument_code=? AND exchange_code=? "
                + "AND asset_class='STOCK' AND status='ACTIVE' LIMIT 2", code, venue);
        if (rows.size() != 1) {
            return Optional.empty();
        }
        return Optional.of(((Number) rows.get(0).get("pk_id")).longValue());
    }

    /** 已存在的来源公告主记录（同一来源 + 外部公告 ID）。 */
    public Optional<Long> findMessageId(long sourceId, String externalId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT pk_id FROM quantpf_research_message WHERE source_id=? AND source_external_id=? LIMIT 1",
            sourceId, externalId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(((Number) rows.get(0).get("pk_id")).longValue());
    }

    /** 当前发布版本摘要。 */
    public Optional<LatestVersion> latestVersion(long messageId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
            SELECT v.pk_id, v.version_no, v.content_hash, v.published_at, v.available_at
              FROM quantpf_research_message m JOIN quantpf_research_message_version v
                ON v.message_id=m.pk_id AND v.version_no=m.published_version_no
             WHERE m.pk_id=?
            """, messageId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        Map<String, Object> row = rows.get(0);
        return Optional.of(new LatestVersion(
            ((Number) row.get("pk_id")).longValue(),
            ((Number) row.get("version_no")).intValue(),
            String.valueOf(row.get("content_hash")),
            toLocal(row.get("published_at")),
            toLocal(row.get("available_at"))));
    }

    /** 编码：Asia/Shanghai yyyyMMddHHmm + 7 位序号（雪花尾数，唯一键兜底）。 */
    public String nextMsgCode(long snowflakeId) {
        String prefix = CODE_PREFIX.format(LocalDateTime.now(CODE_ZONE));
        long suffix = Math.floorMod(snowflakeId, 10_000_000L);
        return prefix + String.format("%07d", suffix);
    }

    /** 写原始快照（只存归一化元数据与证据哈希，不存全文/PDF）。 */
    public long insertSnapshot(long sourceId, String externalId, String contentHash,
                               LocalDateTime publishedAt, LocalDateTime availableAt, long snowflakeId) {
        String snapshotId = "CNINFO-" + externalId;
        String idempotencyKey = sha256(sourceId + "|" + externalId + "|" + contentHash);
        jdbc.update("""
            INSERT INTO quantpf_data_raw_snapshot(pk_id,snapshot_id,source_id,external_id,request_time,
               observed_at,published_at,available_at,content_hash,parser_version,response_schema_version,
               authorization_status,idempotency_key,create_time)
            VALUES (?,?,?,?,?,?,?,?,?,'cninfo-pilot-v1','cninfo.hisAnnouncement.v1','AUTHORIZED',?,?)
            """, snowflakeId, snapshotId, sourceId, externalId, availableAt, availableAt,
            publishedAt, availableAt, contentHash, idempotencyKey, availableAt);
        return snowflakeId;
    }

    /**
     * 新建来源公告主记录。
     *
     * <p>发布指针必须留空：{@code fk_rm_published_version (pk_id, published_version_no) → version(message_id, version_no)}
     * 是复合外键，先写指针会 1452。版本写入后由 {@link #bindFirstVersion} 回填。</p>
     */
    public long insertMessage(long snowflakeId, String msgCode, String externalId, String title, String sourceUrl,
                              LocalDateTime msgTime, LocalDateTime availableAt, long sourceId,
                              long rawSnapshotId, long publishedBy) {
        jdbc.update("""
            INSERT INTO quantpf_research_message(pk_id,msg_code,source_external_id,msg_type,sub_type,title,summary,region_scope,
               country_code,msg_time,display_timezone,available_at,source_id,raw_snapshot_id,
               authorization_status,quality_status,origin_type,validation_state,source_url,ref_url,status,
               content_version,published_version_no,row_version,create_by,create_time,update_by,update_time)
            VALUES (?,?,?,'announcements',NULL,?,NULL,'DOMESTIC','CN',?,'Asia/Shanghai',?,?,?,
               'AUTHORIZED','AVAILABLE','SOURCE','PASSED',?,?,'DRAFT',1,NULL,0,?,?,?,?)
            """, snowflakeId, msgCode, externalId, title, msgTime, availableAt, sourceId, rawSnapshotId,
            sourceUrl, sourceUrl, publishedBy, availableAt, publishedBy, availableAt);
        return snowflakeId;
    }

    /**
     * 首版本写入后转发布：先 DRAFT（CHECK 要求 PUBLISHED 必须有指针，FK 又要求指针指向已存在版本），
     * 版本落库后再原子置 PUBLISHED + 指针，同时满足 ck_rm_published 与 fk_rm_published_version。
     */
    public int publishFirstVersion(long messageId, int versionNo) {
        return jdbc.update("""
            UPDATE quantpf_research_message
               SET status='PUBLISHED', published_version_no=?, content_version=GREATEST(content_version,?),
                   row_version=row_version+1, update_time=UTC_TIMESTAMP(3)
             WHERE pk_id=? AND status='DRAFT' AND published_version_no IS NULL AND del_flag=0
            """, versionNo, versionNo, messageId);
    }

    /** 追加不可变版本（同一消息的新版本）。 */
    public long insertVersion(long snowflakeId, long messageId, int versionNo, String payloadJson,
                              String contentHash, LocalDateTime publishedAt, LocalDateTime availableAt,
                              long publishedBy, String remark) {
        jdbc.update("""
            INSERT INTO quantpf_research_message_version(pk_id,message_id,version_no,payload_schema_version,
               full_payload,content_hash,published_at,available_at,origin_type,validation_state,published_by,
               create_by,create_time,update_by,update_time,remark)
            VALUES (?,?,?,'qpf.message.v1',?,?,?,?, 'SOURCE','PASSED',?,?,?,?,?,?)
            """, snowflakeId, messageId, versionNo, payloadJson, contentHash, publishedAt, availableAt,
            publishedBy, publishedBy, availableAt, publishedBy, availableAt, remark);
        return snowflakeId;
    }

    /** 版本级引用：官方详情与可选附件地址（不落 PDF）。 */
    public void insertReference(long pkId, long versionId, int refNo, String refKind, String url,
                                String title, String evidenceJson, long actor, LocalDateTime now) {
        jdbc.update("""
            INSERT INTO quantpf_research_message_ref(pk_id,message_version_id,ref_no,ref_kind,ref_url,
               ref_title,evidence_snapshot,create_by,create_time,update_by,update_time)
            VALUES (?,?,?,?,?,?,?,?,?,?,?)
            """, pkId, versionId, refNo, refKind, url, title, evidenceJson, actor, now, actor, now);
    }

    /** 标的关联：同码不同市场不串号。 */
    public void insertTicker(long pkId, long versionId, Long instrumentPkId, String ticker,
                             String relation, long actor, LocalDateTime now) {
        jdbc.update("""
            INSERT INTO quantpf_research_message_ticker(pk_id,message_version_id,instrument_pk_id,ticker,
               relation,weight,create_time)
            VALUES (?,?,?,?,?,1.000000,?)
            """, pkId, versionId, instrumentPkId, ticker, relation, now);
    }

    /** 原子推进发布指针（仅当当前指针未变化）。 */
    public int advancePointer(long messageId, int expectedVersionNo, int nextVersionNo, String hash64) {
        return jdbc.update("""
            UPDATE quantpf_research_message
               SET published_version_no=?, content_version=GREATEST(content_version,?), row_version=row_version+1,
                   update_time=UTC_TIMESTAMP(3)
             WHERE pk_id=? AND published_version_no=? AND del_flag=0 AND status='PUBLISHED'
            """, nextVersionNo, nextVersionNo, messageId, expectedVersionNo);
    }

    /** 内容一致性：规范化证据哈希。 */
    public String evidenceHash(CninfoAnnouncement item) {
        return sha256(String.join("|",
            item.externalId(), item.symbol(), item.orgId(), item.title(),
            item.publishedAtUtc().toString(), item.timePrecision(),
            nullSafe(item.detailUrl()), nullSafe(item.attachmentUrl())));
    }

    /** 版本 JSON（qpf.message.v1 兼容结构；只含获准字段）。 */
    public String versionPayload(CninfoAnnouncement item, int versionNo, String hash) {
        StringBuilder refs = new StringBuilder();
        if (item.detailUrl() != null) {
            refs.append("{\"kind\":\"SOURCE\",\"refUrl\":\"").append(escape(item.detailUrl())).append("\"}");
        }
        if (item.attachmentUrl() != null) {
            if (refs.length() > 0) {
                refs.append(',');
            }
            refs.append("{\"kind\":\"REFERENCE\",\"refUrl\":\"").append(escape(item.attachmentUrl())).append("\"}");
        }
        return "{\"schemaVersion\":\"qpf.message.v1\",\"versionNo\":" + versionNo
            + ",\"metadata\":{\"msgType\":\"announcements\",\"title\":\"" + escape(item.title())
            + "\",\"originType\":\"SOURCE\",\"authorizationStatus\":\"AUTHORIZED\",\"validationState\":\"PASSED\""
            + ",\"sourceTimePrecision\":\"" + item.timePrecision()
            + "\",\"disclosureDate\":\"" + item.disclosureDate()
            + "\",\"contentHash\":\"" + hash + "\"}"
            + ",\"detail\":{\"content\":null,\"background\":null,\"influence\":null,\"communityDiscussion\":null}"
            + ",\"references\":[" + refs + "]}";
    }

    /** 正文落库：无 detail 行则插入；已有但正文为空则补写；已有正文不覆盖。 */
    public int saveContent(long messageId, String content, long actor, LocalDateTime now) {
        if (content == null || content.isBlank()) {
            return 0;
        }
        Integer existing = jdbc.queryForObject(
            "SELECT COUNT(*) FROM quantpf_research_message_detail WHERE message_pk_id=?", Integer.class, messageId);
        if (existing != null && existing > 0) {
            return jdbc.update("""
                UPDATE quantpf_research_message_detail
                   SET content=CASE WHEN content IS NULL OR content='' THEN ? ELSE content END,
                       update_by=?, update_time=?
                 WHERE message_pk_id=?
                """, content, actor, now, messageId);
        }
        return jdbc.update("""
            INSERT INTO quantpf_research_message_detail(message_pk_id,content,create_by,create_time,update_by,update_time)
            VALUES(?,?,?,?,?,?)
            """, messageId, content, actor, now, actor, now);
    }

    /** 正文（详情展示用）；无则 null。 */
    public String content(long messageId) {
        var rows = jdbc.queryForList(
            "SELECT content FROM quantpf_research_message_detail WHERE message_pk_id=?", messageId);
        return rows.isEmpty() || rows.get(0).get("content") == null ? null
            : String.valueOf(rows.get(0).get("content"));
    }

    public String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length() + 8);
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    private static LocalDateTime toLocal(Object value) {
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt;
        }
        throw new IllegalStateException("无法解析时间列：" + value);
    }

    /** 当前发布版本摘要。 */
    public record LatestVersion(long versionId, int versionNo, String contentHash,
                                LocalDateTime publishedAt, LocalDateTime availableAt) {
    }
}
