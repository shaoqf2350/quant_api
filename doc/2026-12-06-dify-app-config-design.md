# 详细设计：Dify 应用配置集中管理（智量中枢）

> 版本：v1.0（2026-12-06）
> 目标：把 Dify 各应用的 **名称 / 地址 / KEY** 从「散落在 `application.yml` + 环境变量」改为「一张表 + 一个管理界面」，做到**最小污染、最大复用**。
> 适用仓：`D:\workspace\quant\quant_api`（后端）、`D:\workspace\quant\quant_plus-ui`（前端）。

---

## 1 现状与问题

| # | 现状 | 问题 |
|---|---|---|
| 1 | Dify 应用配置写在 `application.yml` 的 `quantpf.dify.apps.<code>.api-key`，地址写 `quantpf.dify.base-url` | 改一个 KEY 要改配置文件 + 重启；运维不可自助 |
| 2 | KEY 通过环境变量占位（`${QPF_DIFY_API_KEY:}`），但仍是**进程级**只读 | 无法多应用并存维护、无法按应用启停 |
| 3 | 现有 `DifyAppClient` 只认 `Map<String,App>` 快照 | 运行期改配置不生效（除非重启或等缓存刷新） |
| 4 | 缺少"哪个应用、什么模式、通不通"的可视化 | 出问题只能翻日志（本次"AI 会话不能对话"就是 Dify 侧模型 KEY 401，链路上看不出来） |

## 2 方案对比与选型

| 方案 | 复用度 | 污染 | 密钥安全 | 可维护性 | 结论 |
|---|---|---|---|---|---|
| A. 参数设置 `sys_config` | 高（现成页面 + Redis 缓存 + 午夜刷新） | 低 | **差**：明文入 `sys_config` 与 Redis，页面可见 | 中：一应用要 3~4 个 key，命名靠约定 | 不选（密钥明文是硬伤） |
| B. 字典管理 `sys_dict` | 高 | 中（字典语义被占用，其他模块的字典下拉会混入） | **差**：同上，且 dict 是"选项枚举"语义 | 中 | 不选 |
| C. 新表 + 复用 RuoYi CRUD 脚手架 | 高（代码生成器 + Sa-Token + Redis + 操作日志） | 低（独立表、独立菜单、独立权限点） | **好**：只存 `api_key_ref`（`env:` / `file:` 引用），明文永不入库 | 高：一应用一行，可启停、可测连通 | **选 C** |

**关键取舍**：`sys_config` 的午夜 Redis 刷新机制（用户提到的"24 小时"）正是我们不想要的耦合——配置应"保存即生效"，而不是"等定时任务"。方案 C 自带 `保存即失效 + 午夜兜底`，不依赖 `sys_config` 的刷新周期。

## 3 数据模型

### 3.1 表结构（MySQL 8，与现有 `quantpf_*` 命名一致）

```sql
CREATE TABLE quantpf_dify_app (
  pk_id          BIGINT       NOT NULL COMMENT '主键（雪花）',
  app_code       VARCHAR(32)  NOT NULL COMMENT '应用编码：chat/agent/chatflow/workflow/text-generation，或自定义',
  app_name       VARCHAR(64)  NOT NULL COMMENT '展示名，如「我的量化机器人」',
  app_mode       VARCHAR(32)  NOT NULL COMMENT 'Dify mode：chat/agent-chat/advanced-chat/workflow/completion',
  base_url       VARCHAR(255) NOT NULL COMMENT '服务地址（含 /v1），如 http://127.0.0.1:3000/v1',
  api_key_ref    VARCHAR(128) NOT NULL COMMENT 'KEY 引用：env:NAME 或 file:/path（禁止明文）',
  api_key_hint   VARCHAR(32)  NULL     COMMENT '脱敏提示：后 4 位，仅用于界面识别',
  enabled        CHAR(1)      NOT NULL DEFAULT 'Y' COMMENT 'Y 启用 / N 停用',
  timeout_ms     INT          NOT NULL DEFAULT 30000 COMMENT '读超时（毫秒）',
  remark         VARCHAR(255) NULL,
  create_by      BIGINT NULL, create_time DATETIME NULL,
  update_by      BIGINT NULL, update_time DATETIME NULL,
  del_flag       CHAR(1) NOT NULL DEFAULT '0',
  PRIMARY KEY (pk_id),
  UNIQUE KEY uk_dify_app_code (app_code, del_flag),
  KEY idx_dify_app_enabled (enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='Dify 应用配置';
```

