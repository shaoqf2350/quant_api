package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.DataSource;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.domain.persistence.mapper.DataSourceMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.research.data.release.TransitionalReleaseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 过渡期数据总览（用户 2026-12-13 要求：「要有功能菜单便于用户查看和维护」）。
 *
 * <p>本页只读，回答四个问题：</p>
 * <ol>
 *   <li>有哪些来源属于「过渡期免费源」？（查 quantpf_data_source）</li>
 *   <li>每个来源覆盖了多少标的、多少行、起止日期？</li>
 *   <li>原始快照的授权状态是什么？（authorization_status，过渡源应为 PENDING）</li>
 *   <li><b>当前是否已对 TA 放行？</b>（读配置开关，只读展示，不提供修改入口）</li>
 * </ol>
 *
 * <p><b>边界</b>：本控制器**不提供**任何修改授权状态或放行开关的接口。
 * 授权状态是数据事实（由人工审核后改库），放行开关是部署配置（只能改配置文件）。
 * 把这两件事做成接口按钮，等于给了"悄悄放行"的后门，故刻意不做。</p>
 */
@Tag(name = "过渡期数据", description = "过渡期免费源数据总览：覆盖、授权状态、TA 放行状态（只读）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/transitional")
public class QuantTransitionalDataController extends BaseController {

    /** 过渡期免费源编码（与 quantpf_data_source.source_code 对应）。 */
    private static final List<String> TRANSITIONAL_SOURCES = List.of("SINA", "TENCENT", "EASTMONEY");

    private final DataSourceMapper dataSourceMapper;
    private final DataRawSnapshotMapper snapshotMapper;
    private final MarketBarMapper marketBarMapper;
    private final InstrumentMapper instrumentMapper;
    private final TransitionalReleaseService transitionalRelease;

    /** 各过渡源的覆盖概览。 */
    @SaCheckPermission("quant:transitional:list")
    @Operation(summary = "过渡源覆盖概览")
    @GetMapping("/overview")
    public R<List<Map<String, Object>>> overview() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String code : TRANSITIONAL_SOURCES) {
            DataSource ds = dataSourceMapper.selectOne(new LambdaQueryWrapper<DataSource>()
                .eq(DataSource::getSourceCode, code));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sourceCode", code);
            m.put("sourceName", ds == null ? null : ds.getSourceName());
            m.put("status", ds == null ? null : ds.getStatus());
            m.put("healthStatus", ds == null ? null : ds.getHealthStatus());
            m.put("registered", ds != null);
            m.put("released", transitionalRelease == null ? false : transitionalRelease.isReleased(code));

            // 行情覆盖（主表 + 派生）
            List<MarketBar> bars = marketBarMapper.selectList(new LambdaQueryWrapper<MarketBar>()
                .likeRight(MarketBar::getSource, code)
                .select(MarketBar::getInstrumentId, MarketBar::getBarTime, MarketBar::getSource));
            long insts = bars.stream().map(MarketBar::getInstrumentId).distinct().count();
            m.put("barCount", bars.size());
            m.put("instrumentCount", insts);
            m.put("minBarDate", bars.stream().map(MarketBar::getBarTime).filter(java.util.Objects::nonNull)
                .min(java.util.Comparator.naturalOrder()).map(t -> t.toLocalDate().toString()).orElse(null));
            m.put("maxBarDate", bars.stream().map(MarketBar::getBarTime).filter(java.util.Objects::nonNull)
                .max(java.util.Comparator.naturalOrder()).map(t -> t.toLocalDate().toString()).orElse(null));

            // 原始快照授权状态分布（按来源ID过滤；来源未登记则跳过）
            Map<String, Long> authDist = new LinkedHashMap<>();
            long snapCount = 0L;
            if (ds != null) {
                List<DataRawSnapshot> snaps = snapshotMapper.selectList(
                    new LambdaQueryWrapper<DataRawSnapshot>()
                        .eq(DataRawSnapshot::getSourceId, ds.getPkId())
                        .select(DataRawSnapshot::getAuthorizationStatus));
                snapCount = snaps.size();
                for (DataRawSnapshot s : snaps) {
                    String st = s.getAuthorizationStatus() == null ? "UNKNOWN" : s.getAuthorizationStatus();
                    authDist.merge(st, 1L, Long::sum);
                }
            }
            m.put("snapshotCount", snapCount);
            m.put("authorizationDistribution", authDist);
            out.add(m);
        }
        return R.ok(out);
    }

    /** 当前放行开关状态（只读）。 */
    @SaCheckPermission("quant:transitional:release:view")
    @Operation(summary = "TA 过渡期放行开关状态（只读）")
    @GetMapping("/release")
    public R<Map<String, Object>> release() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("active", transitionalRelease != null && transitionalRelease.active());
        m.put("describe", transitionalRelease == null ? "未装配" : transitionalRelease.describe());
        m.put("editable", false);
        m.put("howToChange", "只能修改 application-marketdata.yml 的 quantpf.agent-data.transitional-release，"
            + "或启动参数 --quantpf.agent-data.transitional-release.enabled=...；本系统刻意不提供接口修改");
        m.put("warningTag", "TRANSITIONAL_SOURCE:<dataset>=<source>(TEST/UNVERIFIED)");
        m.put("prodChecklist", List.of(
            "1. 把 enabled 改回 false",
            "2. 完成各免费源的保存/再分发授权确认",
            "3. 审核通过后把快照 authorization_status 改为 APPROVED",
            "4. 确认 TA 侧不再出现 TRANSITIONAL_SOURCE 标签"));
        return R.ok(m);
    }

    /** 快照明细分页（用于核对哪批数据还没过审）。 */
    @SaCheckPermission("quant:transitional:list")
    @Operation(summary = "原始快照授权状态明细")
    @GetMapping("/snapshots")
    public R<PageResult<Map<String, Object>>> snapshots(
        @RequestParam(required = false) String sourceCode,
        @RequestParam(required = false) String authorizationStatus,
        PageQuery pageQuery) {

        LambdaQueryWrapper<DataRawSnapshot> w = new LambdaQueryWrapper<>();
        if (sourceCode != null && !sourceCode.isBlank()) {
            DataSource ds = dataSourceMapper.selectOne(new LambdaQueryWrapper<DataSource>()
                .eq(DataSource::getSourceCode, sourceCode));
            if (ds == null) {
                return R.ok(PageResult.build(List.of(), 0L));
            }
            w.eq(DataRawSnapshot::getSourceId, ds.getPkId());
        }
        if (authorizationStatus != null && !authorizationStatus.isBlank()) {
            w.eq(DataRawSnapshot::getAuthorizationStatus, authorizationStatus);
        }
        w.orderByDesc(DataRawSnapshot::getPkId);
        IPage<DataRawSnapshot> page = snapshotMapper.selectPage(pageQuery.build(), w);
        List<Map<String, Object>> rows = page.getRecords().stream().map(s -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pkId", s.getPkId());
            m.put("snapshotId", s.getSnapshotId());
            m.put("sourceId", s.getSourceId());
            m.put("externalId", s.getExternalId());
            m.put("authorizationStatus", s.getAuthorizationStatus());
            m.put("requestTime", s.getRequestTime() == null ? null : s.getRequestTime().toString());
            return m;
        }).toList();
        return R.ok(PageResult.build(rows, page.getTotal()));
    }
}
