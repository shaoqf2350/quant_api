package com.quantpf.research.data.provider;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** D23 industry.indicators table-template provider (design 5.6.6): config only, no SQL. */
@Component
public class IndustryIndicatorsProvider extends AbstractTableDatasetProvider {

    /** Empty constructor for reflection-based tests. */
    public IndustryIndicatorsProvider() {
        super(null, 5);
    }

    @Autowired
    public IndustryIndicatorsProvider(JdbcTemplate jdbc,
            @Value("${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        super(jdbc, windowDays);
        verifyColumns();
    }

    @Override
    protected String dataset() {
        return "industry.indicators";
    }

    @Override
    protected String datasetRefCode() {
        return "D23";
    }

    @Override
    protected String table() {
        return "quantpf_industry_indicator";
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
        return false;
    }

    @Override
    protected Density density() {
        return Density.DENSE;
    }

    @Override
    protected List<String> requiredColumns() {
        return List.of("industry_code", "indicator_code");
    }
}
