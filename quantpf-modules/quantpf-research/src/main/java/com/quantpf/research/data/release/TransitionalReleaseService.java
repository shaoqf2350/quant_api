package com.quantpf.research.data.release;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 过渡期数据放行判定与告警标签生成（《过渡期免费数据源接入方案_详细设计》§3.7 落地补充）。
 *
 * <p>职责单一：只回答两件事——「这个来源现在能不能给 TA 用」和「要不要在响应里挂告警」。
 * 不做数据过滤、不写库、不改状态。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TransitionalReleaseService {

    /** 告警标签前缀（与 PS-2 的 {@code SOURCE:<dataset>=<x>} 标签分离，避免语义混淆）。 */
    public static final String WARN_PREFIX = "TRANSITIONAL_SOURCE:";

    private final TransitionalReleaseProperties props;

    /** 开关是否开启且至少配置了一个放行来源。 */
    public boolean active() {
        return props.isEnabled() && !props.getAllowedSources().isEmpty();
    }

    /** 指定来源当前是否被放行。 */
    public boolean isReleased(String source) {
        if (!active() || source == null) {
            return false;
        }
        for (String allowed : props.getAllowedSources()) {
            if (allowed != null && allowed.equalsIgnoreCase(source.trim())) {
                return true;
            }
            // 派生行形如 SINA#DERIVED，其基底来源同样按其允许名单判定
            if (source.contains("#") && allowed != null
                && allowed.equalsIgnoreCase(source.substring(0, source.indexOf('#')).trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * 生成该数据集本次响应的过渡源告警标签。
     *
     * @param dataset 数据集名（如 market.bars）
     * @param sources 本次响应实际涉及的来源集合
     * @return 0..n 条告警；未放行或未开启时为空
     */
    public List<String> warningsFor(String dataset, Collection<String> sources) {
        if (!active() || !props.isAppendWarning() || sources == null || sources.isEmpty()) {
            return List.of();
        }
        Set<String> hits = new LinkedHashSet<>();
        for (String s : sources) {
            if (isReleased(s)) {
                hits.add(s);
            }
        }
        if (hits.isEmpty()) {
            return List.of();
        }
        List<String> out = new java.util.ArrayList<>(hits.size());
        for (String s : hits) {
            out.add(WARN_PREFIX + dataset + "=" + s + "(TEST/UNVERIFIED)");
        }
        log.info("过渡期数据放行 dataset={} sources={}", dataset, hits);
        return out;
    }

    /** 当前放行配置摘要（供健康检查/诊断接口展示，不含敏感信息）。 */
    public String describe() {
        return "enabled=" + props.isEnabled() + ", allowedSources=" + props.getAllowedSources()
            + ", active=" + active();
    }
}
