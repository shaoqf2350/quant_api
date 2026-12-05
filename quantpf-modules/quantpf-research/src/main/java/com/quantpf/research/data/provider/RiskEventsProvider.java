package com.quantpf.research.data.provider;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** D22 risk.events table-template provider (design 5.6.6): config only, no SQL. */
@Component
public class RiskEventsProvider extends AbstractTableDatasetProvider {

    /** Empty constructor for reflection-based tests. */
    public RiskEventsProvider() {
        super(null, 5);
    }

    @Autowired
    public RiskEventsProvider(JdbcTemplate jdbc,
            @Value("${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        super(jdbc, windowDays);
        verifyColumns();
    }

    @Override
    protected String dataset() {
        return "risk.events";
    }

    @Override
    protected String datasetRefCode() {
        return "D22";
    }

    @Override
    protected String table() {
        return "quantpf_governance_event";
    }

    @Override
    protected String auditTimeCol() {
        return "create_time";
    }

    @Override
    protected boolean hasAvailableAt() {
        return true;
    }

    @Override
    protected boolean instrumentScoped() {
        return true;
    }

    @Override
    protected Density density() {
        return Density.SPARSE;
    }

    @Override
    protected List<String> requiredColumns() {
        return List.of("event_type", "event_date");
    }
}
