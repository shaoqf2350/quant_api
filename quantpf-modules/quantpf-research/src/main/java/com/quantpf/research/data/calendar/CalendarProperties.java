package com.quantpf.research.data.calendar;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 交易日历（D3）配置，对应 {@code application.yml} 的 {@code quantpf.research.data.calendar} 段。
 *
 * <p>键名即契约（详设_6 附录 §5.6.1 ④）：{@code calendar-code} / {@code market-type} /
 * {@code source-policy} / {@code szse-month-list-url} / {@code seed-location} / {@code seed-import-mode}。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.research.data.calendar")
public class CalendarProperties {

    /** 与 {@code quantpf_calendar_def.calendar_code} 精确匹配（不是 CN_STOCK）。 */
    private String calendarCode = "CN_A_SHARE";

    /** 写入 {@code quantpf_calendar_def.market_type}（值域 STOCK/FUTURE/FX/SPOT/INDEX，与 DDL/字典一致；历史脏值 A_SHARE 已于 2026-12-08 规范化为 STOCK）。 */
    private String marketType = "STOCK";

    /** 写入 {@code quantpf_calendar_def.source_policy}：exchange_notice:YYYY / tushare:trade_cal。 */
    private String sourcePolicy = "exchange_notice:2026";

    /** 深交所交易日历接口；采集器按月循环追加 {@code ?month=YYYY-MM}，2027 返空即停。 */
    private String szseMonthListUrl = "https://www.szse.cn/api/report/exchange/onepersistenthour/monthList";

    /** 种子 CSV，相对项目根；以 jar 运行时用 file:/abs/path 覆盖。 */
    private String seedLocation = "db/seed/calendar_CN_A_SHARE_2026.csv";

    /** 种子导入模式：OFF 不动库 / INIT 空则导 / FORCE 以种子重算。 */
    private SeedImportMode seedImportMode = SeedImportMode.OFF;

    public String getCalendarCode() {
        return calendarCode;
    }

    public void setCalendarCode(String calendarCode) {
        this.calendarCode = calendarCode;
    }

    public String getMarketType() {
        return marketType;
    }

    public void setMarketType(String marketType) {
        this.marketType = marketType;
    }

    public String getSourcePolicy() {
        return sourcePolicy;
    }

    public void setSourcePolicy(String sourcePolicy) {
        this.sourcePolicy = sourcePolicy;
    }

    public String getSzseMonthListUrl() {
        return szseMonthListUrl;
    }

    public void setSzseMonthListUrl(String szseMonthListUrl) {
        this.szseMonthListUrl = szseMonthListUrl;
    }

    public String getSeedLocation() {
        return seedLocation;
    }

    public void setSeedLocation(String seedLocation) {
        this.seedLocation = seedLocation;
    }

    public SeedImportMode getSeedImportMode() {
        return seedImportMode;
    }

    public void setSeedImportMode(SeedImportMode seedImportMode) {
        this.seedImportMode = seedImportMode;
    }

    /** 种子导入模式。 */
    public enum SeedImportMode {
        /** 不动库、不读文件、不联网。 */
        OFF,
        /** 库内该日历区间无数据时导入一次（幂等）。 */
        INIT,
        /** 以种子为准重算（按唯一键 upsert，仍幂等）。 */
        FORCE
    }
}
