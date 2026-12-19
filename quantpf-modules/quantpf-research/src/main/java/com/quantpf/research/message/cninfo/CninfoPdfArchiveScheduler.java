package com.quantpf.research.message.cninfo;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 巨潮公告 PDF 归档定时器：每 2 小时一次。
 *
 * <p>固定延迟从应用启动后 5 分钟开始；实际间隔可通过
 * {@code quantpf.research.data.cninfo.pdf-archive.interval-ms} 调整。
 * 多实例部署时建议只在一个节点启用（当前为单机个人环境）。</p>
 */
@Component
public class CninfoPdfArchiveScheduler {

    private static final Logger LOG = LoggerFactory.getLogger(CninfoPdfArchiveScheduler.class);

    private final CninfoPdfArchiveService service;

    public CninfoPdfArchiveScheduler(CninfoPdfArchiveService service) {
        this.service = service;
    }

    @Scheduled(
        fixedDelayString = "${quantpf.research.data.cninfo.pdf-archive.interval-ms:7200000}",
        initialDelayString = "${quantpf.research.data.cninfo.pdf-archive.initial-delay-ms:300000}")
    public void archive() {
        try {
            var result = service.runOnce();
            LOG.info("[CNINFO-PDF-ARCHIVE] scheduled run={} status={} downloaded={} skipped={} failed={}",
                result.runId(), result.status(), result.downloaded(), result.skipped(), result.failed());
        } catch (RuntimeException ex) {
            LOG.error("[CNINFO-PDF-ARCHIVE] scheduled failed errorType={}", ex.getClass().getSimpleName());
        }
    }
}
