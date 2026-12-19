package com.quantpf.domain.enums;

import java.util.Arrays;
import java.util.List;

/**
 * 内置数据源目录（《详设_1 §25.2.1》）：Tushare + 财联社/新浪/雪球。
 * <p>{@code source_code} 的事实源：新增数据源只允许命中本目录，目录扩展必须在本枚举登记后再开放，
 * 前端从目录接口动态拉取，不在前端硬编码（ADR-15 事实源统一在后端）。</p>
 */
public enum DataSourceCatalog {

    /** Tushare Pro：股票/基金/期货结构化行情与基础数据（trade_cal、daily、fund_basic 等） */
    TUSHARE_PRO("Tushare Pro", "股票/基金/期货结构化行情与基础数据（trade_cal/daily/fund_basic 等）"),

    /** 财联社电报：财经快讯/公告新闻源（施工期待授权） */
    CLS_TELEGRAPH("财联社电报", "财经快讯/公告新闻源（施工期待授权）"),

    /** 新浪财经：新闻源（施工期待授权） */
    SINA_NEWS("新浪财经", "新闻源（施工期待授权）"),

    /** 天勤量化 TqSdk（信易科技 ShinnyQuant）：免费期货历史 K 线 CSV 服务，当前仅用于期货日K/分钟K取数 */
    SHINNYQUANT("天勤量化 TqSdk（ShinnyQuant）", "信易科技天勤量化：免费期货历史 K 线 HTTP 服务（GET /kline，text/csv 流式），"
        + "日线 period=86400（按交易日）、分钟线 period=60；免费无需 token，限期货，数据自 2021-01-01 起"),

    /** 雪球：社区观点/线索源（D 级线索，仅观察与情绪，不单独产生交易信号） */
    XUEQIU("雪球", "社区观点/线索源（D 级线索，仅观察与情绪，不单独产生交易信号）"),

    /** 巨潮资讯：A 股公告官方披露入口（试点单源；仅公告，不含新闻/期货） */
    CNINFO("巨潮资讯", "A 股公告（官方披露）；试点单源，仅公告类，不含个股新闻与期货资讯");

    /** 目录默认名称（用户新增数据源时可自动带出） */
    private final String defaultName;

    /** 目录说明 */
    private final String description;

    DataSourceCatalog(String defaultName, String description) {
        this.defaultName = defaultName;
        this.description = description;
    }

    /** 数据源编码（枚举名，如 TUSHARE_PRO） */
    public String getCode() {
        return name();
    }

    public String getDefaultName() {
        return defaultName;
    }

    public String getDescription() {
        return description;
    }

    /**
     * 按编码解析目录项（严格大小写）。
     *
     * @param code 数据源编码
     * @return 目录项；code 为空或未知返回 null
     */
    public static DataSourceCatalog of(String code) {
        if (code == null) {
            return null;
        }
        for (DataSourceCatalog item : values()) {
            if (item.name().equals(code)) {
                return item;
            }
        }
        return null;
    }

    /** 目录全量列表（供目录接口返回） */
    public static List<DataSourceCatalog> list() {
        return Arrays.asList(values());
    }
}