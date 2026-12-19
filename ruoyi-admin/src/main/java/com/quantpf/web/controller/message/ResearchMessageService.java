package com.quantpf.web.controller.message;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import com.quantpf.domain.enums.QuantDictEnum;
import com.quantpf.domain.research.message.ResearchMessageModels.*;
import com.quantpf.research.reference.ResearchReferenceService;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.enums.UserType;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.json.utils.JsonUtils;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.model.LoginUser;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static com.quantpf.web.controller.message.ResearchMessageStore.*;
import static com.quantpf.web.controller.message.QuantResearchMessageController.PREFIX;

@Service
@RequiredArgsConstructor
public class ResearchMessageService {
    static final String API = "/api/quant/research/message";
    private static final String SCHEMA = "qpf.message.v1";
    private static final DateTimeFormatter BUCKET = DateTimeFormatter.ofPattern("yyyyMMddHHmm", Locale.ROOT).withZone(ZoneId.of("Asia/Shanghai"));
    private static final String[] EDIT_FIELDS = {"msg_type", "sub_type", "title", "summary", "region_scope", "country_code",
        "admin_region_code", "locality_name", "event_type", "msg_time", "available_at", "display_timezone", "ref_url",
        "primary_oss_id", "beneficiary_summary", "loser_summary", "authenticity_score", "authenticity_basis",
        "authenticity_method", "authenticity_reviewer_id", "authenticity_reviewed_at"};
    private static final String[] METADATA_FIELDS = {"msg_code", "msg_type", "sub_type", "title", "summary", "region_scope",
        "country_code", "admin_region_code", "locality_name", "event_type", "msg_time", "available_at", "display_timezone",
        "source_id", "raw_snapshot_id", "authorization_status", "quality_status", "origin_type", "validation_state",
        "authenticity_score", "authenticity_basis", "authenticity_method", "authenticity_reviewer_id", "authenticity_reviewed_at",
        "beneficiary_summary", "loser_summary", "source_url", "ref_url", "primary_oss_id"};
    private static final List<String> BODY_FIELDS = List.of("content", "background", "influence", "community_discussion");
    private static final List<String> PUBLIC_PRIVATE_FIELDS = List.of("primaryOssId", "authenticityReviewerId", "rawSnapshotId");
    private final ResearchMessageStore store;
    private final ResearchReferenceService reference;
    private final ResearchMessageOss oss;
    private final Snowflake snowflake;
    /** 追加在末尾：保持既有 4 参构造前缀不变（测试与手工装配依赖该顺序）。 */
    private final com.quantpf.research.message.cninfo.CninfoPilotProperties pilot;
    private final com.quantpf.research.message.cninfo.MessageSourcePolicyService sourcePolicies;

