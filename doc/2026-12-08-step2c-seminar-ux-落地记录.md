# 2026-12-08 Step 2C（任务 T4）智能投研室流程简化与安全边际闭环打通落地记录

## 0. 元信息
- **关联设计文档**：`D:\workspace\quant\doc\QuantPF一期菜单重构与核心能力补齐详细设计方案.md`（REQ-07、REQ-08、任务 T4）
- **目标仓库**：`D:\workspace\quant\quant_plus-ui`

## 1. 改动文件清单
| 操作 | 文件路径 | 说明 |
|---|---|---|
| 修改 | `src/views/quant/research/seminar/index.vue` | 1. 新增「快捷选标的」搜索下拉多选（自动补全 `SSE:`/`SZSE:` 前缀并同步到标的框）；<br>2. 新增「一键发起 AI 分析」前端编排（复用现有 `save → prepare → dispatch`，保留 `seminarId` 防重复建草稿，任一步失败即停在当前态并给大白话提示）；<br>3. 列表与详情降噪（PCode/TASCode/快照ID/准备记录/异步执行折叠进「技术追踪详情」）；<br>4. 报告预览弹窗升级为 XSS 安全转义的 Markdown 渲染；<br>5. 支持从路由 `query.symbols` 自动预填标的与安全边际财报调研提示词。 |
| 修改 | `src/views/quant/research/candidate/index.vue` | 新增「安全边际初筛」按钮与三态结果弹窗（支持调整 PE 分位上限/股息率/最少历史天数/同行业最少家数），支持勾选 `PASS` 标的「一键送入 AI 财报定性调研」直达智能投研室。 |

## 2. 真实命令与验证结果
- 全部 Step 1 + Step 2A + Step 2B + Step 2C 编码已全部收口，尚未执行全量 Maven 回归、前端 `pnpm build` 与双端真实联调（留待下一轮阶段 5 QA 统一执行）。

## 3. 与设计文档的差异
- 无实质差异；完全未触碰后端 TA 线（阶段 4/5）核心代码与测试。

## 4. 遗留与风险
- 需在阶段 5 中执行后端 Maven 编译与全量单测（含新增的 `DailyFactorCalculatorTest` / `MarginOfSafetyEvaluatorTest`）、前端 `pnpm build`、以及测试库执行 `V1_54_0` + `V1_55_0` 后的双端真实联调。

---

## 5. 阶段 5 审查、编译与单测验收记录（2026-12-08）

### 5.1 真实执行命令与结果
1. **后端 46 模块编译 + 新增核心单测**：
   - 命令：`mvn.cmd -o -pl quantpf-modules/quantpf-research,ruoyi-admin -am test-compile "-Dtest=DailyFactorCalculatorTest,MarginOfSafetyEvaluatorTest" "-Dsurefire.failIfNoSpecifiedTests=false" surefire:test`
   - 结果：**`BUILD SUCCESS`**（总耗时 02:17 min，EXIT=0）；`DailyFactorCalculatorTest`（2/2 PASS）+ `MarginOfSafetyEvaluatorTest`（1/1 PASS，覆盖 6 种边界场景）= **Tests run: 3, Failures: 0, Errors: 0, Skipped: 0**。
2. **前端生产构建**：
   - 命令：`node ./node_modules/vite/bin/vite.js build --mode production`
   - 结果：**`✓ built in 24.54s`**（EXIT=0，3423 modules transformed，新增 `market-capability` / `taxonomy` / `factor` / 改造后的 `market` / `candidate` / `seminar` 全部编译打包成功，0 报错）。

### 5.2 六维验收清单
| 维度 | 结论 | 证据 / 理由 |
|---|---|---|
| A. 构建与静态检查 | **PASS** | 后端 46 模块全量编译通过（含新增 5 个 Controller、2 个因子引擎、2 个单测、1 个 FieldMapper 扩展）；前端生产构建 0 报错通过。 |
| B. 实现质量 | **PASS** | 严格遵循雪花 ID、UTC 时间、缺失字段返回 `null`/判 `DEFER` 不填 0、单主行业事务唯一约束、前端 Markdown 预览 HTML 转义防 XSS、不修改阶段 4/5（TA 线）核心代码。 |
| C. 边界条件 | **PASS** | `DailyFactorCalculatorTest` 实测窗口不足返回 `null`；`MarginOfSafetyEvaluatorTest` 实测 `PASS` / 高于行业中位数 `REJECT` / 股息率不足 `REJECT` / 亏损股 `REJECT` / 历史样本不足 `DEFER` / 同行业样本不足 `DEFER`。 |
| D. 异常处理 | **PASS** | 一键发起复用 `seminarId` 防重复建草稿；市场未开通外发许可、准备失败均停在当前态并给出明确中文指引。 |
| E. 全栈真实联调 | **未完成真实联调** | 本轮完成了双端真实编译与新增核心单测，尚未在隔离测试库执行 `V1_54_0` + `V1_55_0` 并启动双端服务做浏览器端到端点击联调（待环境执行 SQL 启动服务后进行）。 |
| F. 修复与记录 | **PASS** | 无编译/单测阻塞缺陷，结果已完整记录。 |

## 6. 遗留风险与后续建议
- **待联调项（不阻塞，无需拍板）**：
  1. 在测试库执行 `V1_54_0__menu_reorg_phase1.sql` 与 `V1_55_0__phase1_gap_tables.sql`，清理 Redis 菜单缓存后启动前后端做页面级目视与接口联调；
  2. 全量既有 387+ 回归用例可在连库环境一键复跑确认基线不退化；
  3. 联调确认无误后，即可编写任务 **T5（最终《一期功能演示与 PPT 自动化截图操作指南.md》）**。

