package com.quantpf.research.data.calendar;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 启动期日历种子导入（R8-S1）。
 *
 * <p>只有 {@code seed-import-mode} 为 {@code INIT}/{@code FORCE} 才动作；默认 {@code OFF}
 * 时不读文件、不写库、不联网——保证“采集默认关时 D1–D5 输出逐字节不变”。</p>
 */
@Component
public class CalendarSeedRunner implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(CalendarSeedRunner.class);

    private final CalendarProperties properties;
    private final CalendarSeedImporter importer;

    public CalendarSeedRunner(CalendarProperties properties, CalendarSeedImporter importer) {
        this.properties = properties;
        this.importer = importer;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (properties.getSeedImportMode() == CalendarProperties.SeedImportMode.OFF) {
            LOG.debug("日历种子导入未启用（seed-import-mode=OFF）");
            return;
        }
        var result = importer.importSeed();
        LOG.info("日历种子导入完成：mode={} skipped={} days={} maxDate={}",
            properties.getSeedImportMode(), result.skipped(), result.dayUpserts(), result.maxDate());
    }
}
