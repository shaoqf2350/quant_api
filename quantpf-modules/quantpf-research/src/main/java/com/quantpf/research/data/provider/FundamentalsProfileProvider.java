package com.quantpf.research.data.provider;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ReadinessProbe;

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
        verifyColumns();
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
    protected Density density() {
        return Density.SNAPSHOT;
    }

    @Override
    public ProviderSlice load(com.quantpf.research.data.spi.AgentDataRequest request) {
        // §5.6.7 ③：profile 未接入前，load 与 probe 同结论（禁 data=[] 表达"不可用"）
        throw new com.quantpf.research.data.spi.DatasetNotReadyException(dataset(),
            "profile 未接入：quantpf_instrument 缺 industry_code/market_cap，listed_date 全 NULL");
    }

    @Override
    protected List<String> deferredColumns() {
        // profile 落地前这些列本就不存在；一旦缺其它列仍 fail-fast
        return List.of("industry_code", "market_cap");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        return ReadinessProbe.notReady(
            "profile 未接入：quantpf_instrument 缺 industry_code/market_cap，listed_date 全 NULL");
    }

    @Override
    protected List<String> requiredColumns() {
        return List.of("instrument_code", "instrument_name", "asset_class", "listed_date", "industry_code");
    }
}
