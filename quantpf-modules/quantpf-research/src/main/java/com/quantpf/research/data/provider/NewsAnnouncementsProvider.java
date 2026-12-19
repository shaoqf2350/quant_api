package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.DatasetInvalidParamException;
import com.quantpf.research.data.spi.DatasetNotReadyException;
import com.quantpf.research.data.spi.MissingItem;
import com.quantpf.research.data.spi.MissingReasonCode;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ResearchContext;
import com.quantpf.research.data.spi.SourceInfo;
import com.quantpf.research.message.cninfo.CninfoPilotProperties;
import com.quantpf.research.message.cninfo.MessageSourcePolicyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * D7 news/announcements（设计 §4.3 受控取数）。
 *
 * <p>两条路径，互不放宽：</p>
 * <ol>
 *   <li><b>旧调用方</b>（无 {@code X-QPF-Research-Context}）：走父类人工路径，来源消息被排除；</li>
 *   <li><b>研讨取数</b>（带凭证）：开关 → 凭证绑定 → 标的/asOf 一致 → 来源策略 research_allowed → 按可得时间过滤 SOURCE 版本。</li>
 * </ol>
 */
@Component
public class NewsAnnouncementsProvider extends SafeLegacyNewsProvider {

    private final JdbcTemplate jdbcRef;
    private final CninfoPilotProperties pilot;
    private final MessageSourcePolicyService policies;
    /** 生产固定 CNINFO；测试可注入专用 source_code，避免与真实策略唯一键冲突。 */
    private final String sourceCode;

    /** Empty constructor for reflection-based tests. */
    public NewsAnnouncementsProvider() {
        super(null, 5);
        this.jdbcRef = null;
        this.pilot = null;
        this.policies = null;
        this.sourceCode = "CNINFO";
    }

    @Autowired
    public NewsAnnouncementsProvider(JdbcTemplate jdbc,
            @Value("${quantpf.research.data.collector.backfill-days:5}") int windowDays,
            CninfoPilotProperties pilot, MessageSourcePolicyService policies) {
        super(jdbc, windowDays);
        this.jdbcRef = jdbc;
        this.pilot = pilot;
        this.policies = policies;
        this.sourceCode = "CNINFO";
        verifyColumns();
    }

    /** 测试专用构造器：source_code 可注入；生产仍固定 CNINFO。 */
    public NewsAnnouncementsProvider(JdbcTemplate jdbc, int windowDays, CninfoPilotProperties pilot,
                                     MessageSourcePolicyService policies, String sourceCode) {
        super(jdbc, windowDays);
        this.jdbcRef = jdbc;
        this.pilot = pilot;
        this.policies = policies;
        this.sourceCode = sourceCode == null || sourceCode.isBlank() ? "CNINFO" : sourceCode;
        verifyColumns();
    }

    @Override
    protected String dataset() {
        return "news.announcements";
    }

    @Override
    protected String datasetRefCode() {
        return "D7";
    }

    @Override
    protected String table() {
        return "quantpf_research_message";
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
        return List.of("title");
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        ResearchContext context = request == null ? null : request.researchContext();
        if (context == null) {
            // 旧调用方：人工消息路径不变，来源消息继续被父类排除。
            return super.load(request);
        }
        if (pilot == null || !pilot.isResearchEgressEnabled()) {
            throw new DatasetNotReadyException(dataset(), "研究外发开关关闭：来源公告暂不提供",
                MissingReasonCode.NOT_READY);
        }
        String symbol = trim(request.symbol());
        if (symbol == null) {
            throw new DatasetInvalidParamException("研讨取数必须指定 symbol（6 位股票代码）");
        }
        String asOf = trim(request.asOf());
        if (asOf == null) {
            throw new DatasetInvalidParamException("研讨取数必须指定完整 UTC asOf");
        }
        // 2026-12-17 环境固定凭证不绑定 asOf（context.asOf() 为空）：以请求 asOf 作为取数时点边界；
        // 动态签发/续签凭证仍强制 asOf 一致。
        String boundAsOf = trim(context.asOf());
        if (boundAsOf != null && !asOf.equals(boundAsOf)) {
            throw new DatasetInvalidParamException("asOf 与研讨凭证不一致");
        }
        LocalDateTime asOfUtc = parseUtc(asOf);
        Optional<Long> sourceId = jdbcRef.queryForList(
                "SELECT pk_id FROM quantpf_data_source WHERE source_code=? LIMIT 1", Long.class, sourceCode)
            .stream().findFirst();
        if (sourceId.isEmpty()) {
            throw new DatasetNotReadyException(dataset(), "来源未登记：CNINFO",
                MissingReasonCode.NOT_READY);
        }
        Optional<MessageSourcePolicyService.Policy> policy = policies.active(sourceId.get());
        if (!policies.canResearch(policy)) {
            throw new DatasetNotReadyException(dataset(), "该来源未获外部模型研究许可或已过期",
                MissingReasonCode.NO_PERMISSION);
        }
        List<Map<String, Object>> rows = jdbcRef.queryForList("""
            SELECT m.msg_code, m.title, m.source_url, v.available_at, v.published_at, v.version_no, m.pk_id
              FROM quantpf_research_message m
              JOIN quantpf_research_message_version v
                ON v.message_id = m.pk_id AND v.version_no = m.published_version_no
             WHERE m.origin_type='SOURCE' AND m.msg_type='announcements'
               AND m.source_id = ?
               AND m.del_flag=0 AND m.status='PUBLISHED'
               AND v.available_at <= ? AND v.published_at <= ?
               AND EXISTS (SELECT 1 FROM quantpf_research_message_ticker t
                            WHERE t.message_version_id = v.pk_id AND t.ticker = ?)
             ORDER BY v.available_at DESC, m.pk_id DESC
             LIMIT 50
            """, sourceId.get(), asOfUtc, asOfUtc, symbol);
        if (rows.isEmpty()) {
            throw new DatasetNotReadyException(dataset(),
                "该标的在 " + asOf + " 前无获准公告（或未采集）", MissingReasonCode.EMPTY);
        }
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("docId", String.valueOf(row.get("msg_code")));
            item.put("title", row.get("title"));
            item.put("publishedAt", iso(row.get("published_at")));
            item.put("availableAt", iso(row.get("available_at")));
            item.put("source", "quantpf");
            item.put("url", row.get("source_url"));
            item.put("tickers", List.of(symbol));
            items.add(item);
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("total", items.size());
        data.put("items", items);
        return new ProviderSlice("READY", data, new SourceInfo(null, "quantpf"), List.of(), List.of(),
            Instant.now());
    }

