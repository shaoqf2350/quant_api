package com.quantpf.marketdata.importdata;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 文件导入报告（P10，dry-run 与正式提交共用同一结构）。
 *
 * <p>设计意图：**先看报告、再决定是否入库**。dry-run 返回的就是这份报告，
 * 使用者据此判断「多少行能进、多少行会被跳过、错在哪一行」；
 * 确认无误后带着 {@code sha256} 再提交一次，服务端校验 hash 一致才写库。</p>
 *
 * @param mode             {@code DRY_RUN} / {@code COMMIT}
 * @param fileName         原始文件名
 * @param extension        小写扩展名
 * @param bytes            文件字节数
 * @param sha256           文件 SHA-256（归档文件名，也是复用的凭据）
 * @param archivedPath     归档文件路径（隔离目录内）
 * @param metaPath         归档伴生元数据（.meta.json）路径
 * @param sourceCode       本次导入声明的来源编码（写入 market_bar.source 前缀）
 * @param timeframe        周期（DAY/WEEK/MONTH）
 * @param adjustFlag       复权口径（none/qfq/hfq）
 * @param templateVersion  模板版本（写入 pit_version）
 * @param turnoverUnit     成交额单位（固定「万元」，随报告下发避免误读）
 * @param encoding         实际使用的字符编码
 * @param totalRows        解析出的数据行总数（含非法行）
 * @param validRows        合法行数
 * @param invalidRows      非法行数
 * @param truncated        是否因超行数上限被截断
 * @param toInsert         预计新增行数
 * @param toSkipExisting   因库内已存在而将跳过的行数
 * @param unknownInstrument 标的未登记的行数
 * @param inserted         实际写入行数（dry-run 恒为 0）
 * @param skipped          实际跳过行数（dry-run 恒为 0）
 * @param failed           写入异常行数（dry-run 恒为 0）
 * @param errors           明细错误（最多 50 条，避免报告过大）
 * @param warnings         非阻断提示（例如多出的列被忽略、行级截断）
 * @param finishedAt       报告生成时间
 */
public record KlineImportReport(String mode, String fileName, String extension, long bytes,
                                String sha256, String archivedPath, String metaPath,
                                String sourceCode, String timeframe, String adjustFlag,
                                String templateVersion, String turnoverUnit, String encoding,
                                int totalRows, long validRows, long invalidRows, boolean truncated,
                                int toInsert, int toSkipExisting, int unknownInstrument,
                                int inserted, int skipped, int failed,
                                List<String> errors, List<String> warnings,
                                LocalDateTime finishedAt) {

    /** 是否可以安全提交（无非法行、无未登记标的、无截断）。 */
    public boolean readyToCommit() {
        return !truncated && invalidRows == 0 && unknownInstrument == 0 && validRows > 0;
    }
}