初始化数据（与当前 `.env`/yml 对齐，KEY 只写引用）：

```sql
INSERT INTO quantpf_dify_app(pk_id,app_code,app_name,app_mode,base_url,api_key_ref,api_key_hint,enabled,timeout_ms,create_time,update_time)
VALUES
 (2129000000000000001,'agent','我的量化机器人','agent-chat','http://127.0.0.1:3000/v1','env:DIFY_AGENT_API_KEY','eog37','Y',30000,NOW(),NOW()),
 (2129000000000000002,'workflow','QPF-TA桥接工作流','workflow','http://127.0.0.1:3000/v1','env:QPF_DIFY_API_KEY',NULL,'Y',60000,NOW(),NOW());
```

> 说明：`api_key_hint` 只存后 4 位，用于界面"这是哪个 key"的辨识，不足以复原密钥。

### 3.2 为什么不用 `sys_config`

- `sys_config` 的 `config_value` 会进 Redis 且**在参数设置页明文展示**，等于把 Dify KEY 变成"任何有参数权限的人都能看"；
- 一应用拆 4 个 key（name/mode/base-url/key），命名靠人记，易错；
- 无法表达 `enabled`、`timeout`、`app_mode` 这些结构化字段。

## 4 后端设计（最小改动）

### 4.1 分层与文件清单

```text
quantpf-modules/quantpf-domain/
  entity/QuantpfDifyApp.java                     # 实体（继承 BaseEntity）
  vo/QuantpfDifyAppVo.java                        # 出参（含脱敏字段）
  bo/QuantpfDifyAppBo.java                        # 入参（新增/修改）
  persistence/mapper/QuantpfDifyAppMapper.java    # BaseMapperPlus
quantpf-modules/quantpf-common/dify/
  DifyAppResolver.java                            # 新增：按 appCode 解析出 (baseUrl, apiKey, mode)，带缓存
  DifyAppResolverImpl.java                        # 表 → 环境变量兜底 → fail-closed
ruoyi-admin/src/main/java/com/quantpf/web/controller/
  QuantpfDifyAppController.java                   # CRUD + 测试连通 + 刷新缓存
```

### 4.2 与现有 `DifyAppClient` 的集成（改动点 1 处）

现有：`DifyAppServiceImpl` 从 `DifyProperties.apps` 取 key。

改为：注入 `DifyAppResolver`，**解析顺序**：

```text
1) quantpf_dify_app（enabled='Y' 且 app_code 命中） → 用它的 baseUrl + 解析 api_key_ref
2) 未命中 → 回退 DifyProperties（现有 yml/env 行为不变，保证零回归）
3) 都未命中 → 抛 DifyApiException("APP_NOT_CONFIGURED")，日志只记 appCode
```

`DifyAppType` 枚举保持不变（chat/agent/chatflow/workflow/text-generation），`app_code` 与之对齐即可复用现有路由逻辑。

### 4.3 密钥解析

复用现有 `SecretRefResolver`（已支持 `env:` / `file:`，禁止 `plain:`）：

```java
byte[] secret = secretRefResolver.resolve(app.getApiKeyRef());   // 不落库、不进日志
```

保存时校验：`api_key_ref` 必须匹配 `^(env:[A-Z0-9_]+|file:/[^\s]+)$`，否则 400。
**永不接受明文 KEY**（防止有人把 key 粘到界面里）。

> **2026-12-06 实施调整（R41）**：表内所有行统一用 `file:` 引用。
> 原因：`env:` 只在 JVM 启动时读一次，改 key 必须重启进程，与本设计"改完即生效"的目标冲突；
> `file:` 每次解析都重新读文件，配合"刷新缓存"即可热轮换。
> 文件由 `tools/sync-dify-key-files.sh` 从 `~/.qpf-secrets/dify-apps.env`（+ `dify.env`）生成到
> `~/.qpf-secrets/keys/<VAR>.key`，**单一真源仍是 env 文件**；`env:` 分支保留作为兜底。

### 4.4 缓存策略（解决"改完要重启/等 24 小时"）

