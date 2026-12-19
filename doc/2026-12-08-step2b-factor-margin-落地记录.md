# 2026-12-08 Step 2B（任务 T3）技术因子与安全边际三段式筛选落地记录

## 0. 元信息
- **关联设计文档**：`D:\workspace\quant\doc\QuantPF一期菜单重构与核心能力补齐详细设计方案.md`（REQ-06、REQ-07、任务 T3）
- **目标仓库**：`D:\workspace\quant\quant_api`、`D:\workspace\quant\quant_plus-ui`

## 1. 改动文件清单
### 后端（`quant_api`）
| 操作 | 文件路径 | 说明 |
|---|---|---|
| 新增 | `quantpf-modules/quantpf-research/src/main/java/com/quantpf/research/factor/DailyFactorCalculator.java` | 纯函数日线因子计算器：MA5/10/20/60、MACD(12,26,9)、KDJ(9,3,3)；窗口不足严格返回 `null`。 |
| 新增 | `quantpf-modules/quantpf-research/src/main/java/com/quantpf/research/factor/MarginOfSafetyEvaluator.java` | 安全边际三段式评估引擎：① PE 历史分位 < 30% & 股息率 > 3%；② PE < 主行业中位数；样本不足/股息率空/行业缺失判 `DEFER`。 |
| 新增 | `quantpf-modules/quantpf-research/src/test/java/com/quantpf/research/factor/DailyFactorCalculatorTest.java` | 覆盖窗口不足 `NULL` 断言与 60 日全指标计算断言。 |
| 新增 | `quantpf-modules/quantpf-research/src/test/java/com/quantpf/research/factor/MarginOfSafetyEvaluatorTest.java` | 覆盖 `PASS` / 高于行业中位数 `REJECT` / 股息率不足 `REJECT` / 亏损股 `REJECT` / 历史样本不足 `DEFER` / 同行业样本不足 `DEFER` 全部 6 场景。 |
| 新增 | `ruoyi-admin/src/main/java/com/quantpf/web/controller/QuantpfDailyFactorController.java` | 日线技术因子查询与重算接口（`/api/quant/factor/daily/list`, `/recompute`）。 |
| 新增 | `ruoyi-admin/src/main/java/com/quantpf/web/controller/QuantpfMarginOfSafetyController.java` | 安全边际初筛接口（`POST /api/quant/research/candidate/margin-of-safety`）。 |
| 修改 | `db/migration/V1_55_0__phase1_gap_tables.sql` | 在「价值数据中心」(2000) 下补充「技术因子与安全边际」(2930) 菜单与重算按钮权限。 |

### 前端（`quant_plus-ui`）
| 操作 | 文件路径 | 说明 |
|---|---|---|
| 新增 | `src/api/quant/factor/index.ts` | 日线技术因子查询/重算及安全边际初筛 API。 |
| 新增 | `src/views/quant/factor/index.vue` | 技术因子展示与一键重算页面。 |

## 2. 真实命令与验证结果
- 本轮为连续编码批次，尚未执行全量 Maven 单测与前端 `pnpm build`（将与 Step 2C 完成后在阶段 5 统一编译、运行单测并做双端真实联调）。

## 3. 与设计文档的差异
- 「候选池 → 勾选安全边际 PASS 标的 → 一键送入智能投研任务」的跳转联动，将与 Step 2C（`seminar/index.vue` 标的下拉多选 + 一键发起）一起打通，避免重复改两遍页面参数传递协议。

## 4. 遗留与风险
- 安全边际接口权限码暂复用 `quant:research:candidate:list`，确保已有候选池权限的角色无需二次配权即可直接体验；
- 待 Step 2C 完成后统一在阶段 5 跑 Maven 单测（含新增的 `DailyFactorCalculatorTest` 与 `MarginOfSafetyEvaluatorTest`）及前端 `pnpm build`。
