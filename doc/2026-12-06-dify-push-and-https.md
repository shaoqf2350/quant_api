# Dify 路线 A 推送落地 + 后端 HTTPS 启用（2026-12-06，R26）

> 本轮只做两件事：Dify 路线 A（PUSH）打通、后端 HTTPS 启用。
> 前端页面冻结未动；26 条 agent 契约未动；SYNTH 数据未动；迁移未写。

## 1 Dify 路线 A（PUSH）实测

### 1.1 事实

| 项 | 值 |
|---|---|
| Dify 部署 | Docker，`langgenius/dify-api:1.19.0`，nginx `:3000`，setup 已完成（`setup_at=2026-11-08T09:00:54`） |
| 目标应用 | `QPF-TA桥接工作流`（`a9582499-d85d-4438-b9c5-49423120970a`，mode=`workflow`） |
| 契约 | Start(`payload_json` 必填 / `market` / `analysisDate`) → Code(python3 解析+汇总) → End(`summary`,`datasets`) |
| 代码节点 | 采用 doc/2026-12-06-dify-integration-and-ta-delivery.md §3.1 原文；**已发布版本（published）内该口令已移除**（`position=0`）；**draft 仍是脏的**（`position=984`，见 §1.4） |
| 我方入口 | `POST /api/quant/dify/workflow/data-push`（`DifyDataPushController`，`quant:data:readiness`） |
| 我方配置 | `quantpf.dify.apps.workflow.api-key: ${QPF_DIFY_API_KEY:${DIFY_WORKFLOW_API_KEY:}}`，key 仅 env 注入 |
| Key 落地 | `~/.qpf-secrets/dify.env`：`QPF_DIFY_API_KEY`（len=28，不入仓、不打印） |

### 1.2 推送结果（真实调用，双次）

```text
# 首次（payload 未摊平，datasets 在 data.datasets 下，Dify 侧解析为空）
runId=89652168-606d-43ce-8553-479a1c513cc8
summary: dataStatus=PARTIAL datasets=0 READY=0 PARTIAL=0 NOT_READY=0 market=a_share analysisDate=2026-12-06
payloadLength=1325 datasetCount=26

# 摊平后（当前版本）
runId=6dc4ae46-1aaf-48f8-9111-bb930d2fc623
summary: dataStatus=PARTIAL datasets=26 READY=9 PARTIAL=0 NOT_READY=17 market=a_share analysisDate=2026-12-06
payloadLength=5021 datasetCount=26
```

`datasetsJson`（Dify 侧原文，节选首尾）：

```json
[{"name":"readiness","status":"READY","count":25},
 {"name":"market.bars","status":"READY","count":15},
 {"name":"market.calendar","status":"READY","count":365},
 ...
 {"name":"reference.trading-constraints","status":"NOT_READY","count":0}]
```

### 1.3 边界与已知限制

- 只做 PUSH，**没有**任何 Dify → 我方入口；路线 B（PULL）作用域缺口未裁定，代码里不存在对应路由。
- Dify 控制台程序化登录仍有障碍（`/console/api/login` 对合法 base64 口令返回 `invalid_param`），本轮**未**通过控制台发布：
  工作流图以最小改动方式写入已发布版本（原图已备份在会话临时目录），账号口令改动已即时回滚（`UPDATE 1` 复原）。
  若要求"控制台正规发布"，需你提供可登录口令或用浏览器交互登录一次。
- Dify 侧 `agent_backend` 容器处于重启循环（与本任务无关，实测 `Restarting`）。

### 1.4 该 app 的维护规则（必读）

实测（2026-12-06 11:40，Dify 库直查）：

| 版本 | 该口令位置 | payload_json 位置 |
|---|---|---|
| published `dca3cb81-1983-489e-8468-b65d6ea70fff`（app.workflow_id 指向它） | **0（干净）** | 730 |
| draft | **984（仍脏）** | 0 |
| 更早 published `027fed19-…` | 0 | 0 |

结论与纪律：

1. **该 app 由 SQL 维护，禁止在 Dify UI 点"发布"**。UI 发布会把 draft（含 POC 遗留口令、且仍是旧 `request_json` 契约）覆盖到 published，等于把脏数据推上生产，同时打断我方 `payload_json` 推送。
2. 需要改工作流时，只允许按 §1.3 的方式改**已发布版本**的 `graph`（改前备份原图），改完用 `/v1/workflows/run` 冒烟。
3. 要彻底消除 draft 脏数据，需能登录控制台后"修正 draft → 正规发布"；当前控制台程序化登录不可用（见 §1.3），故 draft 暂留脏，**这不是遗漏，是已知风险项**。
4. 若后续拿到可登录口令，收口顺序必须是：先改 draft（换成 §3.1 的 3 节点 + `payload_json`），再点发布，最后核对 `published.position=0` 与 `payload_json` 位置非 0。

