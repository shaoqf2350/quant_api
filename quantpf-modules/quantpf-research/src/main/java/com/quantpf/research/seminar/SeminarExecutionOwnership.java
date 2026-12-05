package com.quantpf.research.seminar;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** A technical task linked to a seminar belongs exclusively to the async route, never the legacy worker. */
@Component
public class SeminarExecutionOwnership {
    public static final String NOT_SEMINAR = "NOT EXISTS (SELECT 1 FROM quantpf_research_seminar_execution s "
        + "WHERE s.research_task_id=quantpf_research_task.pk_id AND s.executor_mode='SEMINAR_ASYNC')";
    private final JdbcTemplate jdbc;
    public SeminarExecutionOwnership(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public boolean bound(long researchTaskId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM quantpf_research_seminar_execution WHERE research_task_id=? AND executor_mode='SEMINAR_ASYNC')
            """, Boolean.class, researchTaskId));
    }
}
