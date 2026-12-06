# 阶段 7 联调：鉴权兜底、启动口径、E2/E3 实测（R28）

> 日期：2026-12-06
> 范围：只做 R28 五项；未重做已完成项（398/11 已复验、前端代理 200、Dify 推送打通）。

## 1 缺 secret 必须是 401 契约信封（fix(integration)）

### 1.1 现状实测（先复现）

临时移除 `QPF_HMAC_TEST_TA_PS` 后重启，调 E2（`X-Key-Id=qpf-test-ta-ps-80124df4`）：

```text
HTTP/1.1 401 Unauthorized
Content-Type: application/json;charset=utf-8
Cache-Control: no-store
{"schemaVersion":"qpf.agent.data.v1","ok":false,"error":{"code":"AUTH_KEY_UNKNOWN",
 "message":"X-Key-Id 未注册或不属于本作用域","retryable":false,"requestId":"r28-probe-0003"}}
```

服务端日志（无 secret 明文）：

```text
ERROR c.q.r.i.security.SecretRefResolver - secret 环境变量不存在：ref=env:QPF_HMAC_TEST_TA_PS
ERROR c.q.r.i.s.IntegrationKeyService - 集成密钥 secret 解析失败：keyId=qpf-test-ta-ps-80124df4，channel=TA_PS
WARN  c.q.w.i.IntegrationHmacFilter   - D0 验签失败：AUTH_KEY_UNKNOWN，path=/api/quant/agent/data/v1/readiness
```

结论：**D0 主链路本来就返回 401 契约信封**，未观察到"断连无响应"。

### 1.2 加固（本轮唯一代码改动）

`IntegrationHmacFilter` 增加兜底分支：

```java
} catch (RuntimeException ex) {
    // secret 解析、密钥表查询等环节可能抛出非 IntegrationAuthException 的运行时异常；
    // 这类异常若穿出过滤器，容器会掐断连接（客户端看到空回复），违反"任何鉴权失败都是 401 契约信封"。
    LOG.warn("D0 验签异常（已降级为 401 契约信封）：{}，path={}，requestId={}",
        ex.getClass().getSimpleName(), path, headers.requestId());
    writeError(response, IntegrationAuthException.keyUnknown(), headers.requestId());
    return;
}
```

降级码用既有契约码 `AUTH_KEY_UNKNOWN`（401，`retryable=false`），不新增错误码，不暴露异常细节。

### 1.3 未覆盖到的两条路（如实记录）

| 端点 | 现状 | 原因 |
|---|---|---|
| E5 `POST /api/quant/integration/dify/v1/reports` | **401 `AUTH_KEY_UNKNOWN`**（契约信封，无断连） | 该路由要求 `PS_TA` 作用域；`~/.qpf-secrets/hmac-uat.env` 里没有 `QPF_HMAC_TEST_PS_TA`，secret 不存在 → 正是本轮要保证的 401 行为 |
| E4 `POST /api/quant/integration/dify/v1/seminar-events` | **HTTP 200 + `{"code":404,"msg":"请求地址不存在"}`** | 该控制器在当前开关组合下**未注册**（seminar 回调默认关闭），不是鉴权问题 |

## 2 启动口径（静态安全）

- keystore 口令**只从 env**：`QPF_SSL_KEYSTORE_PASSWORD`（本次 len=20，取自 `delivery/2026-12-06-ta/keys/p12-passwords.txt`），命令行只出现 `--server.port` 等非敏感参数。
- `tools/run-backend-8443.bat` 已按此写好：从 `%USERPROFILE%\.qpf-secrets\{hmac-uat,ssl,dify}.env` 读取并 `set`，端口占用即退出；本轮复用其口径（同一组 env + `--server.port=8443`）。
- 双探针自证（非 health 路由也算）：

```text
GET /api/quant/agent/data/v1/health → 200
{"ok":true,"service":"quantpf-agent-data","time":"2026-12-06T04:25:51.032769400Z","version":"V1.3.3"}
GET /auth/code                     → 200   （probe2_code=200）
```

## 3 Dify→TA HTTP 节点（只出骨架）

`tools/dify-http-node-skeleton.json`：`app_id=d01150a7`（Dify 侧新建应用），HTTP 节点 `POST ${TA_RECEIVE_URL}`，头 `Authorization: Bearer ${TA_RECEIVE_TOKEN}` + `X-Request-Id`，body 只带 `dataStatus/asOf/analysisDate/datasets`，**过滤规则：仅透传 `status != NOT_READY 且 count > 0` 的切片**；超时 3s/30s；重试仅 502/503/504/超时/连接错误（3 次，1/5/15s），400/401/403/404/409 不重试；去重键 `analysisDate+dataStatus+hash(datasets)`。

TA 未给 URL/字段前**没有任何真实调用**，URL 与 token 都是占位符，禁止猜测地址。

## 4 用例实测（HMAC 已按 `HmacCanonical` 五段原文自算）

| 用例 | 请求 | HTTP | 回执要点 |
|---|---|---|---|
| E2 readiness | `POST /api/quant/agent/data/v1/readiness`（datasets=`[readiness, market.bars]`） | **200** | `dataStatus=READY` |
| E3 market.snapshot | `POST /api/quant/agent/data/v1/market/snapshot`（symbol=600000） | **200** | `dataStatus=READY` |
| E3 market.context | `POST /api/quant/agent/data/v1/market/context`（benchmark=000300） | **200** | `dataStatus=PARTIAL` |
| E5 report upload | `POST /api/quant/integration/dify/v1/reports`（1 KB markdown，sha256 自算） | **401** | `{"ok":false,"error":{"code":"AUTH_KEY_UNKNOWN","retryable":false,"requestId":"r28-e5-0030"}}` |
| E4 seminar-events | `POST /api/quant/integration/dify/v1/seminar-events`（1 KB 事件） | 200 / code=404 | 路由未注册（见 §1.3） |

签名细节（踩坑记录）：`HmacCanonical.json` 的原文是 `METHOD\nPATH\nTS\nNONCE\nSHA256(body)`，**不带 `path=` 前缀**；带前缀会稳定得到 `AUTH_SIGNATURE_INVALID`（`path=` 前缀只用于 PS-1 multipart 十二段）。

## 5 纪律

- 回归：`mvn -o -Dspring-boot.repackage.skip=true -pl quantpf-modules/quantpf-research,ruoyi-admin -am test`（不重新打包，避免瘦包）。

```text
[INFO] Tests run: 225, Failures: 0, Errors: 0, Skipped: 0
[INFO] Tests run: 173, Failures: 0, Errors: 0, Skipped: 11
```

225 + 173 = 398，Skipped 11。

- 未改任何既有断言。
- 日志只出现：`ref=env:NAME`、`keyId`、`path`、`requestId`、异常类名；无 secret、无签名、无证书口令。

## 6 待办

1. E5 需要 `QPF_HMAC_TEST_PS_TA` 注入（当前 secrets 文件缺该变量）才能跑通"成功回执"。
2. E4 需要确认 seminar 回调开关（当前路由未注册）；确认后按 §4 同一签名法补一条成功用例。
3. Dify→TA HTTP 节点等 TA 给出 URL/字段/鉴权方式后再填实，替换骨架占位。
