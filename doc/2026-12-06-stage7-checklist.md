# 阶段 7 联调准备清单（TA ↔ QuantPF）

> 日期：2026-12-06
> 状态：**只出清单，不动代码**。
> 依据：`spec V1.3.3`、详设 §4.2/§4.3/§5.7/§5.10.0；路径与签名原文均取自仓库现有实现（`AgentDataPaths`、`HmacCanonical`、`SeminarCallbackSignature`、`ReportUploadController`）。
> 密钥一律 env 注入，本文不含任何真实 secret。

## 1 五个 TA 侧 endpoint

### 1.1 公共签名规则（E2–E5 适用）

**JSON 五段签名原文**（`HmacCanonical.json`）：

```text
<METHOD 大写>
<PATH，不含 host 与 query>
<X-Timestamp，Unix 秒，10 位>
<X-Nonce，[A-Za-z0-9_-]{22,128}>
<SHA256(原始 body 字节) 小写 hex，空 body 用 e3b0c442…b855>
```

> **更正（2026-12-07 实测）**：`HmacCanonical.segment(name, value)` 只返回 `value`，`name` 仅用于异常提示，**不会拼进签名原文**。此前本文写成 `path=<PATH>` / `timestamp=<…>` 是错的，按那种格式签名会恒定 `401 AUTH_SIGNATURE_INVALID`。

**头**（缺一即 401）：

```text
X-Key-Id: <keyId>
X-Timestamp: <10 位 Unix 秒>
X-Nonce: <22–128 位唯一串>
X-Signature: <HMAC-SHA256(secret, canonical) 小写 hex，64 位>
X-Request-Id: <[A-Za-z0-9][A-Za-z0-9._-]{0,127}>
X-API-Key: <TA_PS 作用域 API Key，可选，按环境开关>
```

硬约束：分隔符是 `\n` 且末尾不追加换行；`PATH` 不含 query/host；签名必须对**原始字节**做，不得重新序列化。

### E1 健康检查

```http
GET /api/quant/agent/data/v1/health
```

- HMAC：**豁免**；IP 白名单仍生效。
- 请求体：无。
- 期望：`200 {"ok":true,"service":"quantpf-agent-data","time":"…","version":"V1.3.3"}`。
- 用途：Dify 前置探活；version 必须与发布单一致。

### E2 就绪视图（D0）

```http
POST /api/quant/agent/data/v1/readiness
Content-Type: application/json
```

```json
{
  "market": "a_share",
  "asOf": "2026-12-05T00:00:00Z",
  "analysisDate": "2026-12-05",
  "datasets": ["market.bars", "market.calendar"]
}
```

- `datasets` 可省略（缺省 26 项全量）。
- 期望：`dataStatus ∈ {READY,PARTIAL,NOT_READY}`，`data.datasets` 每行 5 键 `{name,status,coverage,count,missingReason}`。

### E3 单数据集取数（以 market.bars 为例，D1–D25 同构）

```http
POST /api/quant/agent/data/v1/market/bars
Content-Type: application/json
```

```json
{
  "market": "a_share",
  "symbol": "600000",
  "asOf": "2026-12-05T00:00:00Z",
  "analysisDate": "2026-12-05",
  "period": "1d",
  "adjust": "none"
}
```

- 其余 24 条：`market/snapshot`、`market/calendar`、`market/corporate-actions`、`market/context`、`news/ticker`、`news/announcements`、`news/industry`、`news/market`、`macro/series`、`macro/events`、`fundamentals/profile`、`fundamentals/statements`、`fundamentals/earnings-calendar`、`sentiment/summary`、`sentiment/posts`、`capital/flows`、`futures/supply-demand`、`global/positioning`、`funds/data`、`knowledge/search`、`risk/events`、`industry/indicators`、`reference/dictionary`、`reference/trading-constraints`。
- 期望：`{schemaVersion,ok,dataStatus,asOf,analysisDate,marketTimezone,source,data,missing,warnings}`；NOT_READY 时 `data=null`、`missing` 非空。

### E4 研讨事件回调（TA → QuantPF）

```http
POST /api/quant/integration/dify/v1/seminar-events
Content-Type: application/json
```

