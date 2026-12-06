# 阶段 6 收口：count 保真 + readiness 自条目 + 监控页两列（R24）

> 日期：2026-12-06
> 范围：只做收口；未改 26 条契约、未动阶段 4/5、未碰 SYNTH 数据、未写迁移。

## 1 count 保真（P1）

问题：`READY` 时 `probe.count()` 返回 `null`（`ready(null,null,null,null)`），D0 的 `count` 列在页面上恒为 0，无法区分"有数据"和"没统计"。

| provider | 修改前 | 修改后 |
|---|---|---|
| `MarketCalendarProvider` (D3) | `SELECT 1 … LIMIT 1` → `ready(null,null,null,null)` | `SELECT COUNT(*) … quantpf_calendar_day d JOIN quantpf_calendar_def f` → `ready(min,max,365,null)` |
| `MarketContextProvider` (D5, DENSE) | `SELECT 1 … LIMIT 1` | `COUNT(*) + MIN/MAX(bar_time)`，窗口内 |
| `MarketCorporateActionsProvider` (D4, SPARSE) | `SELECT 1 … LIMIT 1` | `COUNT(*) + MIN/MAX(effective_date)`，`COALESCE(available_at,create_time) <= asOf` |

实测（2026-12-06 09:34，真实接口）：

```text
readiness:   status=READY count=25 coverage=~           reason=
market.bars: status=READY count=15 coverage=2026-11-30~2026-12-04
market.calendar: status=READY count=365 coverage=2026-01-01~2026-12-31
market.context:  status=READY count=6   coverage=2026-11-27~2026-12-04
market.corporate-actions: status=NOT_READY count=0 （无数据源，0 行）
```

棘轮新增（表驱动 26 项）：

```text
EVIDENCE-D09-COUNT READY_CHECKED=9 READY_WITH_NULL=0
```

## 2 readiness 自条目（P2）

`ReadinessProvider`：

- `probe` 由 `notReady("采集器未上线：readiness")` 改为 `ready(null, null, 25L, null)`；
- `count = 25`，语义是"本视图覆盖 D1–D25 共 25 个数据项"；
- `load` 仍抛 `DatasetNotReadyException`：D0 的数据由 readiness 接口整体返回，不存在单数据集切片。

影响：D0 的 `dataStatus` 不再被自条目钉成 `PARTIAL`；26 项全 READY 时可得 `READY`。

```text
EVIDENCE-D0-SELF READY_ACHIEVABLE=true SELF_COUNT=25 DATA_STATUS=READY
```

一致性约定：棘轮 `probe=READY ⇒ load 不得 NOT_READY` 对 D0 例外（D0 是聚合视图，load 必抛），已在用例中显式排除并注释原因。

## 3 监控页两列（阶段 6 DoD §5.10.0 第 11 项）

复用现有 readiness 响应，不新造聚合接口：

| 列 | 取值 | 说明 |
|---|---|---|
| 最近采集时间 | `max(coverage.to)`，排除 `market.calendar`（全年日历）与 `reference.*`（全量快照） | readiness 未暴露采集时间戳，用已有数据集覆盖上界近似，标题中标注"max coverage.to" |
| 会员状态 | `data.source.membership` | 现有配置项原值；无值显示 `—`，不填假值 |

实测：最近采集时间 `2026-12-04`，会员状态 `UNKNOWN`（Tushare 会员未开通的真实回显）。

证据横幅由 `VITE_SHOW_EVIDENCE` 控制，默认 `false`；截图时以 `VITE_SHOW_EVIDENCE=true` 启动 dev server。

## 4 证据

```text
EVIDENCE-UI-AUDIT STATUS=DATA DATASETS=26 READY=9 PARTIAL=0 NOT_READY=17
EVIDENCE-UI-MONITOR STATUS=DATA DQ_OPEN=2 SYNTH_ROWS=2 CALENDAR_COUNT=365
```

截图：`ruoyi-ui/screenshots/data-audit.png`、`ruoyi-ui/screenshots/data-monitor.png`。

直查 SQL 自洽：

```text
quantpf_market_bar                           → 18 行 / 3 标的
pit_version LIKE 'SYNTH-%'                   → 8 行（本轮未改）
DQ-SYNTH-TR-* OPEN                           → 2
```

启动自证：

```text
GET /api/quant/agent/data/v1/health → 200
{"ok":true,"service":"quantpf-agent-data","time":"2026-12-06T01:32:39.494040600Z","version":"V1.3.3"}
```

## 5 未做

- 阶段 7 联调准备（仅清单，不动代码）未开始。
- 阶段 0.5 待回填：TA 证书 SHA-256 指纹、双向白名单 IP。
