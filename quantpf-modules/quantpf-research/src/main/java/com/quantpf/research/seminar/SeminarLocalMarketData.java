package com.quantpf.research.seminar;

import com.quantpf.research.reference.ResearchMarketCapabilitySupport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

/** Bounded point-in-time read of a confirmed A-share day feature. Neither an importer nor a grant of model use. */
@Component
public final class SeminarLocalMarketData implements ResearchMarketCapabilitySupport {
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");
    private final long dayInterfaceId;
    private final JdbcTemplate jdbc;

    SeminarLocalMarketData(JdbcTemplate jdbc, @Value("${quantpf.research.seminar.cn-stock-day-interface-id:0}") long dayInterfaceId) {
        this.jdbc = jdbc;
        this.dayInterfaceId = dayInterfaceId;
    }

    @Override
    public boolean supports(String marketCode, String assetClass, String capabilityCode) {
        return dayInterfaceId > 0 && "CN_STOCK".equals(marketCode) && "STOCK".equals(assetClass)
            && ("SCREEN".equals(capabilityCode) || "SNAPSHOT".equals(capabilityCode));
    }

    Feature feature(String instrumentId, LocalDateTime asOf, String purpose) {
        if (dayInterfaceId <= 0) return null;
        LocalDate marketDate = asOf.atOffset(ZoneOffset.UTC).atZoneSameInstant(MARKET_ZONE).toLocalDate();
        // Use the most recent OPEN day with a completed regular session at asOf, never fall back to an older authorized record.
        // Joins deliberately require the actual source snapshot, point-in-time record and field-scoped grant.
        var options = jdbc.query("""
            WITH recent AS (
                SELECT d.calendar_id,d.market_local_date,d.version
                FROM quantpf_instrument_calendar_binding b
                JOIN quantpf_calendar_def c ON c.pk_id=b.calendar_id AND c.status='ACTIVE' AND c.timezone='Asia/Shanghai'
                JOIN quantpf_calendar_day d ON d.calendar_id=c.pk_id
                WHERE b.instrument_id=? AND b.tradability_status='ACTIVE'
                  AND (b.valid_from IS NULL OR b.valid_from<=?) AND (b.valid_to IS NULL OR b.valid_to>?) AND b.create_time<=?
                  AND d.market_local_date BETWEEN DATE_SUB(?, INTERVAL 14 DAY) AND ?
                  AND (c.effective_from IS NULL OR c.effective_from<=d.market_local_date)
                  AND (c.effective_to IS NULL OR c.effective_to>=d.market_local_date)
                  AND d.is_open=1 AND d.day_status='OPEN' AND d.quality_status='AVAILABLE' AND d.create_time<=?
                  AND EXISTS (SELECT 1 FROM quantpf_calendar_session s WHERE s.calendar_id=c.pk_id
                      AND s.session_type='REGULAR' AND s.is_tradable=1 AND s.crosses_midnight=0 AND s.create_time<=?)
                  AND NOT EXISTS (SELECT 1 FROM quantpf_calendar_session s WHERE s.calendar_id=c.pk_id
                      AND s.session_type='REGULAR' AND s.is_tradable=1 AND (s.crosses_midnight=1
                        OR TIMESTAMP(d.market_local_date,s.end_local_time)>DATE_ADD(?, INTERVAL 8 HOUR)))
                ORDER BY d.market_local_date DESC,d.calendar_id LIMIT 2
            ), latest AS (SELECT * FROM recent WHERE market_local_date=(SELECT MAX(market_local_date) FROM recent))
            SELECT f.pk_id,f.instrument_id,f.market_local_date,f.volume_percentile,f.feature_definition_version,
                   p.pk_id,p.snapshot_version,p.visible_at,r.pk_id,r.content_hash,r.available_at,
                   s.pk_id,g.pk_id,i.pk_id,d.calendar_id,d.version
            FROM latest d
            JOIN quantpf_market_data_readiness m ON m.calendar_id=d.calendar_id AND m.market_local_date=d.market_local_date
            JOIN quantpf_quant_feature_snapshot f ON f.instrument_id=? AND f.market_local_date=d.market_local_date
               AND f.timeframe='DAY' AND f.feature_definition_version=? AND f.status='CALCULATED'
            JOIN quantpf_data_point_in_time p ON p.pk_id=f.point_in_time_id AND p.subject_type='MARKET_DATA'
               AND p.subject_id=f.instrument_id AND p.need_recompute=0
            JOIN quantpf_data_raw_snapshot r ON r.pk_id=f.source_snapshot_id AND r.pk_id=m.last_valid_snapshot_id
            JOIN quantpf_data_source s ON s.pk_id=r.source_id
            JOIN quantpf_data_source_interface i ON i.pk_id=f.source_interface_id AND i.source_id=s.pk_id AND i.authorization_status='CONFIRMED'
            JOIN quantpf_data_source_field g ON g.interface_id=i.pk_id AND g.internal_name='volume_percentile'
            WHERE (SELECT COUNT(*) FROM latest)=1
              AND m.expected_flag=1 AND m.received_flag=1 AND m.validated_flag=1 AND m.update_time<=?
              AND f.create_time<=? AND p.create_time<=? AND p.decision_time<=? AND p.visible_at<=?
              AND (p.effective_at IS NULL OR p.effective_at<=?) AND (p.revised_at IS NULL OR p.revised_at<=?)
              AND r.available_at<=? AND (r.published_at IS NULL OR r.published_at<=?)
              AND (r.observed_at IS NULL OR r.observed_at<=?) AND r.authorization_status IN ('CONFIRMED','PERSONAL_RESEARCH_ALLOWED')
              AND s.status IN ('ACTIVE','DEGRADED','EXPIRING') AND (s.expiry_date IS NULL OR s.expiry_date>=?)
              AND i.pk_id=? AND i.create_time<=? AND g.create_time<=?
              AND FIND_IN_SET(?,REPLACE(g.usage_scope,' ',''))>0
              AND (i.history_from IS NULL OR i.history_from<=f.market_local_date) AND (i.history_to IS NULL OR i.history_to>=f.market_local_date)
              AND (g.history_from IS NULL OR g.history_from<=f.market_local_date) AND (g.history_to IS NULL OR g.history_to>=f.market_local_date)
              LIMIT 2
            """, (r, n) -> new Feature(r.getString(1), r.getString(2), r.getObject(3, LocalDate.class), r.getBigDecimal(4), r.getString(5),
            r.getString(6), r.getString(7), r.getObject(8, LocalDateTime.class), r.getString(9), r.getString(10), r.getObject(11, LocalDateTime.class),
            r.getString(12), r.getString(13), r.getString(14), r.getString(15), r.getString(16), purpose),
            instrumentId, asOf, asOf, asOf, marketDate, marketDate, asOf, asOf, asOf,
            instrumentId, SeminarFactorEvaluator.VERSION,
            asOf, asOf, asOf, asOf, asOf, asOf, asOf, asOf, asOf, asOf, marketDate, dayInterfaceId, asOf, asOf, purpose);
        if (options.size() != 1) return null;
        Feature row = options.getFirst();
        return row.volumePercentile() != null && row.volumePercentile().signum() >= 0 && row.volumePercentile().compareTo(BigDecimal.ONE) <= 0
            && row.sourceHash() != null && row.sourceHash().matches("[a-f0-9]{64}") ? row : null;
    }

    record Feature(String featureId, String instrumentId, LocalDate marketDate, BigDecimal volumePercentile, String ruleVersion,
                   String pointInTimeId, String pointInTimeVersion, LocalDateTime visibleAt, String sourceSnapshotId, String sourceHash,
                   LocalDateTime availableAt, String sourceId, String fieldGrantId, String interfaceId, String calendarId,
                   String calendarVersion, String purpose) {}
}
