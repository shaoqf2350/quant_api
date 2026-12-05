package com.quantpf.research.data.provider;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** D25 reference.trading-constraints table-template provider (design 5.6.6): config only, no SQL. */
@Component
public class ReferenceTradingConstraintsProvider extends AbstractTableDatasetProvider {

    /** Empty constructor for reflection-based tests. */
    public ReferenceTradingConstraintsProvider() {
        super(null, 5);
    }

    @Autowired
    public ReferenceTradingConstraintsProvider(JdbcTemplate jdbc,
            @Value("${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        super(jdbc, windowDays);
        verifyColumns();
    }

    @Override
    protected String dataset() {
        return "reference.trading-constraints";
    }

    @Override
    protected String datasetRefCode() {
        return "D25";
    }

    @Override
    protected String table() {
        return "quantpf_reference_contract_spec";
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
        return Density.SNAPSHOT;
    }

    @Override
    protected List<String> requiredColumns() {
        return List.of("contract_code");
    }
}