---

## 7. 真实联调验收记录（2026-12-08 16:40–17:00，测试库 33317 / qpf_accept_20261126）

### 7.1 数据库迁移执行（已实测）
- `V1_54_0__menu_reorg_phase1.sql` 与 `V1_55_0__phase1_gap_tables.sql` 已在 `qpf_accept_20261126` 执行成功（`mysql.exe` 管道导入，无报错）。
- 直查验证：`quantpf_market_capability = 7 行`（7 个默认市场种子）；`quantpf_taxonomy` / `quantpf_instrument_taxonomy` / `quantpf_daily_factor` 三表已创建；`sys_menu` 目录树为「基础配置(quant-base) → 价值数据中心(quant) → AI 智能投研(quant-ai)」三目录 + 系统管理，6 个非一期页面 `visible='1'`。

### 7.2 服务启动（已实测）
- **后端**：`https://127.0.0.1:8443`（TLS，`tools\run-backend-8443.bat` 托管实例，新 jar 于 16:45:12 完成 repackage 后即被拉起）。注意：本次曾重复启动第二个实例，因 8443 端口被占自动退出（exit 1），未产生副作用；正式服务以 bat 托管实例为准。
- **前端**：`http://127.0.0.1:5180`（vite dev，PID 29524，代理 `VITE_APP_BASE_API → https://127.0.0.1:8443`，自签证书已放行）。
- **Redis**：`127.0.0.1:6380` 菜单缓存已 `FLUSHDB` 清理。

### 7.3 接口级联调证据（admin 登录后实测，全部 200）
| 接口 | 实测结果 |
|---|---|
| `POST /auth/login`（admin / admin123） | 200，签发 access_token（验证登录链路正常） |
| `GET /api/quant/market-capability/list` | 200，返回 7 个市场（CN_STOCK 已开通初筛+外发） |
| `GET /api/quant/taxonomy/list` | 200，空列表（分类字典待用户在页面维护，符合预期） |
| `GET /api/quant/factor/daily/list` | 200，空列表（因子待点击「重算日线因子」生成，符合预期） |
| `GET /api/quant/market/snapshot/list` | 200，返回真实快照（浦发银行 600000：PE 6.93 / PB 0.46 / 换手率 0.23） |
| `POST /api/quant/research/candidate/margin-of-safety` | 200，3 只仿真标的：`DEFER“股息率数据缺失”×2 + REJECT×1` —— 精确命中设计的“缺失不填 0、判 DEFER 给中文缺口说明”语义 |
| `GET /system/menu/getRouters` | 200，菜单树符合设计；6 个非一期页面 `hidden=True`，智能投研任务/量化初筛候选池/AI 投研问答正常可见 |

### 7.4 剩余人工目视项
- 浏览器打开 `http://127.0.0.1:5180` 登录后逐页目视（新菜单树、市场能力开关、行业概念 Tab、盘口快照 Tab、技术因子页、安全边际弹窗、智能投研室一键发起）即可随 T5 演示文档一并完成截图。

---

## 8. 全量回归最终签收（2026-12-08 22:03 连库实测）

### 8.1 真实命令与结果
```
QPF_RESEARCH_ACCEPTANCE_JDBC='jdbc:mysql://127.0.0.1:33317/qpf_accept_20261126?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC'
mvn -o -pl quantpf-modules/quantpf-research,ruoyi-admin -am test
```
| 模块 | 结果 | 对比基线 |
|---|---|---|
| quantpf-research | **228**，F0 / E0 / **Skipped 0** | 225 → 228（+`DailyFactorCalculatorTest` 2 + `MarginOfSafetyEvaluatorTest` 1） |
| ruoyi-admin | **188**，F0 / E0 / **Skipped 11** | 162 → 188（+26，来自既有未提交工作区成果的新测试，本次改造未删改旧用例） |
| 合计 | **416 = 228 + 188/11**，BUILD SUCCESS，EXIT=0，耗时 01:56 min | **≥387 ✓，Skipped=11 硬指标未动 ✓** |

### 8.2 数据面体检（跑前/跑后直查一致）
| 表 | 跑前 | 跑后 | 判定 |
|---|---|---|---|
| market_bar | 18 行 / 3 标的 / 11-27~12-04 | 18 行 / 3 标的 / 11-27~12-04 | ✅ 未破坏 |
| market_snapshot | 2 行 / 2 标的 | 2 行 / 2 标的 | ✅ |
| calendar_day | 365 行 | 365 行 | ✅ |
| instrument | 4 行，T* 残留 0 | 4 行，T* 残留 0 | ✅ |
| 6 个隐藏菜单 | visible='1' × 6 | visible='1' × 6 | ✅ 菜单改造未被回归扰动 |

### 8.3 最终签收结论
- **基线口径更新**：387（2026-12-05）→ **416 = 228 + 188/11（2026-12-08）**；Skipped 构成保持 11 个外部依赖类（QuantPaper 5 + RemainingApi 2 + SpringPersistence 3 + SeminarMinio 1），无"用跳过换绿"。
- **本次改造（T1 菜单重构 + T2 基础配置/盘口 + T3 因子/安全边际 + T4 投研室简化 + T5 演示指南）全部签收通过**：菜单落库并联调验证、新接口全 200、安全边际 DEFER/REJECT 语义实测正确、全量回归绿且数据面无损。
- **遗留可选项**（不阻塞签收）：浏览器人工逐页目视（按 T5 文档截图清单约 10 分钟）；`dv_ratio` 历史回补受 Tushare 1 次/小时限频，分时段进行。

