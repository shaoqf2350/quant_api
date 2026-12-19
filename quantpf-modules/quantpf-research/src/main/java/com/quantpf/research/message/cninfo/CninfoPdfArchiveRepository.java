package com.quantpf.research.message.cninfo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 巨潮 PDF 归档持久化（只写归档事实表，不触碰消息正文/版本表）。
 *
 * <p>归档行用于证明“真实下载过哪份 PDF”；重复调用按
 * {@code (announcement_id, pdf_sha256)} 幂等，不产生重复证据。</p>
 */
@Repository
public class CninfoPdfArchiveRepository {

    private final JdbcTemplate jdbc;

    public CninfoPdfArchiveRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertRun(long runId, LocalDateTime startedAt, LocalDateTime finishedAt, String status,
                          int scanned, int downloaded, int skipped, int failed, String errorMessage) {
        jdbc.update("""
                INSERT INTO quantpf_research_cninfo_pdf_archive_run
                    (run_id, started_at, finished_at, status, scanned, downloaded, skipped, failed,
                     error_message, create_time)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                """,
            runId, Timestamp.valueOf(startedAt), Timestamp.valueOf(finishedAt), status,
            scanned, downloaded, skipped, failed, truncate(errorMessage, 500));
    }

    public void upsertArchive(long pkId, long runId, ArchiveRecord record) {
        jdbc.update("""
                INSERT INTO quantpf_research_cninfo_pdf_archive
                    (pk_id, run_id, source_code, announcement_id, symbol, org_id, title,
                     disclosure_date, announcement_time, pdf_url, pdf_sha256, pdf_bytes,
                     content_type, local_path, downloaded_at, proof_status, create_time)
                VALUES (?, ?, 'CNINFO', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(3))
                ON DUPLICATE KEY UPDATE
                    run_id = VALUES(run_id),
                    title = VALUES(title),
                    pdf_bytes = VALUES(pdf_bytes),
                    content_type = VALUES(content_type),
                    local_path = VALUES(local_path),
                    downloaded_at = VALUES(downloaded_at),
                    proof_status = VALUES(proof_status)
                """,
            pkId, runId, truncate(record.announcementId(), 32), truncate(record.symbol(), 16),
            truncate(record.orgId(), 64), truncate(record.title(), 500),
            Date.valueOf(record.disclosureDate()), timestamp(record.announcementTimeUtc()),
            truncate(record.pdfUrl(), 1024), truncate(record.pdfSha256(), 64), record.pdfBytes(),
            truncate(record.contentType(), 128), truncate(record.localPath(), 1024),
            Timestamp.valueOf(record.downloadedAtUtc()), record.proofStatus());
    }

    private static Timestamp timestamp(LocalDateTime value) {
        return value == null ? null : Timestamp.valueOf(value);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    /** 一行归档证据。 */
    public record ArchiveRecord(String announcementId, String symbol, String orgId, String title,
                                LocalDate disclosureDate, LocalDateTime announcementTimeUtc,
                                String pdfUrl, String pdfSha256, long pdfBytes, String contentType,
                                String localPath, LocalDateTime downloadedAtUtc, String proofStatus) {
    }
}
