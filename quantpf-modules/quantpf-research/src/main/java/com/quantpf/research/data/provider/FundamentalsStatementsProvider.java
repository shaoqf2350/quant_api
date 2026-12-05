package com.quantpf.research.data.provider;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** D13 fundamentals.statements table-template provider (design 5.6.6): config only, no SQL. */
@Component
public class FundamentalsStatementsProvider extends AbstractTableDatasetProvider {

    /** Empty constructor for reflection-based tests. */
    public FundamentalsStatementsProvider() {
        super(null, 5);
    }

    @Autowired
    public FundamentalsStatementsProvider(JdbcTemplate jdbc,
            @Value("${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        super(jdbc, windowDays);
        verifyColumns();
    }

    @Override
    protected String dataset() {
        return "fundamentals.statements";
    }

    @Override
    protected String datasetRefCode() {
        return "D13";
    }

    @Override
    protected String table() {
        return "quantpf_financial_statement";
    }

    @Override
    protected String auditTimeCol() {
        return "created_at";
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
        return List.of("report_period", "statement_type");
    }
}