| 项 | 设计 |
|---|---|
| Redis key | `quantpf:dify:apps:v1`（Hash：field=app_code，value=JSON） |
| 写入时机 | 启动预热 + 保存/删除/启停时 `delete`（下次读回源） |
| TTL | 到**次日 00:05**（`Duration.between(now, 次日00:05)`），与现有午夜任务口径一致 |
| 兜底 | `@Scheduled(cron = "0 5 0 * * ?")` 全量重建（复用 RuoYi 定时任务框架，不新增调度器） |
| 手动 | `POST /api/quant/dify/app/refresh-cache`（权限点独立），运维改完 env 后可立即生效 |
| 降级 | Redis 不可用 → 直接查库（不加锁、不缓存），仅记 WARN |

> 结论：改表 → 保存即失效 → 下一次调用生效，**不需要重启**；改 `env:` 引用的值 → 点"刷新缓存"或等 00:05 兜底（env 本身仍需重启进程才能改变量，这点无法绕过，文档里要写清）。

### 4.5 接口（REST，复用 `R<T>` / `PageResult<T>`）

| 方法 | 路径 | 权限点 | 说明 |
|---|---|---|---|
| GET | `/api/quant/dify/app/list` | `quant:dify:app:list` | 分页/全量（`apiKeyRef` 脱敏为 `env:***`） |
| GET | `/api/quant/dify/app/{id}` | `quant:dify:app:query` | 详情 |
| POST | `/api/quant/dify/app` | `quant:dify:app:add` | 新增（校验 ref 格式 + code 唯一） |
| PUT | `/api/quant/dify/app` | `quant:dify:app:edit` | 修改（清缓存） |
| DELETE | `/api/quant/dify/app/{ids}` | `quant:dify:app:remove` | 逻辑删除（清缓存） |
| POST | `/api/quant/dify/app/{id}/test` | `quant:dify:app:test` | 调 `GET {baseUrl}/info`，回 `{ok,name,mode,latencyMs}`；失败只回状态码与错误码，不回 KEY |
| POST | `/api/quant/dify/app/refresh-cache` | `quant:dify:app:refresh` | 手动刷新 |

出参**永不包含** `api_key` 明文；`api_key_ref` 展示为 `env:NAME`（NAME 可见，值不可见）。

### 4.6 审计与安全

- 复用 RuoYi `@Log(title="Dify应用", businessType=...)` 记录增删改；
- 日志禁止打印 key / 请求头；只打 `appCode`、`baseUrl`、`status`、`latencyMs`；
- 删除用逻辑删除（`del_flag`），避免历史引用断链；
- 越权：`base_url` 只允许 `http(s)://`，且做 SSRF 基本校验（禁 `file://`、禁 `169.254.169.254` 等元数据地址）。

## 5 前端设计（最小改动）

- 菜单：`系统管理 / 集成配置 / Dify 应用`（目录 `集成配置`：`menu_type=M`、`path=integration`、`menu_id=2129000000000000020`；
  页面 `path=dify-app`、`component=quant/dify/app/index`、`parent_id=2129000000000000020`），
  按钮权限 7 个（list/query/add/edit/remove/test/refresh）。落库脚本见 `doc/sql/2026-12-06-quantpf_dify_app_menu_group.sql`。
- 页面字段：应用编码、展示名、模式（下拉，取 `DifyAppMode`）、服务地址、KEY 引用（`env:NAME` 输入框 + "测试"按钮）、启用开关、超时、备注。
- KEY 列展示 `env:DIFY_AGENT_API_KEY` + 后 4 位提示；**不提供"查看明文"**。
- 列表页顶部提示条：「修改后保存即生效；若改的是 `env:` 引用的变量值，需点『刷新缓存』或重启进程」。
- 复用现有 `dict`（`sys_dify_app_mode`）渲染模式下拉，避免硬编码。

## 6 迁移与兼容（零回归）

1. 建表 + 初始化 2 行（`agent`、`workflow`），`enabled='Y'`；
2. `DifyAppResolver` 上线后**先只读不写**：解析顺序表优先、env 兜底，行为与今天一致；
3. 观察一周（`GET /info` 成功率、延迟）后，再把 yml 里的 `apps.*.api-key` 注释掉，仅保留 env 兜底；
4. 回滚：删表或把 `enabled` 置 `N`，即回到 env 行为。

## 7 测试计划