    /**
     * D0 口径（设计 §4.3）：
     * <ul>
     *   <li>无凭证：走父类，来源类消息不计入（旧调用方零变化）；</li>
     *   <li>有凭证但开关/许可不满足：NOT_READY，不虚报就绪；</li>
     *   <li>有凭证且许可满足：把该标的窗口内 SOURCE 公告计入计数。</li>
     * </ul>
     */
    @Override
    public com.quantpf.research.data.spi.ReadinessProbe probe(
            com.quantpf.research.data.spi.ProbeContext context) {
        ResearchContext research = context == null ? null : context.researchContext();
        if (research == null || pilot == null || !pilot.isResearchEgressEnabled()) {
            return super.probe(context);
        }
        try {
            Optional<Long> sourceId = jdbcRef.queryForList(
                    "SELECT pk_id FROM quantpf_data_source WHERE source_code=? LIMIT 1", Long.class, sourceCode)
                .stream().findFirst();
            if (sourceId.isEmpty()) {
                return com.quantpf.research.data.spi.ReadinessProbe.notReady("来源未登记：CNINFO");
            }
            if (!policies.canResearch(policies.active(sourceId.get()))) {
                return com.quantpf.research.data.spi.ReadinessProbe.notReady("该来源未获外部模型研究许可或已过期");
            }
            // 固定凭证不绑定 asOf：就绪探测用当前 UTC 时间；动态凭证按凭证绑定时刻（PIT）。
        String boundAsOf = trim(research.asOf());
        LocalDateTime asOfUtc = boundAsOf == null ? LocalDateTime.now(ZoneOffset.UTC) : parseUtc(boundAsOf);
            Long count = jdbcRef.queryForObject("""
                SELECT COUNT(*) FROM quantpf_research_message m
                  JOIN quantpf_research_message_version v
                    ON v.message_id=m.pk_id AND v.version_no=m.published_version_no
                 WHERE m.origin_type='SOURCE' AND m.msg_type='announcements'
                   AND m.source_id = ?
                   AND m.del_flag=0 AND m.status='PUBLISHED'
                   AND v.available_at<=? AND v.published_at<=?
                """, Long.class, sourceId.get(), asOfUtc, asOfUtc);
            long rows = count == null ? 0L : count;
            return rows == 0
                ? com.quantpf.research.data.spi.ReadinessProbe.notReady("凭证时点前无获准公告")
                : com.quantpf.research.data.spi.ReadinessProbe.ready(null, null, rows, null);
        } catch (RuntimeException ex) {
            return com.quantpf.research.data.spi.ReadinessProbe.notReady(
                "探针失败：" + ex.getClass().getSimpleName());
        }
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static LocalDateTime parseUtc(String asOf) {
        try {
            return LocalDateTime.ofInstant(Instant.parse(asOf), ZoneOffset.UTC);
        } catch (DateTimeParseException ex) {
            throw new DatasetInvalidParamException("asOf 必须是 ISO-8601 UTC 时刻，例如 2026-12-01T07:00:00Z");
        }
    }

    private static String iso(Object value) {
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toInstant(ZoneOffset.UTC).toString();
        }
        if (value instanceof LocalDateTime ldt) {
            return ldt.toInstant(ZoneOffset.UTC).toString();
        }
        return value == null ? null : String.valueOf(value);
    }

    /** 供测试断言：缺省来源 ID 查询失败时返回的原因。 */
    static List<MissingItem> missing(String reason) {
        return List.of(MissingItem.of("news.announcements", MissingReasonCode.NOT_READY, reason));
    }
}
