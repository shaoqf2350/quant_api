package com.quantpf.research.message.cninfo;

import cn.hutool.core.lang.Snowflake;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 可选的真实归档证明测试：需要本地 MySQL + Python + 已配置的巨潮公告。
 *
 * <p>默认跳过；仅当环境变量 {@code QPF_PDF_ARCHIVE_IT=true} 时执行。
 * 运行会真实调用巨潮并写 quantpf_research_cninfo_pdf_archive*，属于个人留证。</p>
 */
@EnabledIfEnvironmentVariable(named = "QPF_PDF_ARCHIVE_IT", matches = "true")
class CninfoPdfArchiveLiveProofTest {

    @Test
    void archivesOneRealPdfAndWritesProofRows() {
        String password = System.getenv("QPF_IT_DB_PASSWORD");
        Assumptions.assumeTrue(password != null && !password.isBlank(), "missing QPF_IT_DB_PASSWORD");

        var dataSource = new DriverManagerDataSource(
            "jdbc:mysql://127.0.0.1:3306/quantpf?useUnicode=true&characterEncoding=utf8"
                + "&zeroDateTimeBehavior=convertToNull&useSSL=false&serverTimezone=Asia/Shanghai",
            "root", password);
        var jdbc = new JdbcTemplate(dataSource);

        var properties = new CninfoPdfArchiveProperties();
        properties.setEnabled(true);
        properties.setArchiveDir("D:\\quant-private\\cninfo-pdf");
        properties.setPythonExecutable(System.getenv().getOrDefault("QPF_PYTHON", "python"));
        properties.setLookbackDays(30);
        properties.setMaxItems(1);
        properties.setMinIntervalSeconds(0);
        properties.setInstruments(List.of("SSE:600519"));
        properties.setTimeoutMinutes(5);

        var pilot = new CninfoPilotProperties();
        pilot.setInstruments(List.of("SSE:600519"));

        var service = new CninfoPdfArchiveService(properties, pilot,
            new CninfoPdfArchiveRepository(jdbc), new CninfoPdfArchiveLockRepository(jdbc),
            new Snowflake(1, 1));
        var result = service.runOnce();
        System.out.println("LIVE_PROOF runId=" + result.runId() + " status=" + result.status()
            + " downloaded=" + result.downloaded() + " skipped=" + result.skipped()
            + " failed=" + result.failed());

        assertTrue(List.of("SUCCESS", "PARTIAL").contains(result.status()), result.error());
        Integer rows = jdbc.queryForObject(
            "SELECT COUNT(*) FROM quantpf_research_cninfo_pdf_archive WHERE announcement_id='1225720858'",
            Integer.class);
        Integer runs = jdbc.queryForObject(
            "SELECT COUNT(*) FROM quantpf_research_cninfo_pdf_archive_run WHERE run_id=?",
            Integer.class, result.runId());
        assertTrue(rows != null && rows >= 1, "archive proof row missing");
        assertEquals(1, runs);
    }
}