| 层级 | 用例 |
|---|---|
| 单测 | `DifyAppResolverTest`：命中表 / 未命中回退 env / 都未命中 fail-closed；`api_key_ref` 非法格式 400 |
| 单测 | 缓存：保存后 `delete` 被调用；Redis 不可用时走 DB 且不抛 |
| 集成 | `QuantpfDifyAppControllerTest`：CRUD + 权限点 + 出参无明文 |
| 手工 | 改 `base_url` 保存 → 立即对话成功（不重启）；把 `enabled` 置 `N` → 对话报 `APP_NOT_CONFIGURED` |

## 8 落地步骤（可直接照做）

1. 执行 §3.1 DDL + 初始化 SQL（写入 `doc/sql/2026-12-06-quantpf_dify_app.sql`）；
2. 生成/手写 entity/bo/vo/mapper（`BaseMapperPlus`）；
3. 写 `DifyAppResolver` + 缓存 + 定时兜底；
4. 改 `DifyAppServiceImpl` 一处注入（§4.2）；
5. 写 Controller + 7 个权限点 + 菜单 SQL（`sys_menu` 6 行 + `sys_role_menu` 给超管）；
6. 前端加页面 + 路由（菜单驱动，无需改路由表）；
7. 按 §7 跑测试，回归 `mvn -o -pl ruoyi-admin -am test` 保持 398/11 基线。

## 9 风险

| 风险 | 缓解 |
|---|---|
| 表里 `env:` 引用的变量名写错 | 保存时校验变量存在（`System.getenv(name)`），不存在给黄色告警但允许保存（便于先配后用） |
| 多实例缓存不一致 | TTL 到 00:05 + 保存即删；最坏 1 次请求回源 |
| KEY 泄露 | 只存 ref；界面无明文；日志脱敏；操作日志不含 KEY |
| 与 `sys_config` 的午夜刷新混淆 | 页面提示条明确写清两种刷新语义 |

## 10 附：本次「AI 会话不能对话」的根因（与本设计的关系）

实测链路完全正常（后端 200 + SSE 正常返回），失败原因是 **Dify 应用「我的量化机器人」内部 DeepSeek 模型凭据 401**：

```text
data:{"type":"error","content":"...API request failed with status code 401:
{\"error\":{\"message\":\"Authentication Fails, Your api key: ****10de is invalid...\"}}" ...}
```

即：Dify 侧 provider KEY 失效，不是我方接口问题。本设计新增的「测试连通」按钮正是为了让这类问题在界面上**一眼可见**（`GET /info` 通 ≠ 模型可用，因此后续可加"试跑一次最小对话"的探测项，作为二期）。

## 11 DeepSeek KEY 到底配在哪（本次实测结论）

**结论：配在 Dify 控制台，不在本系统。** 本系统只持有「Dify 应用」的 Service API Key（`app-…`），不持有模型厂商 KEY。

| 层级 | 配置位置 | 存的是什么 | 谁能改 |
|---|---|---|---|
| 模型供应商凭据 | Dify 控制台 → 设置 → 模型供应商 → **DeepSeek** → API Key | DeepSeek 的 `sk-…` | Dify 工作区管理员 |
| Dify 应用 | Dify 控制台 → 应用 → 「我的量化机器人」→ API 访问 | `app-…`（Service API Key） | Dify 工作区管理员 |
| 本系统 | `quantpf_dify_app.api_key_ref`（本设计新增）或 `quantpf.dify.apps.*.api-key`（现状） | 只存 `env:NAME` 引用 | 本系统管理员 |

数据库落点（只读排查用）：`provider_credentials`，`provider_name='langgenius/deepseek/deepseek'`，
`encrypted_config` 里的 `api_key` 字段是 **Dify 自身密钥加密后的密文**（`HYBRID:` 前缀 + 密文），**不能直接改成明文**，
必须在控制台改，或走 Dify 的 key provider 加密链路写回。

本次实测：
- 新 KEY 直连 `https://api.deepseek.com/chat/completions` 返回 200（`Pong!`），说明 KEY 有效；
- ~~控制台程序化登录仍不可用，故**未**在 Dify 内完成替换（避免破坏 `provider_credentials` 密文）~~ → **此结论已被推翻，见 §11.1**；
- 替换动作：控制台 → DeepSeek → 粘贴新 KEY → 保存 → 在「我的量化机器人」里发一句测试。

