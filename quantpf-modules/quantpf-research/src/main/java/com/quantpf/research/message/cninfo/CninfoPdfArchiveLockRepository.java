package com.quantpf.research.message.cninfo;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;

/**
 * 巨潮 PDF 归档的 DB 租约锁（跨实例）。
 *
 * <p>不依赖单机文件锁；租约到期后其他实例可接管。锁表见 V1_64_0。</p>
 */
@Repository
public class CninfoPdfArchiveLockRepository {

    private final JdbcTemplate jdbc;

    public CninfoPdfArchiveLockRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 抢占锁；成功返回 true。 */
    public boolean tryAcquire(String lockName, String owner, LocalDateTime leaseUntilUtc) {
        jdbc.update("""
                INSERT IGNORE INTO quantpf_research_cninfo_pdf_archive_lock
                    (lock_name, owner, locked_until, update_time)
                VALUES (?, NULL, NULL, UTC_TIMESTAMP(3))
                """, lockName);
        int updated = jdbc.update("""
                UPDATE quantpf_research_cninfo_pdf_archive_lock
                   SET owner = ?, locked_until = ?, update_time = UTC_TIMESTAMP(3)
                 WHERE lock_name = ?
                   AND (locked_until IS NULL OR locked_until < UTC_TIMESTAMP(3))
                """, owner, Timestamp.valueOf(leaseUntilUtc), lockName);
        return updated == 1;
    }

    /** 只释放自己持有的锁，避免误释放其他实例的租约。 */
    public void release(String lockName, String owner) {
        jdbc.update("""
                UPDATE quantpf_research_cninfo_pdf_archive_lock
                   SET owner = NULL, locked_until = UTC_TIMESTAMP(3), update_time = UTC_TIMESTAMP(3)
                 WHERE lock_name = ? AND owner = ?
                """, lockName, owner);
    }
}
