package com.quantpf.research.message.cninfo;

import cn.hutool.core.lang.Snowflake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 巨潮公告 PDF 归档编排（消息域）。
 *
 * <p>每 4 小时由 {@link CninfoPdfArchiveScheduler} 调用；实际 HTTP/PDF 下载由内嵌
 * {@code scripts/cninfo_pdf_archive.py} 完成，避免在 Java 里重复实现反爬细节。
 * 本服务只做进程编排、JSON manifest 解析和归档事实入库。</p>
 *
 * <p>边界：不写消息正文/版本表；不接 sink；不启用任务 5；Python 失败只记录
 * FAILED/PARTIAL，不向调用方泄露命令行中的敏感信息（当前命令行无凭证）。</p>
 */
@Service
public class CninfoPdfArchiveService {

    private static final Logger LOG = LoggerFactory.getLogger(CninfoPdfArchiveService.class);
    private static final ZoneId MARKET = ZoneId.of("Asia/Shanghai");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CninfoPdfArchiveProperties properties;
    private final CninfoPilotProperties pilotProperties;
    private final CninfoPdfArchiveRepository repository;
    private final CninfoPdfArchiveLockRepository lockRepository;
    private final Snowflake snowflake;
    private final AtomicBoolean running = new AtomicBoolean(false);

    public CninfoPdfArchiveService(CninfoPdfArchiveProperties properties,
                                   CninfoPilotProperties pilotProperties,
                                   CninfoPdfArchiveRepository repository,
                                   CninfoPdfArchiveLockRepository lockRepository,
                                   Snowflake snowflake) {
        this.properties = properties;
        this.pilotProperties = pilotProperties;
        this.repository = repository;
        this.lockRepository = lockRepository;
        this.snowflake = snowflake;
    }

    public Result runOnce() {
        if (!properties.isEnabled()) {
            return Result.skipped("归档开关关闭");
        }
        if (!running.compareAndSet(false, true)) {
            return Result.skipped("上一轮归档仍在运行");
        }
        long runId = snowflake.nextId();
        LocalDateTime started = LocalDateTime.now(ZoneOffset.UTC);
        String owner = java.util.UUID.randomUUID().toString();
        boolean locked = false;
        int scanned = 0;
        int downloaded = 0;
        int skipped = 0;
        int failed = 0;
        List<String> errors = new ArrayList<>();
        String status = "FAILED";
        try {
            locked = lockRepository.tryAcquire(properties.getLockName(), owner,
                started.plusMinutes(properties.getLockLeaseMinutes()));
            if (!locked) {
                return Result.skipped("另一实例正在运行归档");
            }
            List<String> targets = targets();
            if (targets.isEmpty()) {
                status = "SKIPPED";
                errors.add("未配置归档标的");
            } else {
                Path script = materializeScript();
                for (String target : targets) {
                    String symbol = symbolOf(target);
                    LocalDate end = LocalDate.now(MARKET);
                    LocalDate start = end.minusDays(properties.getLookbackDays() - 1L);
                    ProcessResult process = runScript(script, symbol, start, end);
                    if (process.json() == null) {
                        failed++;
                        errors.add(symbol + ": " + process.error());
                        continue;
                    }
                    JsonNode manifest = process.json();
                    scanned += manifest.path("items").asInt(0);
                    downloaded += manifest.path("downloaded").asInt(0);
                    skipped += manifest.path("skipped").asInt(0);
                    failed += manifest.path("failed").asInt(0);
                    StoreResult stored = storeRecords(runId, manifest.path("records"));
                    failed += stored.failed();
                    if (stored.failed() > 0) {
                        errors.add(symbol + ": 归档行写入失败=" + stored.failed());
                    }
                    if (stored.stored() == 0 && manifest.path("downloaded").asInt(0) == 0
                        && manifest.path("skipped").asInt(0) == 0) {
                        errors.add(symbol + ": manifest 无可入库记录");
                    }
                }
                status = failed > 0 ? (downloaded > 0 || skipped > 0 ? "PARTIAL" : "FAILED")
                    : (scanned == 0 ? "SKIPPED" : "SUCCESS");
            }
        } catch (Exception ex) {
            failed++;
            errors.add(ex.getClass().getSimpleName() + ": " + safeMessage(ex));
            LOG.warn("[CNINFO-PDF-ARCHIVE] runId={} failed: {}", runId, ex.getClass().getSimpleName());
        } finally {
            if (locked) {
                try {
                    lockRepository.release(properties.getLockName(), owner);
                } catch (RuntimeException ex) {
                    LOG.error("[CNINFO-PDF-ARCHIVE] ALERT lock release failed runId={} errorType={}",
                        runId, ex.getClass().getSimpleName());
                }
            }
            running.set(false);
        }

        LocalDateTime finished = LocalDateTime.now(ZoneOffset.UTC);
        String errorText = errors.isEmpty() ? null : String.join("; ", errors);
        try {
            repository.insertRun(runId, started, finished, status, scanned, downloaded, skipped, failed, errorText);
        } catch (RuntimeException ex) {
            LOG.error("[CNINFO-PDF-ARCHIVE] ALERT run header write failed runId={} status={} errorType={}",
                runId, status, ex.getClass().getSimpleName());
            throw new IllegalStateException("归档运行头写入失败 runId=" + runId, ex);
        }
        LOG.info("[CNINFO-PDF-ARCHIVE] runId={} status={} scanned={} downloaded={} skipped={} failed={}",
            runId, status, scanned, downloaded, skipped, failed);
        return new Result(runId, status, scanned, downloaded, skipped, failed, errorText);
    }

