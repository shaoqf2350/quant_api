package com.quantpf.research.message.cninfo;

import cn.hutool.core.lang.Snowflake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 巨潮公告采集编排（设计 §3.1 / §4.1）。
 *
 * <p>顺序不可换：开关 → 来源 → FETCH 许可 → 取页 → STORE 许可 → 单条事务落库。
 * 任何一步不满足都显式记录原因，绝不静默当成功。</p>
 */
@Service
public class CninfoAnnouncementCollector {

    private static final Logger LOG = LoggerFactory.getLogger(CninfoAnnouncementCollector.class);
    private static final String SOURCE_CODE = "CNINFO";
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");

    private final CninfoPilotProperties properties;
    private final CninfoAnnouncementClient client;
    private final SourceAnnouncementRepository repository;
    private final MessageSourcePolicyService policies;
    private final Snowflake snowflake;
    private final TransactionTemplate transaction;

    public CninfoAnnouncementCollector(CninfoPilotProperties properties, CninfoAnnouncementClient client,
                                       SourceAnnouncementRepository repository,
                                       MessageSourcePolicyService policies, Snowflake snowflake,
                                       PlatformTransactionManager transactionManager) {
        this.properties = properties;
        this.client = client;
        this.repository = repository;
        this.policies = policies;
        this.snowflake = snowflake;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * 执行一轮采集。
     *
     * @param until 采集窗口终点（市场本地日，含当天）；空则今天
     * @param symbols 覆盖标的（可空，空则用配置）
     */
    public Result collect(LocalDate until, List<String> symbols) {
        String runId = "CNINFO-" + snowflake.nextId();
        LocalDate end = until == null ? LocalDate.now(MARKET_ZONE) : until;
        if (!properties.isCollectEnabled()) {
            return Result.skipped(runId, end, "采集开关关闭");
        }
        Optional<Long> sourceId = repository.sourceId(SOURCE_CODE);
        if (sourceId.isEmpty()) {
            return Result.skipped(runId, end, "数据源未登记：CNINFO");
        }
        Optional<MessageSourcePolicyService.Policy> policy = policies.active(sourceId.get());
        if (!policies.canFetch(policy)) {
            return Result.skipped(runId, end, "缺少 FETCH 许可或已过期");
        }
        List<String> targets = symbols == null || symbols.isEmpty() ? properties.getInstruments() : symbols;
        if (targets == null || targets.isEmpty()) {
            return Result.skipped(runId, end, "未配置试点标的");
        }
        int fetched = 0;
        int created = 0;
        int updated = 0;
        int duplicates = 0;
        int conflicts = 0;
        int rejected = 0;
        List<String> failures = new ArrayList<>();
        for (String target : targets) {
            Optional<CninfoAnnouncementClient.PilotInstrument> instrument = client.resolve(target);
            if (instrument.isEmpty()) {
                rejected++;
                failures.add(target + ":标的不受支持");
                continue;
            }
            LocalDate from = end.minusDays(properties.getWindowDays() - 1L);
            try {
                for (int pageNum = 1; pageNum <= properties.getMaxPages(); pageNum++) {
                    CninfoAnnouncementClient.Page page = client.fetchPage(instrument.get(), from, end, pageNum);
                    if (page.items().isEmpty()) {
                        break;
                    }
                    for (CninfoAnnouncement item : page.items()) {
                        fetched++;
                        if (!policies.canStore(policy)) {
                            rejected++;
                            continue;
                        }
                        switch (store(item, sourceId.get(), policy.get(), runId)) {
                            case CREATED -> created++;
                            case UPDATED -> updated++;
                            case DUPLICATE -> duplicates++;
                            case CONFLICT -> conflicts++;
                        }
                        sleepQuietly();
                    }
                    if (page.items().size() < properties.getPageSize()) {
                        break;
                    }
                    if (pageNum == properties.getMaxPages()) {
                        failures.add(target + ":页数达上限，窗口未采完");
                        LOG.warn("[{}] 巨潮页数达上限 target={} 未采完，需缩小窗口补跑", runId, target);
                    }
                }
            } catch (CninfoAnnouncementClient.ThrottledException ex) {
                failures.add(target + ":限流，顺延下一轮");
                LOG.warn("[{}] 巨潮限流，本轮停止该标的：{}", runId, target);
            } catch (RuntimeException ex) {
                failures.add(target + ":" + ex.getClass().getSimpleName());
                LOG.warn("[{}] 巨潮采集失败 target={} err={}", runId, target, ex.getMessage());
            }
        }
        Result result = new Result(runId, end, fetched, created, updated, duplicates, conflicts, rejected, failures, null);
        LOG.info("[{}] 巨潮采集结束 windowEnd={} fetched={} created={} updated={} duplicate={} conflict={} rejected={} fail={}",
            runId, end, fetched, created, updated, duplicates, conflicts, rejected, failures.size());
        return result;
    }

    private Outcome store(CninfoAnnouncement item, long sourceId, MessageSourcePolicyService.Policy policy,
                          String runId) {
        String hash = repository.evidenceHash(item);
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        Long actor = policy.reviewedBy();
        if (actor == null) {
            throw new IllegalStateException("策略缺少审批人，拒绝写入来源消息");
        }
        Optional<Long> existing = repository.findMessageId(sourceId, item.externalId());
        if (existing.isPresent()) {
            long messageId = existing.get();
            Optional<SourceAnnouncementRepository.LatestVersion> latest = repository.latestVersion(messageId);
            if (latest.isEmpty()) {
                throw new IllegalStateException("来源消息缺发布版本，需人工隔离：" + messageId);
            }
            SourceAnnouncementRepository.LatestVersion current = latest.get();
            if (current.contentHash().equals(hash)) {
                fillContentIfMissing(item, messageId, actor, nowUtc);
                return Outcome.DUPLICATE;
            }
            LocalDateTime sourceTime = LocalDateTime.ofInstant(item.publishedAtUtc(), ZoneOffset.UTC);
            if (sourceTime.isBefore(current.availableAt())) {
                LOG.warn("[{}] 历史回灌与现版冲突，保留现版 messageId={} externalId={}", runId, messageId, item.externalId());
                return Outcome.CONFLICT;
            }
            int nextVersion = current.versionNo() + 1;
            String payload = repository.versionPayload(item, nextVersion, hash);
            Long stored = transaction.execute(status -> {
                long versionId = snowflake.nextId();
                repository.insertVersion(versionId, messageId, nextVersion, payload, hash, nowUtc, nowUtc,
                    actor, "cninfo-pilot 修订");
                if (item.detailUrl() != null) {
                    repository.insertReference(snowflake.nextId(), versionId, 1, "REFERENCE", item.detailUrl(),
                        "巨潮公告详情", evidence(item), actor, nowUtc);
                }
                if (item.attachmentUrl() != null) {
                    repository.insertReference(snowflake.nextId(), versionId, 2, "REFERENCE", item.attachmentUrl(),
                        "巨潮公告附件", evidence(item), actor, nowUtc);
                }
                int moved = repository.advancePointer(messageId, current.versionNo(), nextVersion, hash);
                if (moved != 1) {
                    throw new IllegalStateException("发布指针并发冲突，已回滚");
                }
                return versionId;
            });
            if (stored == null) {
                throw new IllegalStateException("版本事务未执行");
            }
            return Outcome.UPDATED;
        }
        Optional<Long> instrumentId = repository.instrumentId(venueOf(item.symbol()), item.symbol());
        if (instrumentId.isEmpty()) {
            throw new IllegalStateException("本地无唯一标的，拒绝挂个股：" + item.symbol());
        }
        String payload = repository.versionPayload(item, 1, hash);
        LocalDateTime msgTime = LocalDateTime.ofInstant(item.publishedAtUtc(), ZoneOffset.UTC);
        long messageId = snowflake.nextId();
        transaction.executeWithoutResult(status -> {
            long snapshotId = repository.insertSnapshot(sourceId, item.externalId(), hash, msgTime, nowUtc,
                snowflake.nextId());
            long msgCodeSeed = snowflake.nextId();
            repository.insertMessage(messageId, repository.nextMsgCode(msgCodeSeed), item.externalId(), item.title(),
                item.detailUrl(), msgTime, nowUtc, sourceId, snapshotId, actor);
            long versionId = snowflake.nextId();
            repository.insertVersion(versionId, messageId, 1, payload, hash, nowUtc, nowUtc, actor,
                "cninfo-pilot 首次采集");
            if (item.detailUrl() != null) {
                repository.insertReference(snowflake.nextId(), versionId, 1, "REFERENCE", item.detailUrl(),
                    "巨潮公告详情", evidence(item), actor, nowUtc);
            }
            if (item.attachmentUrl() != null) {
                repository.insertReference(snowflake.nextId(), versionId, 2, "REFERENCE", item.attachmentUrl(),
                    "巨潮公告附件", evidence(item), actor, nowUtc);
            }
        repository.insertTicker(snowflake.nextId(), versionId, instrumentId.get(), item.symbol(),
                "PRIMARY", actor, nowUtc);
            int bound = repository.publishFirstVersion(messageId, 1);
            if (bound != 1) {
                throw new IllegalStateException("首版本转发布失败（疑似并发），已回滚");
            }
        });
        // 事务外下载官方 PDF 并抽取正文，失败不影响已入库的公告。
        fillContentIfMissing(item, messageId, actor, nowUtc);
        return Outcome.CREATED;
    }

    /**
     * 正文补齐：已有正文则跳过；下载 PDF → 抽取文本 → 写入 detail。
     * 失败只 WARN，正文为空的公告仍可正常列表/详情展示（页面会提示打开原文）。
     */
    private void fillContentIfMissing(CninfoAnnouncement item, long messageId, Long actor,
                                      LocalDateTime nowUtc) {
        try {
            if (item.attachmentUrl() == null || repository.content(messageId) != null) {
                return;
            }
            byte[] pdf = client.downloadPdf(item.attachmentUrl());
            String text = CninfoPdfTextExtractor.extract(pdf);
            if (text == null) {
                LOG.warn("公告 PDF 正文为空或无法抽取 messageId={}", messageId);
                return;
            }
            repository.saveContent(messageId, text, actor, nowUtc);
            LOG.info("公告正文已保存 messageId={} chars={}", messageId, text.length());
        } catch (RuntimeException ex) {
            LOG.warn("公告正文补齐失败 messageId={} err={}", messageId, ex.getMessage());
        }
    }

    private static String venueOf(String symbol) {
        if (symbol.startsWith("6")) {
            return "SSE";
        }
        return "SZSE";
    }

    private static String evidence(CninfoAnnouncement item) {
        return "{\"policy\":\"CNINFO_PILOT\",\"externalId\":\"" + item.externalId()
            + "\",\"disclosureDate\":\"" + item.disclosureDate()
            + "\",\"timePrecision\":\"" + item.timePrecision() + "\"}";
    }

    private void sleepQuietly() {
        long millis = properties.getMinIntervalMillis();
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("采集被中断", ex);
        }
    }

    private enum Outcome {
        CREATED, UPDATED, DUPLICATE, CONFLICT
    }

    /**
     * 一轮采集结果。
     *
     * @param note 未执行原因；执行过则为 null
     */
    public record Result(String runId, LocalDate windowEnd, int fetched, int created, int updated,
                         int duplicates, int conflicts, int rejected, List<String> failures, String note) {

        static Result skipped(String runId, LocalDate end, String note) {
            return new Result(runId, end, 0, 0, 0, 0, 0, 0, List.of(), note);
        }
    }
}
