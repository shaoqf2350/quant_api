package com.quantpf.research.data.tushare;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Tushare 采集侧属性（仅承载开关；token 仍由 {@link TushareClient} 的
 * {@code @Value("${quantpf.research.data.tushare.token:}")} 读取，避免两处各读一遍）。
 *
 * <p>与 {@code application.yml} 的 {@code quantpf.research.data.tushare} 段一一对应，键名即契约。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.research.data.tushare")
public class TushareProperties {

    /** true 才调 trade_cal（需 2000 积分）；false 时零网络，D3 只吃交易所公告种子。 */
    private boolean tradeCalEnabled;

    public boolean isTradeCalEnabled() {
        return tradeCalEnabled;
    }

    public void setTradeCalEnabled(boolean tradeCalEnabled) {
        this.tradeCalEnabled = tradeCalEnabled;
    }
}
