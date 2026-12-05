package com.quantpf.research.data.provider;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** D18 futures.supply-demand table-template provider (design 5.6.6): config only, no SQL. */
@Component
public class FuturesSupplyDemandProvider extends AbstractTableDatasetProvider {

    /** Empty constructor for reflection-based tests. */
    public FuturesSupplyDemandProvider() {
        super(null, 5);
    }

    @Autowired
    public FuturesSupplyDemandProvider(JdbcTemplate jdbc,
            @Value("${quantpf.research.data.collector.backfill-days:5}") int windowDays) {
        super(jdbc, windowDays);
        verifyColumns();
    }

    @Override
    protected String dataset() {
        return "futures.supply-demand";
    }

    @Override
    protected String datasetRefCode() {
        return "D18";
    }

    @Override
    protected String table() {
        return "quantpf_futures_supply_demand";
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
        return Density.DENSE;
    }

    @Override
    protected List<String> requiredColumns() {
        return List.of("trade_date", "contract_code");
    }
}