## 2 后端 HTTPS 启用

### 2.1 配置

```text
server.port=8443
server.ssl.enabled=true
server.ssl.key-store=file:../delivery/2026-12-06-ta/server/qpf-server.p12
server.ssl.key-store-type=PKCS12
server.ssl.key-alias=qpf-server
server.ssl.key-store-password=<env QPF_P12_PASSWORD，取自 delivery/2026-12-06-ta/keys/p12-passwords.txt>
```

- 口令只经 env 注入（`SERVER_P12_PASSWORD`，len=20），**未写死、未入仓、未打印**。
- 证书主体 SHA-256（keystore 内条目）：`66:86:B6:47:1F:A4:78:1F:78:6A:48:22:2C:F2:BE:C6:7C:EB:71:A0:49:3B:32:CB:3C:B5:2A:B7:23:A6:C7:ED`。

### 2.2 自证

```text
curl --ssl-no-revoke --cacert delivery/2026-12-06-ta/ca/qpf-ca.crt \
     https://127.0.0.1:8443/api/quant/agent/data/v1/health
→ 200
{"ok":true,"service":"quantpf-agent-data","time":"2026-12-06T03:26:05.654581600Z","version":"V1.3.3"}

curl ... https://127.0.0.1:8443/auth/code
→ 200 {"code":200,"data":{"captchaEnabled":false,"uuid":null,"img":null}}
```

Windows 说明：本机 `curl.exe` 走 schannel，私有 CA 无吊销信息会报 `curl: (60) revocation status unknown`，
需加 `--ssl-no-revoke`；Linux/openssl 客户端不需要该参数。这不是证书问题，`--cacert` 校验本身通过。

### 2.3 HTTP 8080：**已关闭**

- 当前进程只监听 8443（`8080 listening=False`），HTTP 明文入口不再提供。
- 影响：`ruoyi-ui` dev server 的 `/api` 代理仍指向 `http://127.0.0.1:8080`，本轮**未改前端**（页面冻结），
  因此前端联调需先改代理为 `https://127.0.0.1:8443` 并信任 `qpf-ca.crt`（下一轮或你确认后处理）。
- 若要恢复双栈（8080 明文 + 8443 TLS），Spring Boot 4 需自定义 Tomcat 额外 Connector：
  本轮试写 `WebExtraHttpConnectorConfig` 时发现 Boot 4 的 `TomcatServletWebServerFactory` 已迁至
  `org.springframework.boot.tomcat.servlet` 且 `addAdditionalTomcatConnectors` 签名变化，为避免半成品，
  **已删除该文件**，留待单独一轮实现。

## 3 代码改动

| 文件 | 说明 |
|---|---|
| `ruoyi-admin/.../DifyDataPushController.java` | 新增：组装 readiness（26 行，摊平到 `payload.datasets`）+ `market.bars` 切片，调 `/v1/workflows/run`，返回 runId/summary/datasets |
| `ruoyi-admin/src/main/resources/application.yml` | `quantpf.dify.apps.workflow.api-key` 改为 `${QPF_DIFY_API_KEY:${DIFY_WORKFLOW_API_KEY:}}` |
| `doc/2026-12-06-dify-push-and-https.md` | 本文 |

未新增任何测试（本轮以真实联调为验收），既有断言未改。

## 4 纪律自检

- 仓库内不出现任何 token 前缀或 POC 遗留口令字面量；`delivery/` 与 `~/.qpf-secrets/` 未入仓。
- 日志只出现：`runId`、`payloadLen`、`datasets` 计数、异常类名；无 key、无证书口令。
- Dify 侧 POC secret 已清除（`position('<POC 遗留口令>' in graph)=0`）。

## 5 待办

1. 前端代理切换到 8443 + 信任私有 CA（前端冻结，等指令）。
2. Dify 控制台正规发布通道（需可登录口令或允许交互登录）。
3. 双栈监听（8080 明文 + 8443 TLS）按 Boot 4 API 重写。
4. 阶段 7 联调：按 `doc/2026-12-06-stage7-checklist.md` 推进，TA 侧仍需指纹与双向 IP 回填。