    private List<String> targets() {
        List<String> configured = properties.getInstruments();
        if (configured != null && !configured.isEmpty()) {
            return configured;
        }
        return pilotProperties.getInstruments() == null ? List.of() : pilotProperties.getInstruments();
    }

    private static String symbolOf(String target) {
        String value = target == null ? "" : target.trim();
        int colon = value.indexOf(':');
        String symbol = colon >= 0 ? value.substring(colon + 1).trim() : value;
        if (!symbol.matches("\\d{6}")) {
            throw new IllegalArgumentException("归档标的非法：" + target);
        }
        return symbol;
    }

    private Path materializeScript() throws IOException {
        Path dir = Path.of(properties.getArchiveDir()).toAbsolutePath().resolve(".scripts");
        Files.createDirectories(dir);
        Path script = dir.resolve("cninfo_pdf_archive.py");
        ClassPathResource resource = new ClassPathResource(properties.getScriptResource());
        if (!resource.exists()) {
            throw new IllegalStateException("缺少脚本资源：" + properties.getScriptResource());
        }
        byte[] bytes;
        try (var in = resource.getInputStream()) {
            bytes = in.readAllBytes();
        }
        if (!Files.exists(script) || Files.size(script) != bytes.length) {
            Path tmp = Files.createTempFile(dir, "cninfo_pdf_archive", ".part");
            Files.write(tmp, bytes);
            Files.move(tmp, script, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        }
        return script;
    }

    private ProcessResult runScript(Path script, String symbol, LocalDate start, LocalDate end)
        throws IOException, InterruptedException {
        Path dir = Path.of(properties.getArchiveDir()).toAbsolutePath();
        Files.createDirectories(dir);
        Path stdout = Files.createTempFile(dir, "cninfo-pdf-", ".json");
        Path stderr = Files.createTempFile(dir, "cninfo-pdf-", ".err");
        try {
            List<String> command = new ArrayList<>();
            command.add(properties.getPythonExecutable());
            command.add(script.toString());
            command.add("--symbol");
            command.add(symbol);
            command.add("--from");
            command.add(start.toString());
            command.add("--to");
            command.add(end.toString());
            command.add("--out");
            command.add(dir.toString());
            command.add("--limit");
            command.add(Integer.toString(properties.getMaxItems()));
            command.add("--page-size");
            command.add(Integer.toString(properties.getPageSize()));
            command.add("--min-interval");
            command.add(Long.toString(properties.getMinIntervalSeconds()));
            command.add("--json");
            ProcessBuilder builder = new ProcessBuilder(command);
            builder.directory(dir.toFile());
            builder.redirectOutput(stdout.toFile());
            builder.redirectError(stderr.toFile());
            Process process = builder.start();
            boolean done = process.waitFor(properties.getTimeoutMinutes(), TimeUnit.MINUTES);
            if (!done) {
                process.destroyForcibly();
                process.waitFor(10, TimeUnit.SECONDS);
                return new ProcessResult(null, "脚本超时");
            }
            String out = Files.readString(stdout, StandardCharsets.UTF_8).trim();
            String err = Files.readString(stderr, StandardCharsets.UTF_8).trim();
            if (out.isEmpty()) {
                return new ProcessResult(null, "脚本无 JSON 输出; stderr=" + truncate(err, 300));
            }
            JsonNode manifest = JSON.readTree(out);
            if (process.exitValue() != 0 && manifest.path("failed").asInt(0) == 0) {
                return new ProcessResult(manifest, "退出码=" + process.exitValue() + "; stderr=" + truncate(err, 300));
            }
            return new ProcessResult(manifest, null);
        } finally {
            Files.deleteIfExists(stdout);
            Files.deleteIfExists(stderr);
        }
    }

    private StoreResult storeRecords(long runId, JsonNode records) {
        if (!records.isArray()) {
            return new StoreResult(0, 1);
        }
        int stored = 0;
        int failed = 0;
        for (JsonNode row : records) {
            String announcementId = row.path("announcementId").asText("").trim();
            if (announcementId.isEmpty()) {
                failed++;
                continue;
            }
            String hash = row.path("pdfSha256").asText("").trim();
            boolean downloaded = row.path("downloaded").asBoolean(false);
            if (hash.isEmpty()) {
                if (downloaded) {
                    failed++;
                }
                continue;
            }
            String disclosure = row.path("disclosureDate").asText("").trim();
            LocalDate date;
            try {
                date = LocalDate.parse(disclosure);
            } catch (RuntimeException ex) {
                failed++;
                continue;
            }
            long millis = row.path("announcementTime").asLong(0L);
            LocalDateTime sourceTime = millis > 0
                ? LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC) : null;
            LocalDateTime downloadedAt = parseUtc(row.path("downloadedAtUtc").asText(""));
            String proof = downloaded ? "ARCHIVED" : "EXISTING";
            try {
                repository.upsertArchive(snowflake.nextId(), runId,
                    new CninfoPdfArchiveRepository.ArchiveRecord(
                        announcementId,
                        row.path("symbol").asText("").trim(),
                        row.path("orgId").asText("").trim(),
                        row.path("title").asText("").trim(),
                        date,
                        sourceTime,
                        row.path("pdfUrl").asText("").trim(),
                        hash,
                        row.path("pdfBytes").asLong(0L),
                        row.path("contentType").asText("").trim(),
                        row.path("localPath").asText("").trim(),
                        downloadedAt,
                        proof));
                stored++;
            } catch (RuntimeException ex) {
                failed++;
                LOG.warn("[CNINFO-PDF-ARCHIVE] 归档行写入失败 announcementId={} errorType={}",
                    announcementId, ex.getClass().getSimpleName());
            }
        }
        return new StoreResult(stored, failed);
    }

    private static LocalDateTime parseUtc(String text) {
        if (text == null || text.isBlank()) {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
        try {
            return OffsetDateTime.parse(text).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
        } catch (RuntimeException ex) {
            return LocalDateTime.now(ZoneOffset.UTC);
        }
    }

    private static String safeMessage(Exception ex) {
        return truncate(ex.getMessage() == null ? "" : ex.getMessage(), 300);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record ProcessResult(JsonNode json, String error) {
    }

    private record StoreResult(int stored, int failed) {
    }

    public record Result(long runId, String status, int scanned, int downloaded, int skipped,
                         int failed, String error) {
        static Result skipped(String note) {
            return new Result(0L, "SKIPPED", 0, 0, 0, 0, note);
        }
    }
}
