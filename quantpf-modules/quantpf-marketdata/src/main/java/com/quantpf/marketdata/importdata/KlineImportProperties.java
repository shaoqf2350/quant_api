package com.quantpf.marketdata.importdata;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 行情文件导入配置（P10，《过渡期免费数据源接入方案_详细设计》§3.4）。
 *
 * <p>设计约束（逐条对应设计文档，不得放宽）：</p>
 * <ul>
 *   <li><b>首选 UTF-8 CSV</b>；JSON Lines/JSON 次之；XLSX 仅在已有 Excel 组件可安全限制大小/工作表时实施
 *       —— 本版只做 CSV 与 JSON，<b>明确不支持 XLSX/PDF/网页截图</b>。</li>
 *   <li><b>压缩格式一律拒绝</b>（避免 Zip Slip）；不执行宏或脚本。</li>
 *   <li>文件落到<b>隔离目录</b>，按 SHA-256 命名归档，原文件不覆盖。</li>
 *   <li>缺失关键元数据（来源/市场/周期/单位/复权口径/模板版本）时 <b>dry-run 直接失败</b>，
 *       <b>不猜</b>单位、市场或复权口径。</li>
 * </ul>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.marketdata.file-import")
public class KlineImportProperties {

    /** 是否启用文件导入。 */
    private boolean enabled = true;

    /** 隔离目录（原始文件按 hash 归档于此；不对外提供下载）。 */
    private String quarantineDir = "D:/workspace/quant/logs/kline-import";

    /** 单文件大小上限（字节）：默认 20MB。 */
    private long maxFileBytes = 20L * 1024 * 1024;

    /** 单文件行数上限（防超大文件打爆内存）。 */
    private int maxRows = 2_000_000;

    /** 允许的扩展名（小写）。压缩包刻意不在此列。 */
    private List<String> allowedExtensions = new ArrayList<>(List.of("csv", "json", "jsonl", "txt"));

    /** 允许的字符编码（UTF-8 优先；GBK 仅用于已明确声明的情况）。 */
    private List<String> allowedEncodings = new ArrayList<>(List.of("UTF-8", "GBK"));

    /** 解析模板版本：模板结构变更必须递增，已导入批次可据此复算。 */
    private String templateVersion = "kline-csv-v1";

    /** CSV 分隔符（支持逗号/制表/分号）。 */
    private String csvDelimiters = ",;\t";

    /** 是否要求导入前必须 dry-run（安全默认：true，禁止直接入库）。 */
    private boolean requireDryRun = true;

    /** 归档文件保留天数（0 = 永久保留）。 */
    private int retainDays = 0;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getQuarantineDir() {
        return quarantineDir;
    }

    public void setQuarantineDir(String quarantineDir) {
        this.quarantineDir = quarantineDir;
    }

    public long getMaxFileBytes() {
        return maxFileBytes;
    }

    public void setMaxFileBytes(long maxFileBytes) {
        this.maxFileBytes = maxFileBytes;
    }

    public int getMaxRows() {
        return maxRows;
    }

    public void setMaxRows(int maxRows) {
        this.maxRows = maxRows;
    }

    public List<String> getAllowedExtensions() {
        return allowedExtensions;
    }

    public void setAllowedExtensions(List<String> allowedExtensions) {
        this.allowedExtensions = allowedExtensions == null ? new ArrayList<>() : allowedExtensions;
    }

    public List<String> getAllowedEncodings() {
        return allowedEncodings;
    }

    public void setAllowedEncodings(List<String> allowedEncodings) {
        this.allowedEncodings = allowedEncodings == null ? new ArrayList<>() : allowedEncodings;
    }

    public String getTemplateVersion() {
        return templateVersion;
    }

    public void setTemplateVersion(String templateVersion) {
        this.templateVersion = templateVersion;
    }

    public String getCsvDelimiters() {
        return csvDelimiters;
    }

    public void setCsvDelimiters(String csvDelimiters) {
        this.csvDelimiters = csvDelimiters;
    }

    public boolean isRequireDryRun() {
        return requireDryRun;
    }

    public void setRequireDryRun(boolean requireDryRun) {
        this.requireDryRun = requireDryRun;
    }

    public int getRetainDays() {
        return retainDays;
    }

    public void setRetainDays(int retainDays) {
        this.retainDays = retainDays;
    }
}
