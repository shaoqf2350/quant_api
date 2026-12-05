package com.quantpf.research.data.tushare;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 回灌入口（DATA-12，最小可用）：按 {@code symbols/start/end} 幂等补采个股日线。
 *
 * <p>开关默认关闭；通过配置触发：</p>
 * <pre>
 * quantpf.research.data.collector.backfill.enabled=true
 * quantpf.research.data.collector.backfill.symbols=600000.SH,000001.SZ
 * quantpf.research.data.collector.backfill.start=20261127
 * quantpf.research.data.collector.backfill.end=20261204
 * </pre>
 *
 * <p>可断点续跑：区间重复执行不会产生重复行，{@code created_at} 保持首次写入值。</p>
 */
@Component
public class BackfillRunner implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(BackfillRunner.class);

    private final CollectorJob job;

    @Value("${quantpf.research.data.collector.backfill.enabled:false}")
    private boolean enabled;

    @Value("${quantpf.research.data.collector.backfill.symbols:}")
    private String symbols;

    @Value("${quantpf.research.data.collector.backfill.start:}")
    private String start;

    @Value("${quantpf.research.data.collector.backfill.end:}")
    private String end;

    public BackfillRunner(CollectorJob job) {
        this.job = job;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            return;
        }
        if (symbols == null || symbols.isBlank() || start == null || start.isBlank()
            || end == null || end.isBlank()) {
            LOG.warn("回灌已开启但 symbols/start/end 不全，跳过");
            return;
        }
        List<String> codes = Arrays.stream(symbols.split(",")).map(String::trim)
            .filter(s -> !s.isBlank()).toList();
        int written = job.backfill(codes, start.trim(), end.trim());
        LOG.info("回灌完成：symbols={} range={}~{} written={}", codes, start, end, written);
    }
}