    /** Public view is authenticated but not a management read; an unpublished edit remains invisible. */
    @Transactional(readOnly = true)
    public org.dromara.common.core.domain.PageResult<Row> page(Query q) {
        Actor actor = actor("list");
        if (q.isManagement()) management(actor);
        boolean work = q.isManagement();
        validate(q.getMsgType(), Type.values()); validate(q.getSubType(), SubType.values());
        validate(q.getRegionScope(), Region.values()); validate(q.getEventType(), Event.values()); validate(q.getStatus(), Status.values());
        String code = clean(q.getMsgCode());
        if (code != null && !code.matches("[0-9]{1,19}")) throw invalid("消息编码筛选仅支持数字前缀");
        Long source = nullableId(q.getSourceId());
        Instant from = parseInstant(q.getFrom()); Instant to = parseInstant(q.getTo());
        if (from != null && to != null && from.isAfter(to)) throw invalid("开始时间不能晚于结束时间");
        int page = q.getPageNum() == null ? 1 : q.getPageNum();
        int limit = q.getPageSize() == null ? 20 : q.getPageSize();
        if (page < 1 || page > 10000 || limit < 1 || limit > 100) throw invalid("页码或每页条数超出限制");
        var args = new MapSqlParameterSource();
        String publicFrom = sourceDisplayReadable() ? PUBLIC_WITH_SOURCE_FROM : PUBLIC_FROM;
        var where = new StringBuilder(work ? WORKING_FROM : publicFrom);
        if (work && !actor.global()) { where.append(" AND m.create_by=:actor "); args.addValue("actor", actor.id()); }
        exact(where, args, field(work, "msgType", "msg_type"), "type", clean(q.getMsgType()));
        exact(where, args, field(work, "subType", "sub_type"), "sub", clean(q.getSubType()));
        exact(where, args, field(work, "regionScope", "region_scope"), "region", clean(q.getRegionScope()));
        exact(where, args, field(work, "eventType", "event_type"), "event", clean(q.getEventType()));
        exact(where, args, field(work, "sourceId", "source_id"), "source", work || source == null ? source : source.toString());
        exact(where, args, work ? "m.status" : "'PUBLISHED'", "status", clean(q.getStatus()));
        if (code != null) { where.append(" AND m.msg_code LIKE :code "); args.addValue("code", code + "%"); }
        String title = field(work, "title", "title"), time = field(work, "msgTime", "msg_time");
        String keyword = clean(q.getKeyword());
        if (keyword != null) {
            where.append(" AND ").append(title).append(" LIKE :title ESCAPE '!' ");
            args.addValue("title", keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        if (from != null) { where.append(" AND ").append(time).append(">=:from "); args.addValue("from", work ? utc(from) : iso(from)); }
        if (to != null) { where.append(" AND ").append(time).append("<=:to "); args.addValue("to", work ? utc(to) : iso(to)); }
        long total = ((Number) store.query("SELECT COUNT(*) AS total" + where, args).getFirst().get("total")).longValue();
        args.addValue("limit", limit).addValue("offset", (page - 1L) * limit);
        String selection = "SELECT m.pk_id,m.msg_code,m.published_version_no,m.authenticity_score,m.authenticity_reviewed_at," + field(work,"msgType","msg_type") + " AS msg_type,"
            + field(work,"subType","sub_type") + " AS sub_type," + title + " AS title," + field(work,"summary","summary") + " AS summary,"
            + field(work,"regionScope","region_scope") + " AS region_scope," + field(work,"eventType","event_type") + " AS event_type,"
            + time + " AS msg_time," + field(work,"displayTimezone","display_timezone") + " AS display_timezone,"
            + field(work,"sourceId","source_id") + " AS source_id," + (work ? "m.origin_type,m.status,m.row_version,m.content_version, (" + EDITABLE
            + ") AS editable, EXISTS(SELECT 1" + PUBLIC_FROM.replace(" m ", " pm ").replace("m.", "pm.") + " AND pm.pk_id=m.pk_id) AS publicly_visible"
            : "v.origin_type,'PUBLISHED' AS status,NULL AS row_version,v.version_no AS content_version,0 AS editable,1 AS publicly_visible");
        var rows = store.query(selection + where + " ORDER BY " + time + " DESC,m.pk_id DESC LIMIT :limit OFFSET :offset", args)
            .stream().map(this::row).toList();
        return org.dromara.common.core.domain.PageResult.build(rows, total);
    }

    /**
     * 来源公告是否可读（设计 §4.2）：展示开关 + 来源策略 display_allowed 双门禁。
     * 任一不满足即回退为“仅人工消息”，不做部分放行。
     */
    private boolean sourceDisplayReadable() {
        if (pilot == null || !pilot.isDisplayEnabled()) {
            return false;
        }
        var rows = store.query("SELECT pk_id FROM quantpf_data_source WHERE source_code='CNINFO' LIMIT 1");
        if (rows.isEmpty()) {
            return false;
        }
        long sourceId = ((Number) rows.getFirst().get("pk_id")).longValue();
        return sourcePolicies != null && sourcePolicies.canDisplay(sourcePolicies.active(sourceId));
    }

    @Transactional(readOnly = true)
    public Map<String, Object> detail(long id, boolean work) {
        Actor actor = actor("view");
        if (!work) return withFreshScore(publishedDetail(id), id);
        management(actor);
        var m = scoped(id, actor, false, false);
        var d = body(id);
        var result = map("id", Long.toString(id), "status", text(m, "status"), "rowVersion", text(m, "row_version"),
            "contentVersion", m.get("content_version"), "publishedVersionNo", m.get("published_version_no"), "metadata", metadata(m),
            "detail", bodyView(d), "references", draftReferences(m, d), "fileUrl", null, "editable", editable(m),
            "publiclyVisible", publicVersion(id) != null, "withdrawReason", m.get("withdraw_reason"));
        return result;
    }

    /**
     * 附加“当前评分”（设计 2026-12-14 调整）：评分写在主表，不进入不可变发布版本，
     * 因此已发布消息的详情也要从主表实时取，才能看到最新评分。
     */
    private Map<String, Object> withFreshScore(Map<String, Object> result, long id) {
        if (result == null) {
            return result;
        }
        var row = store.one("""
            SELECT authenticity_score,authenticity_basis,authenticity_method,
                   authenticity_reviewer_id,authenticity_reviewed_at,row_version,origin_type,status,
                   msg_code,msg_type,sub_type,title,summary,region_scope,event_type,msg_time,available_at,display_timezone
              FROM quantpf_research_message WHERE pk_id=? AND del_flag=0
            """, id);
        if (row == null) {
            return result;
        }
        // 来源公告的历史 payload 只存了最少字段；用主表补齐展示所需元数据，避免页面出现“—”空白。
        if (result.get("metadata") instanceof tools.jackson.databind.node.ObjectNode md) {
            putIfAbsent(md, "msgCode", row.get("msg_code"));
            putIfAbsent(md, "msgType", row.get("msg_type"));
            putIfAbsent(md, "subType", row.get("sub_type"));
            putIfAbsent(md, "title", row.get("title"));
            putIfAbsent(md, "summary", row.get("summary"));
            putIfAbsent(md, "regionScope", row.get("region_scope"));
            putIfAbsent(md, "eventType", row.get("event_type"));
            putIfAbsent(md, "displayTimezone", row.get("display_timezone"));
            if (row.get("msg_time") != null) {
                md.put("msgTime", iso(local(row.get("msg_time"))));
            }
            if (row.get("available_at") != null) {
                md.put("availableAt", iso(local(row.get("available_at"))));
            }
        }
        // 正文已在 detail 表保存（PDF 抽取）；历史 payload 的 detail.content 为空，这里补进响应。
        var contentRow = store.one("SELECT content FROM quantpf_research_message_detail WHERE message_pk_id=?", id);
        if (contentRow != null && contentRow.get("content") != null
            && result.get("detail") instanceof tools.jackson.databind.node.ObjectNode detailNode
            && (detailNode.path("content").isMissingNode() || detailNode.path("content").isNull())) {
            detailNode.put("content", String.valueOf(contentRow.get("content")));
        }
        result.put("authenticityScore", row.get("authenticity_score"));
        result.put("authenticityBasis", row.get("authenticity_basis"));
        result.put("authenticityMethod", row.get("authenticity_method"));
        result.put("authenticityReviewerId", row.get("authenticity_reviewer_id") == null ? null
            : String.valueOf(row.get("authenticity_reviewer_id")));
        result.put("authenticityReviewedAt", row.get("authenticity_reviewed_at") == null ? null
            : iso(local(row.get("authenticity_reviewed_at"))));
        result.put("originType", row.get("origin_type"));
        result.put("rowVersion", String.valueOf(row.get("row_version")));
        return result;
    }

    private static void putIfAbsent(tools.jackson.databind.node.ObjectNode node, String field, Object value) {
        if (node.path(field).isMissingNode() || node.path(field).isNull()) {
            if (value != null) {
                node.put(field, String.valueOf(value));
            }
        }
    }

    @Transactional
    public Receipt create(Draft draft) {
        Actor actor = actor("create");
        if (draft.expectedVersion() != null) throw invalid("新增不接受 expectedVersion");
        LocalDateTime now = dbNow();
        var fields = editParams(draft, actor.id(), actor.id(), now);
        String minute = BUCKET.format(now.toInstant(ZoneOffset.UTC));
        // Insert-or-lock the namespace key. The duplicate branch increments the existing row under
        // its InnoDB lock; first allocation is 1. Saturation never wraps and rolls back on rejection.
        int sequenceRows = store.update("""
            INSERT INTO quantpf_research_code_sequence(pk_id,business_type,minute_bucket,`last_value`,create_by,create_time,update_by,update_time)
            VALUES (?,'MESSAGE',?,1,?,?,?,?) AS incoming
            ON DUPLICATE KEY UPDATE
                update_by=IF(quantpf_research_code_sequence.`last_value`<9999999,incoming.update_by,quantpf_research_code_sequence.update_by),
                update_time=IF(quantpf_research_code_sequence.`last_value`<9999999,incoming.update_time,quantpf_research_code_sequence.update_time),
                `last_value`=LEAST(quantpf_research_code_sequence.`last_value`+1,9999999)
            """, snowflake.nextId(), minute, actor.id(), now, actor.id(), now);
        var seq = store.one("SELECT `last_value` FROM quantpf_research_code_sequence WHERE business_type='MESSAGE' AND minute_bucket=? FOR UPDATE", minute);
        int counter = intValue(seq, "last_value");
        // Prove the final slot has not already been used, independent of the driver's affected-row convention.
        String code = minute + String.format(Locale.ROOT, "%07d", counter);
        if (sequenceRows == 0 || (counter == 9999999 && store.one("SELECT pk_id FROM quantpf_research_message WHERE msg_code=?", code) != null)) {
            throw new ServiceException("当前分钟消息编码已耗尽", 42212);
        }
        long id = snowflake.nextId();
        fields.addValue("id", id).addValue("code", code).addValue("actor", actor.id()).addValue("now", now);
        String columns = String.join(",", EDIT_FIELDS);
        String values = ":" + String.join(",:", EDIT_FIELDS);
        changed(store.update("INSERT INTO quantpf_research_message(pk_id,msg_code,origin_type,create_by,create_time,update_by,update_time," + columns
            + ") VALUES(:id,:code,'MANUAL',:actor,:now,:actor,:now," + values + ")", fields));
        changed(store.update("""
            INSERT INTO quantpf_research_message_detail(message_pk_id,content,background,influence,community_discussion,
               draft_refs_json,create_by,create_time,update_by,update_time)
            VALUES (:id,:content,:background,:influence,:community_discussion,:draft_refs_json,:actor,:now,:actor,:now)
            """, fields));
        audit(actor, id, "CREATE", now, map("rowVersion", "0", "contentVersion", 1));
        return new Receipt(Long.toString(id), "0", 1, null);
    }

    @Transactional
    public Receipt edit(long id, Draft draft) {
        Actor actor = actor("edit");
        var m = lock(id, actor, draft.expectedVersion());
        requireEditable(m);
        LocalDateTime now = dbNow();
        var fields = editParams(draft, longValue(m, "create_by"), actor.id(), now);
        long next = longValue(m, "row_version") + 1;
        int version = intValue(m, "content_version") + ("DRAFT".equals(text(m, "status")) ? 0 : 1);
        fields.addValue("id", id).addValue("actor", actor.id()).addValue("now", now).addValue("version", version)
            .addValue("next", next).addValue("expected", next - 1);
        String assignments = Arrays.stream(EDIT_FIELDS).map(key -> key + "=:" + key).collect(java.util.stream.Collectors.joining(","));
        changed(store.update("UPDATE quantpf_research_message SET " + assignments + ",status='DRAFT',content_version=:version,"
            + "row_version=:next,authorization_status='PENDING',quality_status='PENDING_REVIEW',validation_state='PENDING',"
            + "update_by=:actor,update_time=:now WHERE pk_id=:id AND row_version=:expected AND del_flag=0", fields));
        store.update("""
            UPDATE quantpf_research_message_detail SET content=:content,background=:background,influence=:influence,
               community_discussion=:community_discussion,draft_refs_json=:draft_refs_json,update_by=:actor,update_time=:now
            WHERE message_pk_id=:id
            """, fields);
        audit(actor, id, "EDIT", now, map("rowVersion", Long.toString(next), "contentVersion", version,
            "authenticityScored", fields.getValue("authenticity_score") != null,
            "authenticityScore", fields.getValue("authenticity_score"),
            "authenticityMethod", fields.getValue("authenticity_method"),
            "authenticityBasisHash", fields.getValue("authenticity_basis") == null ? null : hash(String.valueOf(fields.getValue("authenticity_basis")))));
        if (fields.getValue("authenticity_score") != null) {
            org.slf4j.LoggerFactory.getLogger(ResearchMessageService.class).info(
                "event=message.authenticity.review messageId={} actorId={} rowVersion={} score={} method={} basisHash={}",
                id, actor.id(), next, fields.getValue("authenticity_score"), fields.getValue("authenticity_method"),
                hash(String.valueOf(fields.getValue("authenticity_basis"))));
        }
        return new Receipt(Long.toString(id), Long.toString(next), version, integer(m, "published_version_no"));
    }

    @Transactional
    public Receipt publish(long id, Command command) {
        Actor actor = actor("publish");
        var m = lock(id, actor, command.expectedVersion());
        requireEditable(m);
        String reason = checkedReason(command);
        if (!"DRAFT".equals(text(m, "status"))) throw conflict("只有草稿可以发布；请先保存修订");
        if (!Boolean.TRUE.equals(command.publicationConfirmed())) throw new ServiceException("请由人工确认正文、引用及附件的发布授权", 40311);
        var d = body(id);
        if (clean(text(d, "content")) == null) throw invalid("发布前需填写正文");
        String country = text(m, "country_code");
        if (country != null) reference.requireRegion(country, text(m, "admin_region_code"));
        String link = safeLink(text(m, "ref_url"));
        LocalDateTime now = dbNow();
        if (local(m.get("available_at")).isAfter(now) || local(m.get("msg_time")).isAfter(now)) {
            throw invalid("消息发生时间和合法可得时间均不能晚于当前时间");
        }
        if (m.get("withdrawn_at") != null && !now.isAfter(local(m.get("withdrawn_at")))) {
            throw conflict("新发布时点必须晚于撤回时点，请稍后重试");
        }
        int versionNo = intValue(m, "content_version");
        Integer previous = integer(m, "published_version_no");
        if (previous != null && versionNo <= previous) throw conflict("请保存新修订再发布");
        Long ossId = numeric(m.get("primary_oss_id"));
        var attachment = ossId == null ? null : oss.requireForPublication(ossId, longValue(m, "create_by"));
        var refs = new ArrayList<Map<String,Object>>();
        // URL is syntax validated, not fetched or represented as third-party content authorization.
        if (link != null) refs.add(map("kind", "REFERENCE", "refUrl", link,
            "evidence", map("policy", "MANUAL_LINK_ONLY", "reviewedBy", Long.toString(actor.id()), "reviewedAt", iso(now))));
        if (attachment != null) refs.add(map("kind", "ATTACHMENT", "ossId", Long.toString(ossId), "title", attachment.name(),
            "evidence", map("policy", "OWNER_PRIVATE_OSS", "objectFingerprint", attachment.fingerprint(), "fileSize", attachment.size(),
                "reviewedBy", Long.toString(actor.id()), "reviewedAt", iso(now))));
        var md = metadata(m);
        md.put("authorizationStatus", "AUTHORIZED"); md.put("qualityStatus", "AVAILABLE"); md.put("validationState", "PASSED");
        var payload = map("schemaVersion", SCHEMA, "messageId", Long.toString(id), "versionNo", versionNo,
            "metadata", md, "detail", bodyView(d), "references", refs,
            "evaluation", map("score", md.get("authenticityScore"), "basis", md.get("authenticityBasis"), "method", md.get("authenticityMethod"),
                "reviewerId", md.get("authenticityReviewerId"), "reviewedAt", md.get("authenticityReviewedAt")),
            "origin", map("type", "MANUAL"), "classification", map("factOrOpinion", "MANUAL_EDITORIAL"),
            "publication", map("authorizedBy", Long.toString(actor.id()), "publishedAt", iso(now), "availableAt", iso(now)));
        // qpf.message.v1: sorted object keys, UTF-8 compact JSON, string dates at fixed milliseconds and UTC.
        String json = JsonUtils.toJsonString(payload), hash = hash(json);
        long versionId = snowflake.nextId(); long rowVersion = longValue(m, "row_version");
        changed(store.update("""
            INSERT INTO quantpf_research_message_version(pk_id,message_id,version_no,payload_schema_version,full_payload,content_hash,
               published_at,available_at,origin_type,validation_state,published_by,create_by,create_time,update_by,update_time,remark)
            VALUES (?,?,?,?,?,?,?,?, 'MANUAL','PASSED',?,?,?,?,?,?)
            """, versionId, id, versionNo, SCHEMA, json, hash, now, now, actor.id(), actor.id(), now, actor.id(), now, reason));
        int position = 0;
        for (var ref : refs) {
            changed(store.update("""
                INSERT INTO quantpf_research_message_ref(pk_id,message_version_id,ref_no,ref_kind,oss_id,ref_url,ref_title,evidence_snapshot,
                   create_by,create_time,update_by,update_time) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
                """, snowflake.nextId(), versionId, ++position, ref.get("kind"), "ATTACHMENT".equals(ref.get("kind")) ? ossId : null,
                ref.get("refUrl"), ref.get("title"), JsonUtils.toJsonString(ref.get("evidence")), actor.id(), now, actor.id(), now));
        }
        store.update("UPDATE quantpf_research_message_detail SET draft_refs_json=NULL,update_by=?,update_time=? WHERE message_pk_id=?", actor.id(), now, id);
        changed(store.update("""
            UPDATE quantpf_research_message SET status='PUBLISHED',published_version_no=?,row_version=row_version+1,
                authorization_status='AUTHORIZED',quality_status='AVAILABLE',validation_state='PASSED',update_by=?,update_time=?
            WHERE pk_id=? AND row_version=? AND del_flag=0 AND status='DRAFT'
            """, versionNo, actor.id(), now, id, rowVersion));
        audit(actor, id, "PUBLISH", now, map("contentVersion", versionNo, "versionId", Long.toString(versionId),
            "contentHash", hash, "rowVersion", Long.toString(rowVersion + 1), "reasonHash", hash(reason)));
        return new Receipt(Long.toString(id), Long.toString(rowVersion + 1), versionNo, versionNo);
    }

    @Transactional
    public Receipt withdraw(long id, Command command) {
        Actor actor = actor("withdraw");
        var m = lock(id, actor, command.expectedVersion());
        String reason = checkedReason(command);
        if (publicVersion(id) == null) throw conflict("当前没有可撤回的公开版本");
        LocalDateTime now = dbNow(); long rowVersion = longValue(m, "row_version");
        changed(store.update("""
            UPDATE quantpf_research_message SET status='WITHDRAWN',withdrawn_by=?,withdrawn_at=?,withdraw_reason=?,
                row_version=row_version+1,update_by=?,update_time=? WHERE pk_id=? AND row_version=? AND del_flag=0
            """, actor.id(), now, reason, actor.id(), now, id, rowVersion));
        audit(actor, id, "WITHDRAW", now, map("publishedVersionNo", integer(m, "published_version_no"),
            "rowVersion", Long.toString(rowVersion + 1), "reasonHash", hash(reason)));
        return receipt(m, rowVersion + 1);
    }

    @Transactional
    public Receipt delete(long id, Command command) {
        Actor actor = actor("delete");
        var m = lock(id, actor, command.expectedVersion());
        String reason = checkedReason(command);
        if ("PUBLISHED".equals(text(m, "status")) || publicVersion(id) != null) throw conflict("删除前需先撤回公开版本");
        LocalDateTime now = dbNow(); long rowVersion = longValue(m, "row_version");
        changed(store.update("""
            UPDATE quantpf_research_message SET del_flag=1,deleted_by=?,deleted_at=?,delete_reason=?,
                row_version=row_version+1,update_by=?,update_time=? WHERE pk_id=? AND row_version=? AND del_flag=0
            """, actor.id(), now, reason, actor.id(), now, id, rowVersion));
        audit(actor, id, "DELETE", now, map("rowVersion", Long.toString(rowVersion + 1), "reasonHash", hash(reason)));
        return receipt(m, rowVersion + 1);
    }

    @Transactional(readOnly = true)
    public org.dromara.common.core.domain.PageResult<Version> versions(long id, int page, int limit) {
        Actor actor = actor("view"); management(actor); scoped(id, actor, true, false);
        if (page < 1 || page > 10000 || limit < 1 || limit > 100) throw invalid("版本分页超出限制");
        var count = store.one("SELECT COUNT(*) AS total FROM quantpf_research_message_version WHERE message_id=?", id);
        List<Version> history = store.query("""
            SELECT pk_id,version_no,content_hash,published_at,available_at,published_by FROM quantpf_research_message_version
            WHERE message_id=? ORDER BY version_no DESC LIMIT ? OFFSET ?
            """, id, limit, (page - 1L) * limit).stream().map(v -> new Version(text(v,"pk_id"), intValue(v,"version_no"),
                text(v,"content_hash"), iso(v.get("published_at")), iso(v.get("available_at")), text(v,"published_by"))).toList();
        return org.dromara.common.core.domain.PageResult.build(history, longValue(count, "total"));
    }

    @Transactional(readOnly = true)
    public Map<String,Object> version(long id, int versionNo) {
        Actor actor = actor("view"); management(actor); scoped(id, actor, true, false);
        var v = store.one("""
            SELECT full_payload,content_hash,published_at,remark FROM quantpf_research_message_version WHERE message_id=? AND version_no=?
            """, id, versionNo);
        if (v == null) throw notFound();
        return frozenDetail(id, versionNo, v, null, true);
    }

    @Transactional(readOnly = true)
    public ResearchMessageOss.Attachment authorizeDownload(long id, int versionNo) {
        Actor actor = actor("view");
        var v = publicVersion(id);
        if (v == null || intValue(v, "version_no") != versionNo) throw notFound();
        var attachment = publishedAttachment(v);
        if (attachment == null) throw notFound();
        org.slf4j.LoggerFactory.getLogger(ResearchMessageService.class).info("event=message.attachment.authorized actorId={} messageId={} versionNo={}",
            actor.id(), id, versionNo);
        return attachment;
    }

    private Map<String,Object> publishedDetail(long id) {
        var v = publicVersion(id);
        if (v == null) throw notFound();
        int n = intValue(v, "version_no");
        var attachment = publishedAttachment(v);
        return frozenDetail(id, n, v, attachment == null ? null : API + "/" + id + "/versions/" + n + "/download", false);
    }

    private Map<String,Object> frozenDetail(long id, int n, Map<String,Object> v, String fileUrl, boolean history) {
        var payload = JsonUtils.getJsonMapper().readTree(text(v,"full_payload"));
        if (!SCHEMA.equals(payload.path("schemaVersion").asText())) throw conflict("此历史版本使用了当前客户端不支持的内容格式");
        var md = (tools.jackson.databind.node.ObjectNode) payload.path("metadata").deepCopy();
        if (!history) PUBLIC_PRIVATE_FIELDS.forEach(md::remove);
        var refs = payload.path("references");
        var references = new ArrayList<Map<String,Object>>();
        for (JsonNode r : refs) {
            if ("ATTACHMENT".equals(r.path("kind").asText())) {
                if (history || fileUrl != null) references.add(map("kind", "ATTACHMENT", "title", r.path("title").asText()));
            } else if (("REFERENCE".equals(r.path("kind").asText()) || "SOURCE".equals(r.path("kind").asText()))
                && r.hasNonNull("refUrl")) {
                String link;
                try { link = safeLink(r.path("refUrl").asText()); } catch (ServiceException e) { link = null; }
                if (link != null) references.add(map("kind", "REFERENCE", "refUrl", link,
                    "title", link.toLowerCase(java.util.Locale.ROOT).endsWith(".pdf") ? "公告原文（PDF）" : "官方原文"));
            }
        }
        return map("id", Long.toString(id), "status", "PUBLISHED", "metadata", md, "detail", payload.path("detail"),
            "references", references, "fileUrl", fileUrl, "contentVersion", n, "publishedVersionNo", n,
            "contentHash", text(v,"content_hash"), "publishedAt", iso(v.get("published_at")),
            "publishReason", history ? text(v, "remark") : null);
    }

    private ResearchMessageOss.Attachment publishedAttachment(Map<String,Object> version) {
        var rows = store.query("""
            SELECT r.oss_id, r.evidence_snapshot, m.create_by FROM quantpf_research_message_ref r
              JOIN quantpf_research_message_version v ON v.pk_id=r.message_version_id
              JOIN quantpf_research_message m ON m.pk_id=v.message_id
            WHERE r.message_version_id=? AND r.ref_kind='ATTACHMENT'
               AND CAST(r.oss_id AS CHAR)=JSON_UNQUOTE(JSON_EXTRACT(v.full_payload,'$.metadata.primaryOssId'))
            """, longValue(version,"pk_id"));
        if (rows.size() != 1 || rows.getFirst().get("create_by") == null) return null;
        var ref = rows.getFirst();
        var evidence = JsonUtils.getJsonMapper().readTree(text(ref,"evidence_snapshot"));
        if (!"OWNER_PRIVATE_OSS".equals(evidence.path("policy").asText())) return null;
        return oss.authorize(longValue(ref,"oss_id"), longValue(ref,"create_by"), evidence.path("objectFingerprint").asText());
    }

    private MapSqlParameterSource editParams(Draft d, long owner, long reviewer, LocalDateTime now) {
        String type = require(d.msgType(), Type.values());
        String sub = validate(d.subType(), SubType.values()); String event = validate(d.eventType(), Event.values());
        String region = Optional.ofNullable(validate(d.regionScope(), Region.values())).orElse("DOMESTIC");
        String country = clean(d.countryCode()); if (country != null) country = country.toUpperCase(Locale.ROOT);
        String admin = clean(d.adminRegionCode()), locality = clean(d.localityName());
        switch (region) {
            case "DOMESTIC" -> { if (country == null) country = "CN"; if (!"CN".equals(country) || admin != null || locality != null) throw invalid("国内范围仅允许中国，不填写省份或具体地点"); }
            case "INTERNATIONAL" -> { if (admin != null || locality != null) throw invalid("国际范围不填写行政区或地点；全球时国家留空"); }
            case "REGIONAL" -> { if (country == null || admin == null || locality != null) throw invalid("行政区范围需要国家和行政区，不填写具体地点"); }
            case "LOCAL" -> { if (country == null || locality == null) throw invalid("本地范围需要国家和具体地点"); }
            default -> throw invalid("未知地域范围");
        }
        if (country != null) reference.requireRegion(country, admin);
        String timezone = Optional.ofNullable(clean(d.displayTimezone())).orElse("Asia/Shanghai");
        if (!ZoneId.getAvailableZoneIds().contains(timezone)) throw invalid("显示时区必须使用有效的 IANA 时区");
        if (d.msgTime() == null || d.availableAt() == null || d.msgTime().isAfter(d.availableAt())) throw invalid("合法可得时间不得早于消息时间");
        Long attachment = nullableId(d.primaryOssId());
        if (attachment != null) oss.requireForPublication(attachment, owner);
        String url = safeLink(d.refUrl());
        BigDecimal score = parseAuthenticityScore(d.authenticityScore());
        String basis = clean(d.authenticityBasis()), method = clean(d.authenticityMethod());
        if (score == null ? basis != null || method != null : basis == null || method == null) {
            throw invalid("可信度评分、依据及方法/版本须一并填写或全部留空");
        }
        var refs = new ArrayList<Map<String,Object>>();
        if (url != null) refs.add(map("kind", "REFERENCE", "refUrl", url));
        if (attachment != null) refs.add(map("kind", "ATTACHMENT", "ossId", attachment.toString()));
        return new MapSqlParameterSource().addValue("msg_type", type).addValue("sub_type", sub).addValue("title", d.title().strip())
            .addValue("summary", clean(d.summary())).addValue("region_scope", region).addValue("country_code", country)
            .addValue("admin_region_code", admin).addValue("locality_name", locality).addValue("event_type", event)
            .addValue("msg_time", utc(d.msgTime())).addValue("available_at", utc(d.availableAt())).addValue("display_timezone", timezone)
            .addValue("ref_url", url).addValue("primary_oss_id", attachment).addValue("beneficiary_summary", clean(d.beneficiarySummary()))
            .addValue("loser_summary", clean(d.loserSummary())).addValue("content", d.content()).addValue("background", d.background())
            .addValue("authenticity_score", score).addValue("authenticity_basis", basis).addValue("authenticity_method", method)
            .addValue("authenticity_reviewer_id", score == null ? null : reviewer).addValue("authenticity_reviewed_at", score == null ? null : now)
            .addValue("influence", d.influence()).addValue("community_discussion", d.communityDiscussion())
            .addValue("draft_refs_json", JsonUtils.toJsonString(refs));
    }

    @Transactional
    public Receipt reviewAuthenticity(long id, AuthenticityReview command) {
        Actor actor = actor("edit");
        var message = lock(id, actor, command == null ? null : command.expectedVersion());
        checkedReason(new Command(command.expectedVersion(), command.reason(), false));
        String origin = text(message, "origin_type");
        String status = text(message, "status");
        // 评分是对“资料可信度”的评估，不改变不可变发布版本；允许已发布的人工/来源消息评分。
        if ("AI".equals(origin)) {
            throw new ServiceException("AI 草稿不允许自我评分：请由人工在来源消息上评估", 40311);
        }
        if ("WITHDRAWN".equals(status) || truth(message.get("del_flag"))) {
            throw conflict("已撤回或已删除的消息不可评分");
        }
        Long scoreOwner = numeric(message.get("authenticity_reviewer_id"));
        if (scoreOwner != null && !actor.global() && scoreOwner != actor.id()) throw new ServiceException("已有评分仅可由原评价人调整", 40311);
        BigDecimal value = parseAuthenticityScore(command.score());
        String basis = clean(command.basis()), method = clean(command.method());
        if (value == null || basis == null || method == null) throw invalid("可信度评分、原始来源/证据引用和方法/版本必须填写");
        LocalDateTime now = dbNow();
        long next = longValue(message, "row_version") + 1;
        int rows = store.update("""
            UPDATE quantpf_research_message SET authenticity_score=?,authenticity_basis=?,authenticity_method=?,authenticity_reviewer_id=?,
                authenticity_reviewed_at=?,row_version=?,update_by=?,update_time=?
            WHERE pk_id=? AND del_flag=0 AND status IN ('DRAFT','PUBLISHED') AND row_version=?
            """, value, basis, method, actor.id(), now, next, actor.id(), now, id, next - 1);
        changed(rows);
        audit(actor, id, "AUTHENTICITY_REVIEW", now, map("rowVersion", Long.toString(next), "score", value.toPlainString(),
            "method", method, "basisHash", hash(basis)));
        org.slf4j.LoggerFactory.getLogger(ResearchMessageService.class).info(
            "event=message.authenticity.review messageId={} actorId={} rowVersion={} score={} method={} basisHash={}",
            id, actor.id(), next, value.toPlainString(), method, hash(basis));
        return new Receipt(Long.toString(id), Long.toString(next), intValue(message, "content_version"), integer(message, "published_version_no"));
    }

    public void authorizeMessageReferenceUse(String messageId, int version, long taskId) {
        long target = parseId(messageId, false);
        Map<String,Object> published = store.one("SELECT v.full_payload,m.del_flag FROM quantpf_research_message m " +
            "JOIN quantpf_research_message_version v ON v.message_id=m.pk_id AND v.version_no=? WHERE m.pk_id=?", version, target);
        if (published == null || truth(published.get("del_flag"))) throw notFound();
        var root = JsonUtils.getJsonMapper().readTree(text(published, "full_payload"));
        var md = root.path("metadata");
        if (!"MANUAL".equals(md.path("originType").asText()) || !"AUTHORIZED".equals(md.path("authorizationStatus").asText())
            || !"PASSED".equals(md.path("validationState").asText())) throw new ServiceException("消息来源授权尚不支持外部模型研究", 40311);
        boolean owner = false;
        Long messageOwner = numeric(store.one("SELECT create_by FROM quantpf_research_message WHERE pk_id=?", target).get("create_by"));
        var authorizations = store.query("""
            SELECT reviewed_by,allowed_uses,expires_at,authorization_status FROM quantpf_research_message_external_authorization
            WHERE message_id=? AND version_no=? AND task_id=? AND model_provider=?
              AND authorization_status='AUTHORIZED' AND expires_at>UTC_TIMESTAMP(3)
            """, target, version, taskId, "dify");
        for (Map<String,Object> grant : authorizations) {
            if (Objects.equals(numeric(grant.get("reviewed_by")), messageOwner)
                && "MODEL_RESEARCH".equals(text(grant,"allowed_uses"))) { owner=true; break; }
        }
        if (!owner) throw new ServiceException("消息作者尚未为该任务授权向 Dify 外发此版本", 40311);
    }

    static BigDecimal parseAuthenticityScore(String raw) {
        String value = clean(raw);
        if (value == null) return null;
        if (!value.matches("(?:100|[1-9]?[0-9])(?:\\.[0-9]{1,2})?")) throw invalid("可信度评分须为 0 至 100，最多两位小数");
        BigDecimal score = new BigDecimal(value);
        if (score.compareTo(BigDecimal.valueOf(100)) > 0) throw invalid("可信度评分不能超过 100");
        return score.setScale(2);
    }

    private Map<String,Object> lock(long id, Actor actor, String expected) {
        long row = parseId(expected, true); var m = scoped(id, actor, false, true);
        if (row != longValue(m,"row_version")) throw conflict("消息已被他人修改，请刷新后重试");
        body(id); // A missing current detail is inconsistent; never publish or edit a partial aggregate.
        return m;
    }

    private Map<String,Object> scoped(long id, Actor actor, boolean includeDeleted, boolean lock) {
        var m = store.one("SELECT m.* FROM quantpf_research_message m WHERE m.pk_id=?" + (includeDeleted ? "" : " AND m.del_flag=0")
            + (lock ? " FOR UPDATE" : ""), id);
        if (m == null || (!actor.global() && !Objects.equals(numeric(m.get("create_by")), actor.id()))) throw notFound();
        return m;
    }

    private Map<String,Object> body(long id) {
        var d = store.one("SELECT content,background,influence,community_discussion,draft_refs_json FROM quantpf_research_message_detail WHERE message_pk_id=?", id);
        if (d == null) throw conflict("消息工作正文缺失，无法安全读取或修改");
        return d;
    }

    private Map<String,Object> publicVersion(long id) {
        // 来源公告与人工消息共用同一详情读取；来源是否可见由 display 开关 + 策略决定。
        String from = sourceDisplayReadable() ? PUBLIC_WITH_SOURCE_FROM : PUBLIC_FROM;
        return store.one("SELECT v.pk_id,v.version_no,v.full_payload,v.published_at,v.content_hash" + from + " AND m.pk_id=?", id);
    }

    private static boolean editable(Map<String,Object> m) {
        return "MANUAL".equals(text(m,"origin_type")) && m.get("source_id") == null && m.get("raw_snapshot_id") == null && m.get("source_url") == null
            && m.get("create_by") != null;
    }
    private static void requireEditable(Map<String,Object> m) {
        if (!editable(m)) throw new ServiceException("当前仅支持人工自有消息的修订及发布", 40311);
    }
    private static String checkedReason(Command c) {
        String reason = clean(c.reason()); if (reason == null) throw invalid("请填写操作理由"); return reason;
    }
    private static Actor actor(String permission) {
        StpUtil.checkPermission(PREFIX + permission);
        LoginUser user = LoginHelper.getLoginUser();
        if (user == null || user.getUserId() == null || !UserType.SYS_USER.getUserType().equals(user.getUserType())) {
            throw new ServiceException("请使用已登录的系统人员账号操作", 40311);
        }
        return new Actor(user.getUserId(), LoginHelper.isSuperAdmin(user.getUserId()));
    }
    private static void management(Actor actor) {
        if (!actor.global() && List.of("create","edit","publish","withdraw","delete").stream().noneMatch(p -> StpUtil.hasPermission(PREFIX + p))) {
            throw new ServiceException("无权访问消息管理视图", 40311);
        }
    }
    private record Actor(long id, boolean global) {}
    private void audit(Actor actor, long id, String action, LocalDateTime now, Map<String,Object> detail) {
        changed(store.update("""
            INSERT INTO quantpf_audit_record(actor_id,action,aggregate_type,aggregate_id,result,detail,occurred_at)
            VALUES(?,?,'RESEARCH_MESSAGE',?,'SUCCESS',?,?)
            """, Long.toString(actor.id()), "RESEARCH_MESSAGE_" + action, Long.toString(id), JsonUtils.toJsonString(detail), now));
    }

    private Row row(Map<String,Object> v) {
        return new Row(text(v,"pk_id"), text(v,"msg_code"), text(v,"msg_type"), text(v,"sub_type"), text(v,"title"), text(v,"summary"),
            text(v,"region_scope"), text(v,"event_type"), iso(v.get("msg_time")), text(v,"display_timezone"), text(v,"source_id"), text(v,"origin_type"),
            text(v,"status"), text(v,"row_version"), intValue(v,"content_version"), integer(v,"published_version_no"), truth(v.get("publicly_visible")), truth(v.get("editable")),
            text(v,"authenticity_score"), v.get("authenticity_reviewed_at") == null ? null : iso(local(v.get("authenticity_reviewed_at"))));
    }
    private static boolean truth(Object x) { return Boolean.TRUE.equals(x) || (x instanceof Number n && n.intValue() != 0); }
    private static Receipt receipt(Map<String,Object> m, long row) {
        return new Receipt(text(m,"pk_id"), Long.toString(row), intValue(m,"content_version"), integer(m,"published_version_no"));
    }
    private static Map<String,Object> metadata(Map<String,Object> m) {
        var result = new TreeMap<String,Object>();
        for (String k : METADATA_FIELDS) {
            Object val = m.get(k);
            if (val != null && (k.endsWith("_time") || k.endsWith("_at"))) val = iso(val);
            if (val != null && k.endsWith("_id")) val = val.toString();
            if ("authenticity_score".equals(k) && val instanceof BigDecimal score) val = score.setScale(2).toPlainString();
            result.put(camel(k), val);
        }
        return result;
    }
    private static Map<String,Object> bodyView(Map<String,Object> d) {
        var result = new TreeMap<String,Object>(); BODY_FIELDS.forEach(k -> result.put(camel(k), d.get(k))); return result;
    }
    private static List<Map<String,Object>> draftReferences(Map<String,Object> m, Map<String,Object> d) {
        var result = new ArrayList<Map<String,Object>>();
        if (m.get("ref_url") != null) result.add(map("kind", "REFERENCE", "refUrl", m.get("ref_url")));
        if (m.get("primary_oss_id") != null) result.add(map("kind", "ATTACHMENT", "title", "已关联附件"));
        return result;
    }
    private static String camel(String k) {
        var parts = k.split("_"); var out = new StringBuilder(parts[0]);
        for (int i = 1; i < parts.length; ++i) out.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
        return out.toString();
    }
    private LocalDateTime dbNow() { return local(Objects.requireNonNull(store.one("SELECT UTC_TIMESTAMP(3) AS current_utc")).get("current_utc")); }
    private static LocalDateTime utc(Instant instant) {
        var t = LocalDateTime.ofInstant(instant.truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
        if (t.getYear() < 1000 || t.getYear() > 9999) throw invalid("时间超出支持范围"); return t;
    }
    private static LocalDateTime local(Object value) {
        if (value instanceof LocalDateTime t) return t;
        if (value instanceof Timestamp t) return t.toLocalDateTime();
        return LocalDateTime.parse(value.toString().replace(' ', 'T'));
    }
    private static final DateTimeFormatter FIXED_ISO = new java.time.format.DateTimeFormatterBuilder().appendInstant(3).toFormatter(Locale.ROOT);
    private static String iso(Instant value) { return FIXED_ISO.format(value); }
    private static String iso(Object value) {
        if (value instanceof String s && s.endsWith("Z")) return s;
        return value == null ? null : iso(local(value).toInstant(ZoneOffset.UTC));
    }
    private static Instant parseInstant(String raw) {
        String input = clean(raw); if (input == null) return null;
        try { Instant i = Instant.parse(input); utc(i); return i; } catch (java.time.DateTimeException e) { throw invalid("时间筛选须包含时区（UTC 或偏移量）"); }
    }
    private static String field(boolean work, String json, String col) { return work ? "m." + col : jsonField(json); }
    private static void exact(StringBuilder sql, MapSqlParameterSource args, String expression, String key, Object value) {
        if (value != null) { sql.append(" AND ").append(expression).append("=:").append(key).append(' '); args.addValue(key, value); }
    }
    private static String validate(String value, QuantDictEnum[] options) {
        String clean = clean(value); if (clean == null) return null;
        if (Arrays.stream(options).noneMatch(option -> option.value().equals(clean))) throw new ServiceException("未知的消息枚举值", 40011);
        return clean;
    }
    private static String require(String raw, QuantDictEnum[] options) {
        String value = validate(raw, options); if (value == null) throw invalid("请选择消息类型"); return value;
    }
    private static String safeLink(String raw) {
        String value = clean(raw); if (value == null) return null;
        try {
            var uri = URI.create(value);
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null && uri.getHost().contains(".")
                && uri.getUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                && (uri.getPort() == -1 || uri.getPort() == 443) && !uri.getHost().matches("[0-9.]+")) return uri.toASCIIString().length() <= 2048 ? value : tooLongLink();
        } catch (IllegalArgumentException ignored) { /* malformed URL */ }
        throw invalid("参考链接须为不含查询、凭据或片段的 HTTPS URL");
    }
    private static String tooLongLink() { throw invalid("参考链接过长"); }
    static long parseId(String raw, boolean zero) {
        if (raw == null || !raw.matches(zero ? "0|[1-9][0-9]{0,18}" : "[1-9][0-9]{0,18}")) throw invalid("ID 或版本令牌格式无效");
        try { return Long.parseLong(raw); } catch (NumberFormatException e) { throw invalid("ID 或版本令牌超出范围"); }
    }
    private static Long nullableId(String s) { return clean(s) == null ? null : parseId(s.strip(), false); }
    private static Long numeric(Object v) { return v == null ? null : ((Number) v).longValue(); }
    private static String text(Map<String,Object> m, String key) { return Objects.toString(m.get(key), null); }
    private static int intValue(Map<String,Object> m, String key) { return ((Number)m.get(key)).intValue(); }
    private static Integer integer(Map<String,Object> m, String key) { return m.get(key) == null ? null : intValue(m,key); }
    private static long longValue(Map<String,Object> m, String key) { return ((Number)m.get(key)).longValue(); }
    private static String clean(String value) { return value == null || value.isBlank() ? null : value.strip(); }
    private static Map<String,Object> map(Object... vals) {
        Map<String,Object> result = new TreeMap<>(); for (int i=0; i<vals.length; i+=2) result.put((String) vals[i], vals[i+1]); return result;
    }
    static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable",e); }
    }
    private static void changed(int rows) { if (rows != 1) throw conflict("消息数据已变更，请刷新后重试"); }
    private static ServiceException invalid(String message) { return new ServiceException(message, 40010); }
    private static ServiceException conflict(String message) { return new ServiceException(message, 40910); }
    static ServiceException notFound() { return new ServiceException("消息或版本不存在，或者当前无访问权限", 40410); }
}
