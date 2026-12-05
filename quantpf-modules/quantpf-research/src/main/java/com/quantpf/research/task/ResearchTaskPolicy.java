package com.quantpf.research.task;

import com.quantpf.domain.enums.ResearchTaskType;
import org.dromara.common.core.exception.ServiceException;
import java.util.Set;

/** User scope: news is query-only; its content may be cited by an explicitly requested asset study. */
public final class ResearchTaskPolicy {
    private static final Set<String> QUERY_ONLY_NEWS_TYPES = Set.of(
        "NEWS_ANALYSIS", "EVENT_FACT_EXTRACTION", "EVENT_IMPACT_ANALYSIS", "NEWS_BRIEF_GENERATION");
    private ResearchTaskPolicy() { }
    public static boolean isNewsQueryOnly(String type) { return QUERY_ONLY_NEWS_TYPES.contains(type == null ? "" : type); }
    public static void requireExecutable(String type) {
        if (isNewsQueryOnly(type)) {
            throw new ServiceException("新闻/消息仅提供查询与来源追溯，不执行自动新闻分析、降噪或速递生成（QPF-RESEARCH-001）");
        }
        if ("CANDIDATE_SCREENING".equals(type)) {
            throw new ServiceException("候选筛选由确定性筛选服务执行，请使用候选池入口（QPF-RESEARCH-001）");
        }
    }
}