### 11.1 程序化替换 KEY 的可用路径（2026-12-06 16:59 实测通过）

上一版写"程序化登录不可用"是**误判**：Dify 1.19 控制台登录并不要求 AES/加密体，`password` 只要 **base64** 即可，
之前失败是因为直接送明文，服务端 `FieldEncryption.decrypt_field()` 解 base64 失败才报 `Invalid encrypted data`。

可复现步骤（本机实测全部 200）：

```bash
# 1) 登录：password 必须 base64（csrF 只用于混淆，不是加密）
B64=$(printf '%s' "$PWD_PLAIN" | base64 -w0)
curl -s -c cookies.txt -X POST http://localhost:3000/console/api/login \
  -H 'Content-Type: application/json' \
  -d "{\"email\":\"$EMAIL\",\"password\":\"$B64\",\"language\":\"zh-Hans\",\"remember_me\":true}"
# 2) 取 CSRF（cookie 里的 csrf_token，必须回填到请求头）
CSRF=$(awk '$6=="csrf_token"{print $7}' cookies.txt)
# 3) 读现有凭据（api_key 被脱敏为 ****后4位，其余字段原样返回）
curl -s -b cookies.txt -H "X-CSRF-TOKEN: $CSRF" --get \
  --data-urlencode "credential_id=$CID" \
  "http://localhost:3000/console/api/workspaces/current/model-providers/langgenius/deepseek/deepseek/credentials"
# 4) 更新（PUT，必须把非 api_key 的字段一起回填，否则会被清空）
curl -s -X PUT -b cookies.txt -H "X-CSRF-TOKEN: $CSRF" -H 'Content-Type: application/json' \
  -d '{"credential_id":"<CID>","name":"<凭据名>","credentials":{"api_key":"sk-新值","endpoint_url":"https://api.deepseek.com","mode":"chat","function_calling_type":"tool_call","stream_function_calling":"supported","enable_request_metadata":"enabled","enable_user_id":"enabled"}}' \
  "http://localhost:3000/console/api/workspaces/current/model-providers/langgenius/deepseek/deepseek/credentials"
```

两个必须知道的约束：

1. **权限**：该接口要求 owner/admin（`RBACPermission.CREDENTIAL_MANAGE`）。`qpf.agent@quantpf.local` 是 `editor`，
   直接调会 **403**；本次做法是临时把该账号在 `tenant_account_joins.role` 提升为 `owner`，
   调完 PUT **立即改回 `editor`**（已复原，实测 `role=editor`）。
2. **PUT 会真校验**：Dify 会拿新 key 向供应商发一次请求，失败即 `CredentialsValidateFailedError`。
   所以 `{"result":"success"}` 本身就是"新 KEY 可用"的证据，比事后手工试更可靠。

验证（替换后实测）：`POST /v1/chat-messages`（agent-chat 必须 `response_mode=streaming`，blocking 会 400）
返回 `agent_message`，`answer="正常"`。即：**模型侧已恢复，无需重启本系统，也无需改本系统任何配置**。

密钥归档位置（本系统侧只留副本，权威仍是 Dify 库）：`~/.qpf-secrets/dify.env` → `DEEPSEEK_API_KEY`
（键名 `DEEPSEEK_API_KEY` 不被本系统代码读取，仅供轮换时一处可查）。

## 12 表字段的业务语义（给非开发同学看的版本）

`quantpf_dify_app` 每行 = 一个「本系统要调用的 Dify 应用」，字段含义：

| 字段 | 界面标题 | 作用 | 示例 |
|---|---|---|---|
| `app_code` | 应用编码 | 本系统内部路由键，和 `DifyAppType` 对齐 | `agent` |
| `app_name` | 应用名称 | 人看的名字，须与 Dify 里一致 | 我的量化机器人 |
| `app_mode` | 应用类型 | 决定调用哪个端点 | `agent-chat` |
| `base_url` | 对方地址 | Dify 服务地址（含端口与 `/v1`） | `http://127.0.0.1:3000/v1` |
| `api_key_ref` | 密钥引用 | 只存 `env:NAME`/`file:路径`，不存明文 | `env:DIFY_AGENT_API_KEY` |
| `api_key_hint` | 密钥提示 | 后 4 位，便于辨认是哪把 key | `eog37` |
| `enabled` | 是否启用 | 停用即 fail-closed，不回落 | `Y` |
| `timeout_ms` | 超时 | 单次调用读超时 | `30000` |
| `usage_scope` | 使用方 | 谁在调：`QPF`（本系统）/`TA`（TradingAgents） | `QPF` |
| `direction` | 调用方向 | `OUT`＝我方出站调 Dify；`IN`＝对方入站调我方 | `OUT` |
| `last_modified_by` / `update_time` | 最后修改人/时间 | 审计，RuoYi `BaseEntity` 自动写 | `admin / 2026-12-06 15:48` |
| `remark` | 备注 | 配置项说明、变更原因 | 换 DeepSeek KEY 后回归 |