```json
{
  "reports": [
    {
      "externalReportId": "TA-RPT-20261205-0001",
      "externalReportVersion": "1",
      "externalArtifactKey": "seminar/20261205/rpt-0001.md",
      "format": "markdown",
      "content": "# …",
      "sha256": "<64 位小写 hex>",
      "subjectRefs": ["600000"],
      "citations": [{ "ref": "doc-1", "contentHash": "<64 位 hex>" }]
    }
  ],
  "briefs": [
    {
      "externalArtifactKey": "seminar/20261205/brief.md",
      "msgType": "SEMINAR_BRIEF",
      "title": "…",
      "content": "…",
      "citations": []
    }
  ]
}
```

- 上限：单事件 ≤ 2 MiB（`MAX_EVENT_BYTES`）；`content` 字段有独立长度上限，超限 400。
- 签名：五段 JSON，PATH 逐字符为 `/api/quant/integration/dify/v1/seminar-events`；**不接受 query**，出现 query 直接拒绝。
- 期望：`200 {receipt…}`；同 `externalArtifactKey` 重复投递按幂等回执。

### E5 报告上传（PS-1，multipart）

```http
POST /api/quant/integration/dify/v1/reports
Content-Type: multipart/form-data
```

表单字段（全必填）：

| 字段 | 约束 |
|---|---|
| `PCode` | `^[0-9]{19}$` |
| `TASCode` | `^[A-Za-z0-9_-]{1,24}$` |
| `symbol` | 1–64，不带交易所后缀 |
| `market` | 本期 `a_share` |
| `externalReportId` | 1–128 |
| `externalArtifactKey` | 1–128 |
| `artifactVersion` | 1–64，内容变化必须递增 |
| `sha256` | 64 位小写 hex，必须等于文件字节哈希 |
| `schemaVersion` | 固定 `qpf.ta.report.v1` |
| `file` | ≤ 20 MiB |

**multipart 十二段签名原文**（`HmacCanonical.multipart`）：

```text
POST
/api/quant/integration/dify/v1/reports
<10 位>
<22–128 位>
<fileSha256>
<PCode>
<TASCode>
<…>
<…>
<…>
<…>
<…>
```

> 同样只有值、无 `name=` 前缀（12 行，顺序即上表字段顺序）。

- 签的是**文件原始字节哈希 + 7 个表单值**，不是 multipart 整包（boundary 每次不同）。
- 期望：`200 {ok,objectKey,sha256,sizeBytes,mime,uploadedAt}`；同版本同 sha 返回原 objectKey；同版本异 sha / 同 sha 异外部 ID → 409；sha 不符 → 400 `SHA_MISMATCH`；MIME 不允许 → 400 `MIME_NOT_ALLOWED`；>20 MiB → 400 `SIZE_EXCEEDED`。
- 附带下载：`GET /api/quant/integration/dify/v1/reports/{pcode}/{tasCode}`（空 body，签名第五段用 `e3b0c442…b855`）。

## 2 Dify HTTP 节点配置

| 项 | 值 |
|---|---|
| URL（E2） | `${QPF_BASE}/api/quant/agent/data/v1/readiness` |
| URL（E3） | `${QPF_BASE}/api/quant/agent/data/v1/<dataset 斜杠化>` |
| Method | POST（E1 为 GET） |
| Headers | `Content-Type: application/json`、`X-Key-Id`、`X-Timestamp`、`X-Nonce`、`X-Signature`、`X-Request-Id`；E1 不带签名头 |
| Body | 见 §1 各样例；**签名必须对最终发出的字节流计算**，Dify 里不要用「先变量渲染再签名再改 JSON」的写法 |
| 超时 | 连接 3s / 读取 30s（E5 上传 60s） |
| 重试 | 仅对 5xx 与网络错误重试 3 次，间隔 1s/5s/15s；**401/400/409 不重试** |
| 幂等/去重键 | E4 用 `externalArtifactKey`；E5 用 `PCode+TASCode+artifactVersion`；重试必须复用同一 `X-Request-Id`，但 `X-Nonce` 每次都要新（服务端按 nonce 防重放，重复 nonce 会 401） |
| 时钟 | `X-Timestamp` 与服务端偏差 >5 分钟直接拒；Dify 主机需 NTP |
| 日志 | 只允许记录 `X-Request-Id`、状态码、耗时；**禁止记录 body 中的 content 与任何 secret** |

## 3 三处 token 场景

