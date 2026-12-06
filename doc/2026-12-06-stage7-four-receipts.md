# 阶段 7 联调四条回执（E2/E3/E4/E5）与签名工具固化（R29）

> 日期：2026-12-06
> 本轮无代码改动（除文档），以满足硬线为准：签名一律走 `tools/probe-integration.py`，不手搓。

## 0 签名工具（硬线 1）

`D:/workspace/quant/tools/probe-integration.py`，本轮全部调用均使用它，`--show-canonical` 打印原文。

原文**不带** `name=` 前缀（与服务端 `HmacCanonical.segment()` 一致）：

```text
JSON      : METHOD \n PATH \n timestamp \n nonce \n sha256hex(body)
multipart : POST  \n PATH \n timestamp \n nonce \n fileSha256 \n pcode \n tasCode \n
            externalReportId \n externalArtifactKey \n artifactVersion \n symbol \n market
```

**Windows/PowerShell 关键坑**：`--body '{"a":"b"}'` 会被 PS 重新引号化，服务端收到坏 JSON → `HTTP 200 {"code":400,"msg":"请求参数格式错误"}`。
本轮改为 `--body-file <file>`（UTF-8 无 BOM）后即 200。这不是签名问题，是 shell 传参问题。

反证：`--wrong-canonical` 会稳定得到 401 `AUTH_SIGNATURE_INVALID`，证明前缀写法必错。

## 1 环境（硬线 3）

在跑的进程参数（pid 22416，8443）：

```text
--quantpf.research.seminar.callback.enabled=false          # 旧开关保持 false
--quantpf.research.seminar.ta.callback.enabled=true        # PS-2 走这条
--quantpf.research.seminar.artifact-oss-key=qpf-private
```

## 2 双探针（硬线 5）

```text
python tools/probe-integration.py --path /api/quant/agent/data/v1/health --method GET --unsigned
HTTP 200  requestId=probe-6e79bc29
{"ok":true,"service":"quantpf-agent-data","time":"2026-12-06T04:49:36.203901Z","version":"V1.3.3"}

python tools/probe-integration.py --path /auth/code --method GET --unsigned
HTTP 200  requestId=probe-76a28dc0
{"code":200,"data":{"captchaEnabled":false,"uuid":null,"img":null},"msg":"操作成功"}
```

## 3 E2 / E3 回执原文

### E2 readiness（`--body-file`）

```text
HTTP 200  requestId=probe-049a9e3e
{"schemaVersion":"qpf.agent.data.v1","ok":true,"dataStatus":"READY","asOf":"2026-12-06T00:00:00Z",
 "analysisDate":"2026-12-06","marketTimezone":"Asia/Shanghai",
 "source":{"provider":"tushare","interface":"readiness","membership":"UNKNOWN",
           "fetchedAt":"2026-12-06T04:49:59.172828Z"},
 "data":{"ready":true,"datasets":[
   {"name":"readiness","status":"READY","coverage":{"from":null,"to":null},"count":25,"missingReason":null},
   {"name":"market.bars","status":"READY","coverage":{"from":"2026-11-30","to":"2026-12-04"},"count":15,"missingReason":null}]},
 "missing":[],"warnings":[]}
```

### E3 market.snapshot

```text
HTTP 200  requestId=probe-fa868f41
{"schemaVersion":"qpf.agent.data.v1","ok":true,"dataStatus":"READY",...
 "data":{"symbol":"600000","tradeDate":"2026-12-04","last":"10.41000000","changePct":null,
 "open":"10.40000000","high":"10.44000000","low":"10.15000000","close":"10.41000000",
 "volume":"78101866.00000000","amount":"804847063.00000000","turnoverRate":"0.23450000",
 "volumeRatio":"0.94000000"},"missing":[],"warnings":[]}
```

### E3 market.context

```text
HTTP 200  requestId=probe-024ab5b7
{"schemaVersion":"qpf.agent.data.v1","ok":true,"dataStatus":"PARTIAL",...
 "data":{"benchmark":{"code":"000300","returns":-0.01409596},"sector":null,
 "symbolReturns":-0.01327014,"excessReturns":8.258199999999997E-4,"breadth":null,
 "volatility":{"atrPct":null,"histVol20d":null,"maxDrawdown250d":null}},
 "missing":[{"dataset":"market.context","reason":"本地无行业映射"},{"dataset":"market.context","reason":"本地无全市场数据"},
 {"dataset":"market.context","reason":"窗口不足"},{"dataset":"market.context","reason":"不足 20 根"},
 {"dataset":"market.context","reason":"不足 250 根"}],"warnings":[]}
```

