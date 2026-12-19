package com.quantpf.research.message.cninfo;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 巨潮公告 PDF 归档配置（消息域，个人研究用途）。
 *
 * <p>定时器每 2 小时调用一次内嵌 Python 脚本；脚本只下载官方 PDF、写本地私有目录，
 * 结果写入 {@code quantpf_research_cninfo_pdf_archive_*} 作为真实数据留证。</p>
 */
@Component
@ConfigurationProperties(prefix = "quantpf.research.data.cninfo.pdf-archive")
public class CninfoPdfArchiveProperties {

    /** 归档任务总开关；关闭时不启动脚本、不写 DB。 */
    private boolean enabled = true;

    /** 两次归档之间至少间隔 2 小时（固定延迟）。 */
    private long intervalMs = 2L * 60L * 60L * 1000L;

    /** 应用启动后首次延迟，避免和启动其他任务抢占。 */
    private long initialDelayMs = 5L * 60L * 1000L;

    /** 私有归档目录；默认在用户目录下，不在 git 仓库内。 */
    private String archiveDir = Path.of(System.getProperty("user.home"),
        "quant-private", "cninfo-pdf").toString();

    /** Python 可执行文件；Windows 可配 python.exe 或绝对路径。 */
    private String pythonExecutable = "python";

    /** 打包在 classpath 里的脚本资源。 */
    private String scriptResource = "scripts/cninfo_pdf_archive.py";

    /** 每次归档回看天数。 */
    private int lookbackDays = 3;
    /** 单次每个标的最多下载 PDF 数。 */
    private int maxItems = 20;
    private int pageSize = 30;
    /** 脚本内 PDF 下载最小间隔（秒）。 */
    private long minIntervalSeconds = 3L;
    /** Python 进程超时（分钟）。 */
    private int timeoutMinutes = 10;

    /** DB 租约锁名（多实例共用同一个）。 */
    private String lockName = "cninfo-pdf-archive";
    /** 租约有效期（分钟）；必须大于脚本超时，异常退出后自动过期。 */
    private int lockLeaseMinutes = 15;
    /** 可选覆盖标的（SSE:600519 / SZSE:000002）；空则沿用 CninfoPilotProperties。 */
    private List<String> instruments = new ArrayList<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getIntervalMs() {
        return Math.max(60_000L, intervalMs);
    }

    public void setIntervalMs(long intervalMs) {
        this.intervalMs = intervalMs;
    }

    public long getInitialDelayMs() {
        return Math.max(0L, initialDelayMs);
    }

    public void setInitialDelayMs(long initialDelayMs) {
        this.initialDelayMs = initialDelayMs;
    }

    public String getArchiveDir() {
        return archiveDir;
    }

    public void setArchiveDir(String archiveDir) {
        if (archiveDir == null || archiveDir.isBlank()) {
            throw new IllegalArgumentException("archiveDir 不得为空");
        }
        this.archiveDir = archiveDir;
    }

    public String getPythonExecutable() {
        return pythonExecutable;
    }

    public void setPythonExecutable(String pythonExecutable) {
        if (pythonExecutable == null || pythonExecutable.isBlank()) {
            throw new IllegalArgumentException("pythonExecutable 不得为空");
        }
        this.pythonExecutable = pythonExecutable;
    }

    public String getScriptResource() {
        return scriptResource;
    }

    public void setScriptResource(String scriptResource) {
        if (scriptResource == null || scriptResource.isBlank()) {
            throw new IllegalArgumentException("scriptResource 不得为空");
        }
        this.scriptResource = scriptResource;
    }

    public int getLookbackDays() {
        return Math.max(1, lookbackDays);
    }

    public void setLookbackDays(int lookbackDays) {
        this.lookbackDays = lookbackDays;
    }

    public int getMaxItems() {
        return Math.max(1, maxItems);
    }

    public void setMaxItems(int maxItems) {
        this.maxItems = maxItems;
    }

    public int getPageSize() {
        return Math.min(50, Math.max(1, pageSize));
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    public long getMinIntervalSeconds() {
        return Math.max(0L, minIntervalSeconds);
    }

    public void setMinIntervalSeconds(long minIntervalSeconds) {
        this.minIntervalSeconds = minIntervalSeconds;
    }

    public int getTimeoutMinutes() {
        return Math.max(1, timeoutMinutes);
    }

    public void setTimeoutMinutes(int timeoutMinutes) {
        this.timeoutMinutes = timeoutMinutes;
    }

    public String getLockName() {
        return lockName;
    }

    public void setLockName(String lockName) {
        if (lockName == null || lockName.isBlank()) {
            throw new IllegalArgumentException("lockName 不得为空");
        }
        this.lockName = lockName;
    }

    public int getLockLeaseMinutes() {
        return Math.max(1, lockLeaseMinutes);
    }

    public void setLockLeaseMinutes(int lockLeaseMinutes) {
        this.lockLeaseMinutes = lockLeaseMinutes;
    }

    public List<String> getInstruments() {
        return instruments;
    }

    public void setInstruments(List<String> instruments) {
        this.instruments = instruments == null ? new ArrayList<>() : instruments;
    }
}
