package com.quantpf.research.seminar;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.reference.ResearchReferenceService;
import com.quantpf.research.ta.SeminarTaBatchService;
import org.dromara.common.satoken.utils.LoginHelper;
import org.dromara.system.api.model.LoginUser;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.quantpf.research.seminar.SeminarModels.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SeminarEvidenceTest {
    private final SeminarFactorEvaluator evaluator = new SeminarFactorEvaluator();
    private final Filters filters = new Filters("AND", List.of(new Condition(SeminarFactorEvaluator.VOLUME_PERCENTILE, "BETWEEN",
        List.of(new BigDecimal("0.75"), BigDecimal.ONE), "DAY", SeminarFactorEvaluator.VERSION)));

    @Test
    void evaluatesExactDecimalsAndDoesNotTreatMissingAsZero() {
        evaluator.validate(filters);
        assertEquals(SeminarFactorEvaluator.Result.PASS, evaluator.evaluate(filters, new BigDecimal("0.75000000")));
        assertEquals(SeminarFactorEvaluator.Result.REJECT, evaluator.evaluate(filters, new BigDecimal("0.74999999")));
        assertEquals(SeminarFactorEvaluator.Result.DEFER, evaluator.evaluate(filters, null));
        assertFalse(new SeminarLocalMarketData(mock(JdbcTemplate.class), 0).supports("CN_STOCK", "STOCK", "SCREEN"));
        assertFalse(new SeminarLocalMarketData(mock(JdbcTemplate.class), 42).supports("CN_STOCK", "STOCK", "EXTERNAL_RESEARCH"));
    }

    @Test
    void isolatedSqlBuildsSnapshotFromActualStoredFeatureWithoutOpeningWhitelist() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        org.junit.jupiter.api.Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        assertEquals("jdbc:mysql://127.0.0.1:33317/qpf_accept_20261126?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC", url);
        var ds = new DriverManagerDataSource(url, "root", "");
        var jdbc = new JdbcTemplate(ds);
        assertTrue(jdbc.queryForObject("SELECT @@datadir", String.class).contains("quantpf-isolated-8030-20261126"));
        var tm = new DataSourceTransactionManager(ds);
        // Keep every fixture and application mutation in the same rollback-only transaction.
        var fixture = new TransactionTemplate(tm);
        var mockGate = mock(ResearchReferenceService.class);
        var ids = new Snowflake(24, 19);
        long instrument = ids.nextId(), source = ids.nextId(), iface = ids.nextId(), field = ids.nextId(), raw = ids.nextId();
        long calendar = ids.nextId(), readiness = ids.nextId(), point = ids.nextId(), feature = ids.nextId();
        var provider = new SeminarLocalMarketData(jdbc, iface);
        var service = new SeminarTaskService(jdbc, ids, mockGate, tm, provider, evaluator, mock(SeminarDispatchQueue.class), mock(SeminarTaBatchService.class));
        var account = new LoginUser(); account.setUserId(7L);
        try (var login = mockStatic(LoginHelper.class)) {
            login.when(LoginHelper::getLoginUser).thenReturn(account);
            fixture.executeWithoutResult(status -> {
                status.setRollbackOnly();
                var today = jdbc.queryForObject("SELECT DATE(DATE_ADD(UTC_TIMESTAMP(), INTERVAL 8 HOUR))", LocalDate.class);
                var day = today.minusDays(1);
                var known = day.atTime(9, 0);
                String listed = "688999";
                jdbc.update("INSERT INTO quantpf_instrument(pk_id,instrument_code,product_type,exchange_code,instrument_name,created_at) VALUES(?,?,'STOCK','SSE','Sandbox factor fixture',?)", instrument, listed, known);
                jdbc.update("INSERT INTO quantpf_data_source(pk_id,source_code,source_name,status) VALUES(?,?,'Sandbox fixture','ACTIVE')", source, "SANDBOX_"+source);
                jdbc.update("INSERT INTO quantpf_data_source_interface(pk_id,source_id,endpoint_name,authorization_status,create_time) VALUES(?,?,'authorized_feature','CONFIRMED',?)", iface, source, known);
                jdbc.update("INSERT INTO quantpf_data_source_field(pk_id,interface_id,field_name,internal_name,usage_scope,create_time) VALUES(?,?,'volume_percentile','volume_percentile','SCREENING_ALLOWED,RESEARCH_ALLOWED',?)", field, iface, known);
                jdbc.update("INSERT INTO quantpf_data_raw_snapshot(pk_id,snapshot_id,source_id,available_at,content_hash,authorization_status,idempotency_key) VALUES(?,?,?,?,?,'CONFIRMED',?)", raw, "SANDBOX_"+raw, source, known, "a".repeat(64), "SANDBOX_"+raw);
                jdbc.update("INSERT INTO quantpf_calendar_def(pk_id,calendar_code,market_type,timezone) VALUES(?,?,'STOCK','Asia/Shanghai')", calendar, "SANDBOX_"+calendar);
                jdbc.update("INSERT INTO quantpf_instrument_calendar_binding(pk_id,instrument_id,calendar_id,create_time) VALUES(?,?,?,?)", ids.nextId(), instrument, calendar, known);
                jdbc.update("INSERT INTO quantpf_calendar_day(pk_id,calendar_id,market_local_date,is_open,day_status,quality_status,create_time) VALUES(?,?,?,1,'OPEN','AVAILABLE',?)", ids.nextId(), calendar, day, known);
                jdbc.update("INSERT INTO quantpf_calendar_session(pk_id,calendar_id,session_type,sequence_no,start_local_time,end_local_time,create_time) VALUES(?,?,'REGULAR',1,'09:30:00','15:00:00',?)", ids.nextId(), calendar, known);
                jdbc.update("INSERT INTO quantpf_market_data_readiness(pk_id,calendar_id,market_local_date,received_flag,validated_flag,last_valid_snapshot_id,create_time,update_time) VALUES(?,?,?,1,1,?,?,?)", readiness, calendar, day, raw, known, known);
                jdbc.update("INSERT INTO quantpf_data_point_in_time(pk_id,subject_type,subject_id,snapshot_version,decision_time,visible_at,create_time) VALUES(?,'MARKET_DATA',?,'fixture-v1',?,?,?)", point, instrument, known, known, known);
                jdbc.update("INSERT INTO quantpf_quant_feature_snapshot(pk_id,instrument_id,market_local_date,timeframe,feature_definition_version,source_snapshot_id,source_interface_id,point_in_time_id,volume_percentile,create_time) VALUES(?,?,?,'DAY',?,?,?,?,?,?)", feature, instrument, day, SeminarFactorEvaluator.VERSION, raw, iface, point, new BigDecimal("0.82"), known);
                var input = new Input("qpf.seminar-input.v1", List.of("CN_STOCK"), "SCREENING", List.of("SSE:"+listed), filters, null, null,
                    "Isolated integration test", "MEDIUM", "stock-research-v1", null);
                var draft = new Draft("Sandbox snapshot", input, null);
                assertEquals("PASS", service.previewScreening(draft).getFirst().result());
                long auditBefore = jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_research_market_capability WHERE enabled=1", Long.class);
                var newlyCreated = service.create(draft);
                var ready = service.prepare(newlyCreated.summary().id(), new Command(0L, "Sandbox"));
                assertEquals("READY", ready.summary().preparationStatus(), ready.missingReason());
                assertNotNull(ready.currentSnapshotId());
                assertEquals("SUCCEEDED", service.attempts(ready.summary().id(), 1, 10).getRows().iterator().next().status());
                assertEquals("PASS", service.subjects(ready.summary().id(), 1, 10).getRows().iterator().next().screeningStatus());
                assertEquals("false", jdbc.queryForObject("SELECT JSON_EXTRACT(authorization_snapshot,'$.externalResearchAllowed') FROM quantpf_research_seminar_snapshot WHERE pk_id=?", String.class, ready.currentSnapshotId()));
                jdbc.update("UPDATE quantpf_data_source_field SET usage_scope='DISPLAY_ALLOWED' WHERE pk_id=?", field);
                assertEquals("DEFER", service.previewScreening(draft).getFirst().result());
                var secondDraft = service.create(draft);
                assertEquals("FAILED", service.prepare(secondDraft.summary().id(), new Command(0L, "Sandbox")).summary().preparationStatus());
                assertEquals(auditBefore, jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_research_market_capability WHERE enabled=1", Long.class));
            });
        }
    }
}