| # | 场景 | 凭据 | 头 | 适用 | 失效表现 |
|---|---|---|---|---|---|
| T1 | 后台/前端只读 | admin 登录 token（Sa-Token JWT） | `Authorization: Bearer <token>` + `clientid` | 审核页/监控页调 `GET /api/quant/data/readiness`、DQ 分页 | 401 `登录状态异常` |
| T2 | TA ↔ QuantPF 机器调用 | `TA_PS` 作用域 keyId/secret（HMAC） | `X-Key-Id/X-Timestamp/X-Nonce/X-Signature/X-Request-Id`（+`X-API-Key` 可选） | E2–E5 | 401 `UNAUTHORIZED`；IP 不在白名单 → 403 `AUTH_IP_DENIED` |
| T3 | Dify 内部只读 | `X-Internal-Token` | `X-Internal-Token` | `/api/quant/agent/v1/**`（材料/claim/指标/闸门/run） | 401/403，且只允许 GET |

补充：`/api/quant/agent/data/v1/**` 对 Sa-Token 放行，但**不等于无鉴权**——由 IP 白名单 + HMAC 双重把关；`/health` 豁免 HMAC 但仍在 IP 白名单内。

## 4 验收判据（≥20 条）

**签名与安全**

1. E2–E5 用正确 keyId/secret 签名 → 200；改一个字节 → 401。
2. canonical 末尾多一个 `\n` → 401（分隔符固定）。
3. `X-Timestamp` 偏差 6 分钟 → 401。
4. 同一 `X-Nonce` 二次使用 → 401。
5. 非白名单 IP 调 E2 → 403 `AUTH_IP_DENIED`。
6. E4 带 query 参数 → 拒绝。
7. `X-Request-Id` 重复投递（同 body）→ 幂等回执，不产生第二条记录。

**D0 契约**

8. E2 返回 `schemaVersion=qpf.agent.data.v1`，`data.datasets` 恒为 26 行。
9. 每行键集合恰为 `{name,status,coverage,count,missingReason}`。
10. `dataStatus=READY` 时全部 26 行 status=READY 且 count 非空。
11. `NOT_READY` 的接口 `data` 必须为 `null`，不得返回空数组冒充。
12. `PARTIAL` 时键位齐全、缺值字段为 `null`，且 `missing` 非空。

**数据集行为**

13. `market.bars` 真实数据：窗口 15 行 / 全表 18 行（当前快照）。
14. `market.calendar` count=365，coverage 覆盖全年。
15. `fundamentals.profile` 必须 NOT_READY，理由含 `profile 未接入`。
16. 空表数据集返回 `无数据源：<table> 0 行（未采集）`，不得返回 200 READY。
17. SPARSE 数据集有历史且窗口为空 → READY + `items=[]`，`missing=[]`。

**E4/E5 业务**

18. E4 报告 `externalArtifactKey` 重复 → 幂等，不重复入库。
19. E4 事件 >2 MiB → 400。
20. E5 同版本同 sha 重传 → 返回同一 `objectKey`。
21. E5 同版本不同 sha → 409 `REPORT_IDENTITY_CONFLICT`。
22. E5 声明 sha 与文件不符 → 400 `SHA_MISMATCH`。
23. E5 `artifactVersion` 未递增但内容变化 → 409。
24. E5 `file` 为 zip → 400 `MIME_NOT_ALLOWED`；>20 MiB → 400 `SIZE_EXCEEDED`。

**可观测与运维**

25. 每次调用在 `quantpf_audit_record` 留痕，含 `X-Request-Id`，且 JSON 有效。
26. DQ 页 `dq_open` 与直查 SQL 一致；SYNTH 占位行可被识别。
27. 前端审核页 count 列显示「窗口/全表」双值，且与 SQL 自洽。
28. `/health` 的 version 与发布单一致；瘦包/旧包会被此探针识别为不一致。

## 5 联调前待回填（阶段 0.5）

- TA 证书 SHA-256 指纹（`QPF_TA_TLS_SHA256`）与信任链文件。
- 双向白名单：本系统出站 IP、TA 入站 IP（逐条，禁网段/通配）。
- 五套 KEY 的 env 注入核对（Dify / TA / MinIO / MySQL / Tushare），只核存在性与长度，不打印明文。

## 6 本轮范围声明

- 只出清单：未改任何代码、契约、迁移、阶段 4/5 逻辑。
- 与前序结论一致：`quantpf_research_dataset_readiness` 只有 `create_time` / `coverage_to`，**没有采集时间戳**；「最近采集时间」继续用 `max(coverage.to)` 近似，不再找新字段。