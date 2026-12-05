# D1 补采与换手率分时段补齐记录（2026-12-05，R15）

## 1. D1 个股回灌（BackfillRunner 同一入口）

- 参数：`symbols=000001.SZ`，区间 `20261127..20261204`（最近 6 个交易日）
- 结果：`market_bar` **18 行 / 3 标的 / MIN=2026-11-27 / MAX=2026-12-04**
- 单位口径：`vol×100`（手→股）、`amount×1000`（千元→元），与采集器一致
- 幂等：唯一键命中走更新，`created_at` 保持首次值（T04-17/18/19 覆盖）

```text
600000.SSE  6 行 / 6 交易日
000001.SZSE 6 行 / 6 交易日
000300.SSE  6 行 / 6 交易日
```

## 2. 换手率（daily_basic，1 次/小时）

| 交易日期 | 结果 |
|---|---|
| 2026-12-04 | 已补（5578 行返回，个股 2 行更新，D1 单日 PARTIAL→READY） |
| 2026-12-03 | **40203：当前小时槽位已用**，等下一整点，未重试 |
| 2026-11-30 / 12-01 / 12-02 | 待补（每小时一次） |

```text
EVIDENCE-D1-TR DATE=20261203 ROWS=0 UPDATED=0 at=2026-12-05T19:07:40+08:00 code=40203 msg=抱歉，您访问接口(daily_basic)频率超限(1次/小时)…
```

## 3. 探针口径（§5.6.4）

- 窗口：`TradingDayWindow.lastN(CN_A_SHARE, N=backfill-days)`，与 `CollectorJob.startDate()` 同实现
- 缺值：`LEFT JOIN quantpf_instrument`，只统计 `asset_class='STOCK'` 的 `turnover_rate` / `volume_ratio`
- 实测（analysisDate=2026-12-04）：

```text
EVIDENCE-T04-22 STOCK_MISSING=5 INDEX_ROWS=5 STATUS=PARTIAL COUNT=12
EVIDENCE-T04-20 ANCHOR=2026-09-28 NATURAL_FROM=2026-10-02 PROBE_COUNT=1
EVIDENCE-T04-21 ANALYSIS_DATE=2026-12-14 WINDOW_FROM=2026-12-08 NATURAL_5D=2026-12-09
```

## 4. 待办

1. 19:05 起每个小时窗口补一天 `daily_basic`（11-30、12-01、12-02、12-03 共 4 次），补齐后 D1 应转 `READY`。
2. 全量回归仍会抹掉 3 行真实样本（000001 的 12-01/02/03），需继续定位并改成 pk 隔离（本轮已把 D05/D06/D07/D08/T03 全部改为 pk 级清理，仍有残留来源）。
