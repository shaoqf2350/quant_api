package com.quantpf.marketdata.importdata;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 行情文件导入服务（P10）：Excel(.xlsx) / CSV / JSON 手工导入通道。
 *
 * <h3>为什么需要这条通道</h3>
 * <p>不是所有数据都能自动抓：交易所偶尔改版、某些品种只在付费终端提供、
 * 以及对方明确禁止程序化访问。手工文件导入是「最后一公里」的兜底，
 * 让人工整理的数据也能进入血缘体系（有 source、有模板版本、有归档 hash）。</p>
 *
 * <h3>两条硬规则</h3>
 * <ol>
 *   <li><b>先 dry-run 后提交</b>：{@code requireDryRun=true}（默认）时，提交请求必须带上
 *       与本次文件一致的 {@code sha256} 作为「已看过报告」的凭据，防止把未经检查的文件一把写进库。</li>
 *   <li><b>不猜任何元数据</b>：来源、周期、复权口径、模板版本必须由请求显式给出；
 *       文件里即使写了这些也**忽略**——文件内容不可信，只能作为数据行。</li>
 * </ol>
 *
 * <h3>口径</h3>
 * <p>成交额统一「万元」（{@link KlineImportTemplate#TURNOVER_UNIT}），导入**不做任何换算**；
 * 文件名里的「元」不会被采信。若使用者填的是元，导入后数值会大 10000 倍——
 * 这一点在 dry-run 报告的 {@code turnoverUnit} 与页面提示中双重标注。</p>
 *
 * <h3>幂等</h3>
 * <p>与采集链路一致：{@code (instrument_id, timeframe, bar_time)} 已存在即**跳过**，
 * 不覆盖库内任何既有行（包括原生来源与已审核数据）。因此重复导入同一文件是安全的，
 * 结果恒为「全部已存在、新增 0」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KlineFileImportService {

    /** 单批 IN 查询数量（详设 §6.4 规则 7：每 600 个一批）。 */
    private static final int IN_BATCH = 600;

    /** 报告里保留的错误明细上限。 */
    private static final int MAX_ERRORS = 50;

    /** 允许的周期。 */
    private static final Set<String> ALLOWED_TIMEFRAMES = Set.of("DAY", "WEEK", "MONTH");

    /** 允许的复权口径。 */
    private static final Set<String> ALLOWED_ADJUST = Set.of("none", "qfq", "hfq");

    private final KlineImportProperties properties;
    private final KlineFileParser parser;
    private final InstrumentMapper instrumentMapper;
    private final MarketBarMapper marketBarMapper;
    private final Snowflake snowflake;

    /**
     * 导入请求元数据（全部来自 HTTP 请求，不从文件读取）。
     *
     * @param sourceCode      来源编码（如 BROKER_CSV / WIND_EXPORT），会写入 source 字段
     * @param timeframe       DAY / WEEK / MONTH
     * @param adjustFlag      none / qfq / hfq
     * @param templateVersion 模板版本；为空则取配置默认值
     * @param encoding        UTF-8 / GBK（仅 CSV/JSON）
     * @param delimiter       CSV 分隔符；为空自动识别
     * @param dryRun          true=只看报告不入库
     * @param expectSha256    提交时必填：与 dry-run 报告一致的 sha256（requireDryRun=true 时强制）
     */
    public record Command(String sourceCode, String timeframe, String adjustFlag,
                          String templateVersion, String encoding, String delimiter,
                          boolean dryRun, String expectSha256) {
    }

    /**
     * 执行一次导入（dry-run 或提交）。
     *
     * <p>事务说明：注解放在本**公开**方法上——自调用（同类内部方法互调）不会经过 Spring 代理，
     * 把 {@code @Transactional} 标在私有/内部方法上是无效的（实测踩坑，见落地记录）。
     * 事务内逐行 catch 单行异常，保证「一行坏不拖累整批」，同时整批仍是一个原子提交单元。</p>
     *
     * @param cmd      请求元数据
     * @param bytes    文件内容
     * @param fileName 原始文件名（仅用于取扩展名与报告）
     */
    @Transactional(rollbackFor = Exception.class)
    public KlineImportReport importFile(Command cmd, byte[] bytes, String fileName) {
        Objects.requireNonNull(cmd, "导入参数不能为空");
        if (!properties.isEnabled()) {
            throw new ServiceException("文件导入通道已关闭（quantpf.marketdata.file-import.enabled=false）");
        }
        if (bytes == null || bytes.length == 0) {
            throw new ServiceException("文件内容为空");
        }
        if (bytes.length > properties.getMaxFileBytes()) {
            throw new ServiceException("文件超过大小上限：" + bytes.length + " > " + properties.getMaxFileBytes()
                + " 字节（可由 quantpf.marketdata.file-import.max-file-bytes 调整）");
        }
        String ext;
        try {
            ext = KlineImportTemplate.resolveExtension(fileName);
        } catch (IllegalArgumentException ex) {
            throw new ServiceException(ex.getMessage());
        }
        String sourceCode = requireMeta(cmd.sourceCode(), "来源编码 sourceCode");
        String timeframe = requireEnum(cmd.timeframe(), "周期 timeframe", ALLOWED_TIMEFRAMES);
        String adjustFlag = requireEnum(cmd.adjustFlag(), "复权口径 adjustFlag", ALLOWED_ADJUST);
        String templateVersion = cmd.templateVersion() == null || cmd.templateVersion().isBlank()
            ? properties.getTemplateVersion() : cmd.templateVersion().trim();
        String encoding = cmd.encoding() == null || cmd.encoding().isBlank() ? "UTF-8" : cmd.encoding().trim();
        if (!properties.getAllowedEncodings().stream().anyMatch(e -> e.equalsIgnoreCase(encoding))) {
            throw new ServiceException("不支持的字符编码 " + encoding + "（允许 " + properties.getAllowedEncodings() + "）");
        }
        String sha256 = sha256Hex(bytes);
        // 提交前必须证明「看过报告」：hash 必须与 dry-run 时一致
        if (!cmd.dryRun() && properties.isRequireDryRun()) {
            String expect = cmd.expectSha256();
            if (expect == null || expect.isBlank()) {
                throw new ServiceException("按配置必须先 dry-run：提交请带上 dry-run 报告里的 sha256");
            }
            if (!expect.trim().equalsIgnoreCase(sha256)) {
                throw new ServiceException("文件与 dry-run 时的不是同一份（sha256 不一致），请重新 dry-run");
            }
        }
        Path[] archived = archive(bytes, sha256, ext, cmd, fileName);

        KlineFileParser.ParseResult parsed;
        try {
            parsed = parser.parse(bytes, ext, encoding, cmd.delimiter(), properties.getMaxRows());
        } catch (IllegalArgumentException ex) {
            throw new ServiceException(ex.getMessage());
        }

        List<String> warnings = new ArrayList<>();
        if (parsed.truncated()) {
            warnings.add("已达行数上限 " + properties.getMaxRows() + "，后面的行未被读取（不静默丢弃，但不会入库）");
        }
        if (KlineImportTemplate.isExcel(ext)) {
            warnings.add("XLSX 仅读取第一个工作表；其余工作表内容未导入");
        }
        warnings.add("成交额单位固定「万元」，导入不做换算（原始口径问题不由本通道猜测）");

        // 标的解析：一次 IN 查询（分批 600）
        Map<String, Long> codeToId = resolveInstruments(parsed.rows());
        List<KlineImportRow> rows = parsed.rows();
        List<KlineImportRow> usable = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int unknownInstrument = 0;
        for (KlineImportRow r : rows) {
            if (!r.valid()) {
                addError(errors, "第 " + r.lineNo() + " 行：" + r.error());
                continue;
            }
            if (!codeToId.containsKey(r.instrumentCode())) {
                unknownInstrument++;
                addError(errors, "第 " + r.lineNo() + " 行：标的不存在 " + r.instrumentCode()
                    + "（请先在 quantpf_instrument 登记）");
                continue;
            }
            usable.add(r);
        }

        // 已存在判定：按 (instrument_id, timeframe, bar_time) 预查
        Set<String> existingKeys = loadExistingKeys(usable, codeToId, timeframe);
        List<KlineImportRow> toInsert = new ArrayList<>();
        int skipExisting = 0;
        for (KlineImportRow r : usable) {
            String key = codeToId.get(r.instrumentCode()) + "|" + r.tradeDate();
            if (existingKeys.contains(key)) {
                skipExisting++;
            } else {
                toInsert.add(r);
            }
        }

        int inserted = 0;
        int failed = 0;
        if (!cmd.dryRun()) {
            if (!errors.isEmpty() || unknownInstrument > 0) {
                throw new ServiceException("存在非法行或未登记标的，拒绝入库。请先看 dry-run 报告修正文件"
                    + "（非法/未登记共 " + (parsed.invalidCount() + unknownInstrument) + " 行）");
            }
            WriteOutcome outcome = writeRows(toInsert, codeToId, timeframe, adjustFlag, sourceCode,
                templateVersion, ext);
            inserted = outcome.inserted();
            failed = outcome.failed();
            for (String e : outcome.errors()) {
                addError(errors, e);
            }
        }

        LocalDateTime finishedAt = LocalDateTime.now(ZoneOffset.UTC);
        KlineImportReport report = new KlineImportReport(
            cmd.dryRun() ? "DRY_RUN" : "COMMIT", fileName, ext, bytes.length, sha256,
            archived[0] == null ? null : archived[0].toString(),
            archived[1] == null ? null : archived[1].toString(),
            sourceCode, timeframe, adjustFlag, templateVersion, KlineImportTemplate.TURNOVER_UNIT,
            encoding, rows.size(), parsed.validCount(), parsed.invalidCount(), parsed.truncated(),
            toInsert.size(), skipExisting, unknownInstrument, inserted, skipExisting, failed,
            errors, warnings, finishedAt);
        log.info("文件导入完成 mode={} file={} sha256={} source={} timeframe={} adjust={} 解析={} 有效={} 非法={} "
                + "将新增={} 已存在={} 未登记={} 实际新增={} 失败={}",
            report.mode(), fileName, sha256.substring(0, 12), sourceCode, timeframe, adjustFlag,
            report.totalRows(), report.validRows(), report.invalidRows(), report.toInsert(),
            skipExisting, unknownInstrument, inserted, failed);
        return report;
    }

    // ------------------------------------------------------------ 归档

    /**
     * 归档到隔离目录：文件名即 SHA-256，原文件不覆盖；并写一份 .meta.json 存证。
     *
     * <p>归档失败**不阻断**导入流程（目录不可写时给出 null 路径），但会记 WARN——
     * 宁可丢归档也不让使用者的数据进不来；反之若让归档失败导致整批失败，代价更大。</p>
     */
    private Path[] archive(byte[] bytes, String sha256, String ext, Command cmd, String fileName) {
        Path target = null;
        Path meta = null;
        try {
            Path dir = Paths.get(properties.getQuarantineDir());
            Files.createDirectories(dir);
            target = dir.resolve(sha256 + "." + ext);
            if (!Files.exists(target)) {
                Files.write(target, bytes, StandardOpenOption.CREATE_NEW);
            }
            meta = dir.resolve(sha256 + ".meta.json");
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("fileName", fileName);
            m.put("sha256", sha256);
            m.put("bytes", bytes.length);
            m.put("extension", ext);
            m.put("sourceCode", cmd.sourceCode());
            m.put("timeframe", cmd.timeframe());
            m.put("adjustFlag", cmd.adjustFlag());
            m.put("templateVersion", cmd.templateVersion());
            m.put("turnoverUnit", KlineImportTemplate.TURNOVER_UNIT);
            m.put("mode", cmd.dryRun() ? "DRY_RUN" : "COMMIT");
            m.put("archivedAt", LocalDateTime.now(ZoneOffset.UTC).toString());
            Files.writeString(meta, toJson(m), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException | RuntimeException ex) {
            log.warn("文件归档失败（不阻断导入）：dir={} 原因={}", properties.getQuarantineDir(), ex.getMessage());
            return new Path[]{null, null};
        }
        return new Path[]{target, meta};
    }

    private static String toJson(Map<String, Object> m) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(escape(e.getKey())).append("\":");
            Object v = e.getValue();
            if (v == null) {
                sb.append("null");
            } else if (v instanceof Number || v instanceof Boolean) {
                sb.append(v);
            } else {
                sb.append('"').append(escape(String.valueOf(v))).append('"');
            }
        }
        return sb.append('}').toString();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // -------------------------------------------------- 标的与已存在行

    /** 按代码批量查标的（分批 600），返回 code → id。 */
    private Map<String, Long> resolveInstruments(List<KlineImportRow> rows) {
        Set<String> codes = new HashSet<>();
        for (KlineImportRow r : rows) {
            if (r.instrumentCode() != null && !r.instrumentCode().isBlank()) {
                codes.add(r.instrumentCode());
            }
        }
        Map<String, Long> out = new HashMap<>();
        List<String> list = new ArrayList<>(codes);
        for (int i = 0; i < list.size(); i += IN_BATCH) {
            List<String> part = list.subList(i, Math.min(i + IN_BATCH, list.size()));
            List<InstrumentEntity> found = instrumentMapper.selectList(
                new LambdaQueryWrapper<InstrumentEntity>().in(InstrumentEntity::getInstrumentCode, part));
            for (InstrumentEntity e : found) {
                out.put(e.getInstrumentCode(), e.getId());
            }
        }
        return out;
    }

    /** 预查已存在的 (instrument_id|trade_date) 组合，避免逐行查库。 */
    private Set<String> loadExistingKeys(List<KlineImportRow> rows, Map<String, Long> codeToId, String timeframe) {
        Set<String> keys = new HashSet<>();
        if (rows.isEmpty()) {
            return keys;
        }
        LocalDate min = rows.stream().map(KlineImportRow::tradeDate).filter(Objects::nonNull)
            .min(Comparator.naturalOrder()).orElse(null);
        LocalDate max = rows.stream().map(KlineImportRow::tradeDate).filter(Objects::nonNull)
            .max(Comparator.naturalOrder()).orElse(null);
        if (min == null || max == null) {
            return keys;
        }
        Set<Long> ids = new HashSet<>();
        for (KlineImportRow r : rows) {
            Long id = codeToId.get(r.instrumentCode());
            if (id != null) {
                ids.add(id);
            }
        }
        List<Long> idList = new ArrayList<>(ids);
        for (int i = 0; i < idList.size(); i += IN_BATCH) {
            List<Long> part = idList.subList(i, Math.min(i + IN_BATCH, idList.size()));
            List<MarketBar> exist = marketBarMapper.selectList(new LambdaQueryWrapper<MarketBar>()
                .in(MarketBar::getInstrumentId, part)
                .eq(MarketBar::getTimeframe, timeframe)
                .ge(MarketBar::getBarTime, min.atStartOfDay())
                .le(MarketBar::getBarTime, max.atStartOfDay()));
            for (MarketBar b : exist) {
                keys.add(b.getInstrumentId() + "|" + b.getBarTime().toLocalDate());
            }
        }
        return keys;
    }

    // ------------------------------------------------------------ 写入

    private record WriteOutcome(int inserted, int failed, List<String> errors) {
    }

    /** 逐行写入（跳过语义已在调用方完成）；单行异常不中断整批，计入 failed。 */
    @Transactional(rollbackFor = Exception.class)
    protected WriteOutcome writeRows(List<KlineImportRow> rows, Map<String, Long> codeToId, String timeframe,
                                     String adjustFlag, String sourceCode, String templateVersion, String ext) {
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        String source = "IMPORT_" + ext.toUpperCase(Locale.ROOT) + ":" + sourceCode;
        int inserted = 0;
        int failed = 0;
        List<String> errors = new ArrayList<>();
        for (KlineImportRow r : rows) {
            Long instrumentId = codeToId.get(r.instrumentCode());
            MarketBar e = new MarketBar();
            e.setId(snowflake.nextId());
            e.setInstrumentId(instrumentId);
            e.setTimeframe(timeframe);
            e.setBarTime(r.tradeDate().atStartOfDay());
            e.setOpenPrice(r.open());
            e.setHighPrice(r.high());
            e.setLowPrice(r.low());
            e.setClosePrice(r.close());
            e.setVolume(r.volume());
            // 成交额原样写入（全系统统一「万元」），不做元/万元换算
            e.setTurnover(r.turnover());
            e.setOpenInterest(r.openInterest());
            e.setSettlementPrice(r.settlementPrice());
            e.setSource(source);
            e.setPitVersion(templateVersion);
            e.setAdjustFlag(adjustFlag);
            e.setCreatedAt(nowUtc);
            e.setAvailableAt(nowUtc);
            try {
                marketBarMapper.insert(e);
                inserted++;
            } catch (org.springframework.dao.DuplicateKeyException ex) {
                // 并发下可能出现「预查时不存在、插入时已存在」，按跳过处理而非失败
                failed++;
                addError(errors, "第 " + r.lineNo() + " 行：入库冲突（同标的同周期同交易日已存在）");
            } catch (RuntimeException ex) {
                failed++;
                addError(errors, "第 " + r.lineNo() + " 行：写入失败 " + ex.getClass().getSimpleName());
            }
        }
        return new WriteOutcome(inserted, failed, errors);
    }

    // ------------------------------------------------------------ 工具

    private static void addError(List<String> errors, String msg) {
        if (errors.size() < MAX_ERRORS) {
            errors.add(msg);
        }
    }

    static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("JVM 不支持 SHA-256", ex);
        }
    }

    private static String requireMeta(String v, String label) {
        if (v == null || v.isBlank()) {
            throw new ServiceException("缺少必填元数据：" + label + "（不猜默认值）");
        }
        return v.trim();
    }

    private static String requireEnum(String v, String label, Set<String> allowed) {
        String s = requireMeta(v, label);
        // 大小写宽容：DAY/day 都接受，但返回值统一用 allowed 里的标准写法
        for (String candidate : allowed) {
            if (candidate.equalsIgnoreCase(s)) {
                return candidate;
            }
        }
        throw new ServiceException(label + " 取值非法：" + v + "（允许 " + allowed + "）");
    }

    /** 供前端「模板样例」使用。 */
    public Map<String, Object> templateInfo() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("templateVersion", properties.getTemplateVersion());
        m.put("header", KlineImportTemplate.HEADER_SAMPLE);
        m.put("requiredColumns", KlineImportTemplate.REQUIRED_COLUMNS);
        m.put("optionalColumns", KlineImportTemplate.OPTIONAL_COLUMNS);
        m.put("supportedExtensions", KlineImportTemplate.SUPPORTED_EXTENSIONS);
        m.put("blockedExtensions", KlineImportTemplate.BLOCKED_EXTENSIONS);
        m.put("turnoverUnit", KlineImportTemplate.TURNOVER_UNIT);
        m.put("maxFileBytes", properties.getMaxFileBytes());
        m.put("maxRows", properties.getMaxRows());
        m.put("requireDryRun", properties.isRequireDryRun());
        m.put("allowedEncodings", properties.getAllowedEncodings());
        m.put("quarantineDir", properties.getQuarantineDir());
        return m;
    }

    /** 保留精度工具：供测试断言使用（不做舍入策略之外的处理）。 */
    static BigDecimal sameScale(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros();
    }
}
