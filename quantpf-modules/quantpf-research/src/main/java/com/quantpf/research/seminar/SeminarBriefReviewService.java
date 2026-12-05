package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import org.dromara.common.satoken.utils.LoginHelper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static com.quantpf.research.seminar.SeminarErrors.*;
import static com.quantpf.research.seminar.SeminarInputPolicy.id;
import static com.quantpf.research.seminar.SeminarInputPolicy.text;

/** Human editorial decision on an immutable brief. Never publishes a message or upgrades it to a fact. */
@Service
public class SeminarBriefReviewService {
    private final JdbcTemplate jdbc;
    private final Snowflake ids;

    public SeminarBriefReviewService(JdbcTemplate jdbc, Snowflake ids) { this.jdbc = jdbc; this.ids = ids; }

    @Transactional
    public void review(String artifactId, SeminarModels.ArtifactReview request) {
        var user = LoginHelper.getLoginUser();
        if (user == null || user.getUserId() == null) throw notFound();
        long artifact = id(artifactId), actor = user.getUserId();
        if (request == null) throw invalid("body");
        String decision = switch (text(request.decision(), 16, true, "decision")) {
            case "APPROVE" -> "APPROVED";
            case "REJECT" -> "REJECTED";
            default -> throw unknownEnum("decision");
        };
        String reason = text(request.reason(), 1000, true, "reason");
        var scopes = jdbc.queryForList("""
            SELECT a.task_id FROM quantpf_research_seminar_artifact a JOIN quantpf_research_seminar_task t ON t.pk_id=a.task_id
            WHERE a.pk_id=? AND a.kind='BRIEF' AND a.state='AVAILABLE' AND a.validation_state='PASSED'
              AND t.del_flag=0 AND t.owner_id=? AND t.data_scope='PRIVATE' AND t.team_scope_id IS NULL AND t.dept_scope_id IS NULL
              AND (t.outcome IS NULL OR t.outcome NOT IN ('CANCELLED','EXPIRED'))
            FOR UPDATE
            """, Long.class, artifact, actor);
        if (scopes.size() != 1) throw notFound();
        int changed = jdbc.update("""
            UPDATE quantpf_research_seminar_artifact SET human_review_state=?,update_by=?,update_time=UTC_TIMESTAMP(3)
            WHERE pk_id=? AND human_review_state='PENDING'
            """, decision, actor, artifact);
        if (changed != 1) throw conflict();
        jdbc.update("""
            INSERT INTO quantpf_audit_record(request_id,actor_id,action,aggregate_type,aggregate_id,result,detail,occurred_at)
            VALUES (?,?,'seminar.brief.review','SEMINAR_ARTIFACT',?,'SUCCESS',JSON_OBJECT('taskId',?,'decision',?,'reason',?),UTC_TIMESTAMP(6))
            """, Long.toString(ids.nextId()), Long.toString(actor), artifactId, scopes.getFirst().toString(), decision, reason);
    }
}
