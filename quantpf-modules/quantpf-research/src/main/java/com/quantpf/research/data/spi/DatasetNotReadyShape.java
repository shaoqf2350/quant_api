package com.quantpf.research.data.spi;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 无源数据集的 NOT_READY 声明（DATA-06 batch3；口径见详设 §5.10.0.1）。
 *
 * <p>裁决要点：</p>
 * <ul>
 *   <li>NOT_READY 的 {@code data} <b>必须是 null</b>（不是 {}、不是键位齐全的空壳）；</li>
 *   <li>{@code missing} 非空且<b>逐项写字段名</b>，不得写“暂无”；</li>
 *   <li>{@code missingReason} 按三类归因：无数据源 / 待会员 / 待接入，且逐数据集不同文案；</li>
 *   <li>“键位齐全、缺值为 null”只适用于 READY / PARTIAL（由真实 provider 保证）。</li>
 * </ul>
 */
public final class DatasetNotReadyShape {

    private static final Map<String, Shape> SHAPES = new LinkedHashMap<>();

    static {
        register("news.ticker", "待接入：消息中心无该标的已发布新闻（message_ticker 0 行）",
            "total", "items");
        register("news.announcements", "待接入：消息中心无该标的已发布公告（公告类消息 0 条）",
            "total", "items");
        register("news.industry", "待接入：行业新闻需申万映射，映射与新闻均未接入",
            "total", "items");
        register("news.market", "待接入：市场级政策/新闻标签未接入（POLICY_AREA 等标签为空）",
            "total", "items");
        register("macro.series", "待会员：Tushare cn_gdp/cn_cpi/cn_ppi 等宏观接口需积分",
            "series");
        register("macro.events", "待会员：Tushare eco_cal 宏观事件需积分",
            "events");
        register("fundamentals.profile", "待接入：画像主体可由免费 stock_basic 拼装，采集未上线（holderCount 等明细仍需会员）",
            "name", "exchange", "currency", "industryCode", "industryName", "listDate", "status",
            "mainBusiness", "controller");
        register("fundamentals.statements", "待会员：Tushare income/balancesheet/cashflow 需积分",
            "statements", "ratios");
        register("fundamentals.earnings-calendar", "待会员：Tushare disclosure_date/forecast 需积分",
            "events");
        register("capital.flows", "待会员：Tushare moneyflow/margin_detail/top10_holders 需积分",
            "margin", "blockTrades", "buybacks", "holderChanges", "unlockSchedule", "pledgeRatio",
            "lhbSummary", "northboundQuarterly");
        register("reference.dictionary", "待会员：Tushare index_classify/index_member 需积分（stock_basic 部分免费）",
            "items");
        register("sentiment.summary", "无数据源：THS/DC 人气接口无权限，一期不另购来源",
            "hotRank", "attentionIndex", "discussionCount", "bullishRatio", "bearishRatio",
            "neutralRatio", "ratioBasis", "hotTopics", "abnormal");
        register("sentiment.posts", "无数据源：THS/DC 帖子接口无权限，一期不另购来源",
            "total", "posts");
        register("global.positioning", "无数据源：CFTC/黄金 ETF 持仓无授权来源，一期后期补齐",
            "etfHoldings", "centralBankPurchases", "comexPositions", "realYield10y", "dxy",
            "policyRates", "cftcCurrency", "rateDifferentials");
        register("futures.supply-demand", "待接入：仓单/基差/期限结构落表已建，采集未上线（期货第二阶段）",
            "warehouseReceipts", "inventory", "basis", "termStructure", "openInterest",
            "memberPositions", "cftc");
        register("funds.data", "待接入：基金净值/持仓落表已建，采集未上线",
            "nav", "performance", "aum", "fees", "dividends", "holdings", "tracking",
            "premiumDiscount", "managerChanges");
        register("knowledge.search", "待接入：知识库落表已建，文档未导入（无已授权正文）",
            "results");
        register("risk.events", "待接入：风险事件落表已建，公告/停复牌源未接入",
            "events");
        register("industry.indicators", "待接入：行业指标落表已建，申万指标采集未上线",
            "series");
        register("reference.trading-constraints", "待会员：stk_limit 无权限，涨跌停/手数无法给值",
            "tradingStatus", "isSt", "limitUpPrice", "limitDownPrice", "limitPct", "lotSize",
            "tickSize", "tPlus", "marginEligible", "shortEligible", "fundStatus", "futures");
    }

    private DatasetNotReadyShape() {
    }

    private static void register(String dataset, String reason, String... keys) {
        List<MissingItem> missing = new ArrayList<>(keys.length);
        for (String key : keys) {
            missing.add(MissingItem.of(dataset, key, MissingReasonCode.NOT_READY,
                reason + "｜缺字段=" + key));
        }
        SHAPES.put(dataset, new Shape(dataset, List.copyOf(missing), reason));
    }

    /** 该数据集是否登记了缺失说明。 */
    public static boolean has(String dataset) {
        return SHAPES.containsKey(dataset);
    }

    /** 分类原因（供 probe / D0 展示，非统一文案）。 */
    public static String reasonFor(String dataset) {
        Shape shape = SHAPES.get(dataset);
        return shape == null ? "待接入：该数据集尚未实现" : shape.reason();
    }

    /** 该数据集的逐字段缺失项（只读副本）。 */
    public static List<MissingItem> missingOf(String dataset) {
        Shape shape = SHAPES.get(dataset);
        return shape == null ? List.of(MissingItem.of(dataset, MissingReasonCode.NOT_READY,
            "待接入：该数据集尚未实现"))
            : shape.missing();
    }

    /**
     * 构造 NOT_READY 切片：{@code data=null}（§5.10.0.1 ①），{@code missing} 逐字段。
     *
     * @param dataset 数据集名
     * @return 切片
     */
    public static ProviderSlice notReady(String dataset) {
        return new ProviderSlice("NOT_READY", null, new SourceInfo(null, "tushare"),
            missingOf(dataset), List.of(), Instant.now());
    }

    /** 单个数据集的缺失声明。 */
    public record Shape(String dataset, List<MissingItem> missing, String reason) {
    }
}
