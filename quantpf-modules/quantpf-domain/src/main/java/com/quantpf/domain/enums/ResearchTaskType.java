package com.quantpf.domain.enums;

/**
 * 研究任务类型（《详设_1 §10.2》legacy + 详设_2 §8.2 十一种 /《详设_2 落地指导》§1.4.1）。
 * <p>对应数据库列 {@code quantpf_research_task.task_type}；模块二扩展：
 * 11 种研究类型 + NEWS_BRIEF_GENERATION（决策 J5）+ TRADING_AGENTS_DEBATE/RISK_DEBATE。
 * 任务类型→Workflow 映射配置驱动（quantpf.research.dify.workflow-mapping），未登记类型拒绝提交。</p>
 */
public enum ResearchTaskType implements QuantDictEnum {

    /** legacy 兼容保留（模块一既有任务，详设_1 §10.2） */
    NEWS_ANALYSIS("新闻分析"),
    /** legacy 兼容保留（模块一既有任务，详设_1 §10.2） */
    DEEP_RESEARCH("深度研究"),
    /** legacy 兼容保留（模块一既有任务，详设_1 §10.2） */
    RISK_REVIEW("风险复核"),

    EVENT_FACT_EXTRACTION("事件事实抽取"),
    EVENT_IMPACT_ANALYSIS("事件影响分析"),
    STOCK_FUNDAMENTAL_RESEARCH("股票基本面研究"),
    COMMODITY_SUPPLY_DEMAND("商品供需研究"),
    SPOT_BASIS_TERM_STRUCTURE("现货基差期限结构"),
    PRICE_VOLUME_RESEARCH("量价研究"),
    CANDIDATE_SCREENING("候选筛选"),
    RESEARCH_CARD_EXPLANATION("研究卡说明"),
    RESEARCH_QA("研究问答"),
    REVALIDATION("研究复核"),
    REVIEW_SUMMARY("复盘摘要"),
    NEWS_BRIEF_GENERATION("每日速递生成"),
    TRADING_AGENTS_DEBATE("多智能体辩论"),
    RISK_DEBATE("风险辩论");

    private final String desc;

    ResearchTaskType(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 按编码取描述，未知值返回原始编码（防止空指针）。
     */
    public static String descOf(String code) {
        if (code == null) {
            return null;
        }
        for (ResearchTaskType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
