package com.quantpf.research.data.provider;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** D12 fundamentals.profile table-template provider (design 5.6.6): config only, no SQL. */
@Component
public class FundamentalsProfileProvider extends AbstractTableDatasetProvider {

    /** Empty constructor for reflection-based tests. */
    public FundamentalsProfileProvider() {
        super(null, 5);
    }

    @Autowired
    public FundamentalsProfileProvider(JdbcTemplate jdbc,
            @Value("${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        super(jdbc, windowDays);
    }

    @Override
    protected String dataset() {
        return "fundamentals.profile";
    }

    @Override
    protected String datasetRefCode() {
        return "D12";
    }

    @Override
    protected String table() {
        return "quantpf_instrument";
    }

    @Override
    protected String auditTimeCol() {
        return "created_at";
    }

    @Override
    protected boolean hasAvailableAt() {
        return false;
    }

    @Override
    protected boolean instrumentScoped() {
        return true;
    }

    @Override
    protected List<String> requiredColumns() {
        return List.of("instrument_name");
    }
}