## 4 E4 TA PS-2（硬线 3：期望 202，已达成）

报文契约（从 `TaSeminarEvent` 反推，字段名大小写敏感）：`schemaVersion=qpf.ta.event.v1`、`eventId=evt-…`、`eventSequence`、
**`PCode`（大写）**、**`TASCode`（大写）**、`market`、`symbol`、`status`、`decision`、`summary`、`report{7 字段}`、
`reportPending`、`attempt`、`completedAt`、`warnings`。

```text
python tools/probe-integration.py --path /api/quant/integration/dify/v1/seminar-events \
  --key-id qpf-test-ta-ps-80124df4 --secret-env QPF_HMAC_TEST_TA_PS --body-file .tmp/e4b4.json

HTTP 202  requestId=probe-32df34eb
{"ok":true,"receiptId":"2129438589300379648","status":"ACCEPTED"}
```

服务端：`PS-2 出口：status=ACCEPTED，receiptId=2129438589300379648，eventId=evt-r29-0003，requestId=probe-32df34eb，durationMs=63`

踩坑记录（三次 400，均为报文契约而非签名）：
`INVALID_SCHEMA(字段 schemaVersion)` → `INVALID_SCHEMA(字段 PCode)` → `INVALID_SCHEMA(字段 report)`。
即：`schemaVersion` 必须是 `qpf.ta.event.v1`；`PCode/TASCode` **必须大写**；DONE 事件必须带 `report`。

## 5 E5 PS-1 报告上传（硬线 2：TA_PS 作用域）

`verifyMultipart` 固定 `TA_PS`，**不需要** `PS_TA` 密钥，本轮未再申请注入。

首次调用（幂等命中，同 pcode/tas/version/sha）：

```text
HTTP 200  requestId=probe-870d6305
{"ok":true,"objectKey":"quant/research/test/seminars/2126973728716886016/TDL-1/0c42edb6….md",
 "sha256":"0c42edb6862d1a21a85c1f144654546948c62efe7fc46940c7d9c7718f3c0546",
 "sizeBytes":927,"mime":"text/markdown","uploadedAt":"2026-12-06T04:42:05.642Z"}
服务端：PS-1 验签通过：keyId=qpf-test-ta-ps-80124df4，pcode=2026120600000000001，tasCode=TDL-1，
        artifactVersion=1，fileBytes=927，fileSha256=0c42edb6…  → PS-1 幂等命中
```

新内容、版本 2 的**真实上传**（1 KB）：

```text
python tools/probe-integration.py --multipart --pcode 2026120600000000001 \
  --artifact-version 2 --report-id TA-RPT-20261206-0002 --file .tmp/r29-report-v2.md

HTTP 200  requestId=probe-1becab18
{"ok":true,"objectKey":"quant/research/test/seminars/2126973728716886016/TDL-1/b12345d46d0cc9fd60e268aab91039fb5b8f9104af7227c59649dd598c9bb59c.md",
 "sha256":"b12345d46d0cc9fd60e268aab91039fb5b8f9104af7227c59649dd598c9bb59c",
 "sizeBytes":1024,"mime":"text/markdown","uploadedAt":"2026-12-06T04:52:20.801933100Z"}
```

**未出现 503 STORAGE_UNAVAILABLE**。两处配置实测：

```text
sys_oss_config: qpf-private | status=Y | bucket=qpf-acceptance | endpoint=127.0.0.1:9000
MinIO 9000     : listening=True
```

顺带一条契约行为：同 pcode/tas **同版本**但换 `externalReportId` → `409 REPORT_IDENTITY_CONFLICT`（符合 §5.7）。

## 6 日志口径（硬线 5）

```text
logs/backend-8443.log : "secret 环境变量不存在" 计数 = 0
```

本轮四条调用全部通过验签，无 secret 解析失败。

## 7 回归（硬线 5）

`mvn -o -Dspring-boot.repackage.skip=true -pl quantpf-modules/quantpf-research,ruoyi-admin -am test`（未重新打包，避免瘦包）

```text
[INFO] Tests run: 225, Failures: 0, Errors: 0, Skipped: 0
[INFO] Tests run: 173, Failures: 0, Errors: 0, Skipped: 11
```

225 + 173 = 398，Skipped = 11。

## 8 Dify→TA（硬线 6）

**未接线**。等 TA 提供接收端 URL / token / 字段后，按交付包 08 操作单接，再接一次 `/v1/workflows/run` 复跑。
`tools/dify-http-node-skeleton.json` 保持占位，不作为已接线的证据。