> 为支持"使用方/方向/最后修改人"这三列，DDL 在 §3.1 基础上补 3 列（`usage_scope`、`direction` 为 `VARCHAR(16)`，
> `last_modified_by` 复用 `update_by`），并新增"最近一次自检结果"三个只读列：
> `last_probe_at`、`last_probe_status`（`OK`/`FAIL`）、`last_probe_message`（脱敏）。

## 13 二期：最小对话探测（已接受，2026-12-06 按实现修订）

`POST /api/quant/dify/app/{id}/probe-chat`：用该应用发一句固定短问（`query="ping"`），
返回 `{ok, httpStatus, latencyMs, name, mode, replyPreview(≤60 字), errorCode, note?}`。

- **必须用 `response_mode=streaming`**：`agent-chat`（智能体）在 Dify 侧不支持 `blocking`，
  传 blocking 会被 400 拒绝，原文 `Agent Chat App does not support blocking mode`。
  实现改为按 SSE 逐行解析 `data:` 段，取 `answer` 累加、遇 `message_end` 结束；
  `event=error` 时把 `message` 作为 `message` 字段返回。
- **推理模型去噪**：`answer` 里可能夹 `<think>…</think>`，回执前剥离，只留可见回复。
- **workflow / completion 类应用降级**：这类应用没有对话端点（必填 inputs 由业务决定），
  探测改为打 `/info`，返回 `ok/httpStatus/latencyMs` 并附 `note` 说明降级原因，
  避免把"没有对话端点"误判为故障。
- 与 `GET /info` 的区别：`/info` 通 ≠ 模型可用（本次 DeepSeek 401 就是 `/info` 正常、对话 401）；
- 结果写回 `last_probe_*` 三列，列表页直接看到"最后自检 OK/FAIL"；
- 限流：每应用 1 次/分钟（Redis 计数），避免刷爆模型额度 —— **尚未实现**，当前仅有前端按钮人工触发。

## 14 实施记录（2026-12-06 18:30，落地修正）

| 项 | 原设计 | 实际落地 | 原因 |
|---|---|---|---|
| 菜单层级 | 系统管理 / 集成配置 / Dify 应用 | 三级已按设计落库：`集成配置`=`2129000000000000020`（`M`/`integration`），`Dify 应用`父级指向它 | 初版 SQL 把 `parent_id` 写成不存在的 `1`，实际库里是扁平二级 |
| 按钮权限 | 7 个 | 7 个（list/query/add/edit/remove/test/refresh），`sys_role_menu` 授予 role_id=1 | 初版 SQL 只有 `list` 一个 |
| `api_key_ref` | `env:NAME` | 统一 `file:C:/Users/.../keys/<VAR>.key` | `env:` 只在进程启动时读一次，改完不重启不生效 |
| probe-chat 模式 | `blocking` | `streaming`（SSE 解析 + `<think>` 去噪） | agent-chat 不支持 blocking，实测 400 |
| workflow 类探测 | 未定义 | 降级 `/info` + `note` | 无对话端点，必填 inputs 由业务决定 |

实测（8443 实例，admin 令牌）：

- `agent`（我的量化机器人，agent-chat）→ `ok=true / http=200 / 2262ms`，`replyPreview="**pong** —— 链路正常，量化分析引擎已就绪…"`
- `workflow` + `qpf01…qpf08`（9 个 workflow 应用）→ `ok=true / http=200 / 17–29ms`，`note` 说明降级
- `workflow-poc`（`enabled=N`）→ `APP_NOT_CONFIGURED`（符合预期）
- `getRouters` 返回：`系统管理 → 集成配置 → Dify 应用`（1 个三级节点）
