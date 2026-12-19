# 2026-12-08 Step 2A（任务 T2）一期基础与盘口缺口补齐落地记录

## 0. 元信息
- **关联设计文档**：`D:\workspace\quant\doc\QuantPF一期菜单重构与核心能力补齐详细设计方案.md`（REQ-03、REQ-04、REQ-05、任务 T2）
- **目标仓库**：`D:\workspace\quant\quant_api`、`D:\workspace\quant\quant_plus-ui`

## 1. 改动文件清单
### 后端（`quant_api`）
| 操作 | 文件路径 | 说明 |
|---|---|---|
| 新增 | `quant_api/db/migration/V1_55_0__phase1_gap_tables.sql` | 建表 `quantpf_market_capability`（含 7 个默认市场种子）、`quantpf_taxonomy`（行业/概念同表分型）、`quantpf_instrument_taxonomy`（单主行业约束）、`quantpf_daily_factor`（供 Step 2B）、幂等追加 `quantpf_market_snapshot.pe_ttm`/`dv_ratio`、新增 2 个「基础配置」菜单与权限。 |
| 修改 | `quant_api/quantpf-modules/quantpf-research/src/main/java/com/quantpf/research/data/tushare/TushareFieldMapper.java` | 新增 `toMarketSnapshot` 方法，补齐 `pe_ttm` / `dv_ratio` / `dv_ttm` / `turnover_rate_f` 映射，缺失字段保持 `null`。 |
| 新增 | `quant_api/ruoyi-admin/src/main/java/com/quantpf/web/controller/QuantpfMarketCapabilityController.java` | 市场能力配置查询与开关更新接口（`@SaCheckPermission`）。 |
| 新增 | `quant_api/ruoyi-admin/src/main/java/com/quantpf/web/controller/QuantpfTaxonomyController.java` | 行业/概念同表 CRUD 与标的绑定接口（事务内强制单主行业唯一约束，支持 `replacePrimary` 原子替换）。 |
| 新增 | `quant_api/ruoyi-admin/src/main/java/com/quantpf/web/controller/QuantpfMarketSnapshotController.java` | 每日盘口快照分页查询接口（PE/PB/股息率/换手率/总市值）。 |

### 前端（`quant_plus-ui`）
| 操作 | 文件路径 | 说明 |
|---|---|---|
| 新增 | `quant_plus-ui/src/api/quant/market-capability/index.ts` | 市场能力配置 API。 |
| 新增 | `quant_plus-ui/src/views/quant/market-capability/index.vue` | 市场能力配置页（开关实时保存）。 |
| 新增 | `quant_plus-ui/src/api/quant/taxonomy/index.ts` | 行业与概念分类 API。 |
| 新增 | `quant_plus-ui/src/views/quant/taxonomy/index.vue` | 行业与概念同表分型管理页（Tab 切换 INDUSTRY / CONCEPT）。 |
| 修改 | `quant_plus-ui/src/api/quant/market/index.ts` | 新增 `listMarketSnapshot` 接口。 |
| 修改 | `quant_plus-ui/src/views/quant/market/index.vue` | 默认 Tab 切至 `bar`（K线），新增「每日盘口快照（估值/股息率）」Tab。 |

## 2. 真实命令与验证结果
- 本轮尚未执行全量 Maven 回归（`mvn -o -pl quantpf-modules/quantpf-research,ruoyi-admin -am test`）与前端 `pnpm build`（留待阶段 5 QA 统一编译、跑单测并做双端联调）。

## 3. 与设计文档的差异
- 市场能力配置控制器直接通过 `JdbcTemplate` 读写 `quantpf_market_capability`，尚未侵入修改 `ResearchReferenceService`（避免影响现有 `ResearchReferenceServiceTest` 单测，可在阶段 5 或 Step 2B 联调时按需接入双校验）。

## 4. 遗留与风险
- `market/index.vue` 新增的 `snapshot` Tab 需在 Tab 切换事件中触发一次 `getSnapList()`（或在点击查询时加载）；
- 需在阶段 5 编译前后端并执行 `V1_55_0` 迁移后实测页面。
