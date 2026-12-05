package com.quantpf.research.seminar;

import com.quantpf.domain.research.message.ResearchMessageModels.MessageRef;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** Read-only author/consent checks for an exact immutable publication; never creates consent. */
public final class ResearchMessageServiceReferenceAdapter {
    private final JdbcTemplate jdbc;
    private final JsonMapper json = JsonMapper.builder().enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    public ResearchMessageServiceReferenceAdapter(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void requireAuthorized(MessageRef reference, List<String> markets, LocalDateTime asOf, long task, long actor) {
        if (!markets.equals(List.of("CN_STOCK"))) throw denied("仅 A 股范围可选研究消息");
        long messageId;
        try { messageId = Long.parseLong(reference.messageId()); } catch (NumberFormatException ex) { throw denied("消息 ID 无效"); }
        var rows = jdbc.query("""
            SELECT m.create_by,m.del_flag,m.status,v.full_payload,v.available_at,v.published_at,v.content_hash,v.validation_state,
                   d.authenticity_score,d.authenticity_method,d.authenticity_reviewed_at
            FROM quantpf_research_message m JOIN quantpf_research_message_version v ON v.message_id=m.pk_id AND v.version_no=?
            JOIN quantpf_research_message_detail d ON d.message_pk_id=m.pk_id
            WHERE m.pk_id=?
            """, (r,n)-> new Row(r.getLong(1),r.getBoolean(2),r.getString(3),r.getString(4),r.getObject(5,LocalDateTime.class),
                r.getObject(6,LocalDateTime.class),r.getString(7),r.getString(8),r.getObject(9,java.math.BigDecimal.class),r.getString(10),r.getObject(11,LocalDateTime.class)),
            reference.versionNo(),messageId);
        if(rows.size()!=1) throw denied("消息发布版本不存在");
        Row row=rows.getFirst();
        if(row.deleted()||!"PUBLISHED".equals(row.status())||!"PASSED".equals(row.validation())||row.available()==null||row.available().isAfter(asOf)
            ||row.published()==null||row.published().isAfter(asOf)) throw denied("该版本未在研究时点有效发布");
        try {
            var payload=json.readTree(row.payload());
            if(!"MANUAL".equals(payload.path("origin").path("type").asText())
                || !"AUTHORIZED".equals(payload.path("metadata").path("authorizationStatus").asText())
                || !"MANUAL_EDITORIAL".equals(payload.path("classification").path("factOrOpinion").asText())
                || row.score()==null||row.method()==null||row.reviewed()==null||row.reviewed().isAfter(asOf)
                || row.score().signum()<0||row.score().compareTo(java.math.BigDecimal.valueOf(100))>0) throw denied("消息缺少作者完成的正式来源事实/真实性评分");
        } catch(ServiceException ex) { throw ex; }
        catch(Exception ex) { throw denied("发布版本 Schema 无效"); }
        int inserted=jdbc.update("""
            INSERT INTO quantpf_research_message_external_authorization(pk_id,message_id,version_no,task_id,model_provider,allowed_uses,
                authorization_status,reviewed_by,reviewed_at,expires_at,create_by)
            SELECT ?,?,?,?,?, 'MODEL_RESEARCH','PENDING',NULL,NULL,?,? FROM DUAL
            WHERE NOT EXISTS (SELECT 1 FROM quantpf_research_message_external_authorization WHERE message_id=? AND version_no=? AND task_id=?
                AND model_provider='dify' AND authorization_status IN ('PENDING','AUTHORIZED') AND expires_at>UTC_TIMESTAMP(3))
            """,cn.hutool.core.util.IdUtil.getSnowflakeNextId(),messageId,reference.versionNo(),task,"dify",
            asOf.plusHours(1),actor,messageId,reference.versionNo(),task);
        if(inserted!=1) throw denied("本任务消息版本已存在待审或有效授权记录");
        jdbc.update("""
            INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,occurred_at)
            VALUES (?,?, 'seminar.message-consent.request','SEMINAR_TASK',?,'PENDING',JSON_OBJECT('messageId',?,'version',?,'provider','dify'),UTC_TIMESTAMP(6))
            """,Long.toString(cn.hutool.core.util.IdUtil.getSnowflakeNextId()),Long.toString(actor),Long.toString(task),Long.toString(messageId),reference.versionNo());
        throw denied("已向消息作者提出 Dify 外发授权请求；作者/有权审核人完成授权后，需重新准备快照");
    }

    private static ServiceException denied(String reason) { return new ServiceException(reason,40311); }
    private record Row(long owner,boolean deleted,String status,String payload,LocalDateTime available,LocalDateTime published,
                       String hash,String validation,java.math.BigDecimal score,String method,LocalDateTime reviewed) {}
}
