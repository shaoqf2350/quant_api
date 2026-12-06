# 本系统 ↔ Dify 接入配置 与 TA 交付物（2026-12-06）

> 结论先行：**Dify 侧配置未完成，卡在"控制台登录"与"作用域缺口"两件外部事**；证书与 KEY **已生成完毕**，可直接交付 TA。
> 本文所有"实测"均为 2026-12-06 10:35–10:50 本机结果；不含任何密钥明文。

## 1 现状实测（先对齐事实）

| # | 项 | 实测结果 |
|---|---|---|
| 1 | Dify 部署 | Docker，`langgenius/dify-api:1.19.0`，nginx `:3000`/`:443`；`docker-api-1` healthy 9 天；`agent_backend` 在反复重启（与本任务无关） |
| 2 | 既有应用 | `QPF-TA桥接工作流`（workflow，draft 3 节点）、`我的量化机器人`（agent-chat） |
| 3 | 既有工作流内容 | `start(request_json)` → `code`（算 HMAC）→ …；**代码节点里硬编码了 `QPF-POC-SECRET-20261204`**，属 POC 遗留，必须替换为 code node 从环境变量取 |
| 4 | 我方机器契约作用域 | `IntegrationHmacFilter:58` 对 `/api/quant/agent/data/v1/**` **只接受 `TA_PS`**；枚举里没有"Dify → 我方"的作用域 |
| 5 | 用 `DIFY_TA` 的 key 实测 | `GET /api/quant/agent/data/v1/datasets/market.bars`（自算签名）→ `401 AUTH_KEY_UNKNOWN`：说明**IP 放行、验签链路可达**，卡在"KEY_ID 不属于本作用域 / secret 未注入" |
| 6 | 白名单 | `quantpf.integration.allowed-ips` 当前仅回环；Dify 容器源 IP 为 `172.19.0.x`，未登记即 403 |
| 7 | HMAC secret | DB 里 `secret_ref=env:QPF_HMAC_TEST_*`，当前进程**未注入**任何 `QPF_HMAC_*` → 即使放行也解析失败 |
| 8 | HTTPS | 未启用（无 `server.ssl.*`）；证书已签发待挂 |

## 2 两条路线（必须二选一，别混用）

### 2.1 路线 A（推荐）：本系统 → Dify 推送（PUSH）

- 数据流：我方采集/切片 → `POST {DIFY}/v1/workflows/run`（Bearer `QPF_DIFY_API_KEY`）→ Dify workflow 收到 `payload_json` → End 输出。
- 优点：**不需要**改我方作用域、不需要白名单放行入站、不需要给 Dify 发证书；Dify 只作消费方，符合其定位。
- 我方已有客户端：`DifyAppController` + `QPF_DIFY_API_KEY`（K-1）。
- Dify 侧只需 1 个 workflow（3 节点，见 §3.1）。

### 2.2 路线 B：Dify → 本系统 拉取（PULL）

- 数据流：Dify HTTP 节点 + code 节点算 HMAC → `GET /api/quant/agent/data/v1/**`。
- 必须同时补齐 3 件，缺一即 401/403：
  1. **作用域**：新增 `DIFY_PS`（或允许 `DIFY_TA` 走 agent-data），改 `IntegrationChannel` + `IntegrationHmacFilter` + 新增 key 行；**属代码变更，本轮未做**。
  2. **白名单**：给 `dify-api` 容器固定 IP（compose `networks.<net>.ipv4_address`），把该 IP 单条写进 `quantpf.integration.allowed-ips`（**禁网段/通配**）。
  3. **secret 注入**：后端进程 `QPF_HMAC_TEST_DIFY_TA` 等 env 存在。
- 另需 HTTPS（mTLS 才成立）。

> 裁定：**先做路线 A**（本轮目标"把基础数据传给 Dify"即可满足）；路线 B 留待 TA 联调后再评估——它会把"机器契约暴露给第三个进程"，收益低、风险高。

## 3 可直接粘贴的配置

### 3.1 Dify 工作流（路线 A，3 节点）

```
Start（输入变量）
  payload_json : text-input（必填）    # 我方推送的 26 dataset 切片 JSON 字符串
  market       : text-input（可选）
  analysisDate : text-input（可选）
      │
Code（python3，解析+校验）
      │
End（输出）
  summary : string   ← code.summary
  datasets: string   ← code.datasets_json
```

Code 节点（可直接粘贴，Dify 代码节点签名固定 `def main(...) -> dict`）：

```python
import json

def main(payload_json: str, market: str = "", analysisDate: str = "") -> dict:
    try:
        body = json.loads(payload_json or "{}")
    except Exception as e:
        return {"summary": f"PARSE_ERROR: {e}", "datasets_json": "{}"}
    items = body.get("datasets") or []
    ready = sum(1 for i in items if i.get("status") == "READY")
    partial = sum(1 for i in items if i.get("status") == "PARTIAL")
    not_ready = sum(1 for i in items if i.get("status") == "NOT_READY")
    summary = (f"dataStatus={body.get('dataStatus')} datasets={len(items)} "
               f"READY={ready} PARTIAL={partial} NOT_READY={not_ready} "
               f"market={market or body.get('market')} analysisDate={analysisDate or body.get('analysisDate')}")
    # 只透传非空切片，避免把 26 个空壳塞给下游 LLM
    slim = [{"name": i.get("name"), "status": i.get("status"), "count": i.get("count")} for i in items]
    return {"summary": summary, "datasets_json": json.dumps(slim, ensure_ascii=False)}
```

### 3.2 路线 B 的 code 节点（备用，源码已对齐 `HmacCanonical`）

```python
import hmac, hashlib, time, uuid

EMPTY = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"

def main(secret: str, key_id: str, path: str, query: str = "") -> dict:
    ts = str(int(time.time()))
    nonce = uuid.uuid4().hex           # 32 位，符合 [A-Za-z0-9_-]{22,128}
    canonical = "\n".join(["GET", path, ts, nonce, EMPTY])
    sig = hmac.new(secret.encode(), canonical.encode(), hashlib.sha256).hexdigest()
    return {"ts": ts, "nonce": nonce, "sig": sig,
            "url": path + ("?" + query if query else ""),
            "headers_json": f'{{"X-Key-Id":"{key_id}","X-Timestamp":"{ts}",'
                            f'"X-Nonce":"{nonce}","X-Signature":"{sig}",'
                            f'"X-Request-Id":"{uuid.uuid4()}"}}'}
```

> `secret` 从 Dify 的 **环境变量** 取（工作流"环境变量"或 `.env` 注入），**禁止**写进代码节点——现存的 `QPF-POC-SECRET-20261204` 就是反例。

## 4 我卡在哪（需要你/DSH 各做一步）

| # | 阻塞 | 归属 | 解除方式 |
|---|---|---|---|
| B-1 | Dify 控制台无法程序化登录（密码字段要求 base64，且 `INIT_PASSWORD` 已空、setup 已完成） | 你 | 给我控制台密码（或允许我用浏览器自动化登录一次），我 5 分钟建好 workflow 并发布、取 Service API Key |
| B-2 | 路线 A 需要 `QPF_DIFY_API_KEY` 注入我方进程 | DSH/运维 | 建好 app 后把 key 写进 `~/.qpf-secrets/dify.env`，后端启动时注入 |
| B-3 | 若坚持路线 B：`DIFY_PS` 作用域缺失 | DSH | 改 `IntegrationChannel` + `IntegrationHmacFilter` + 新增 key 行，单独提交 `feat(integration)` |

## 5 证书与 KEY（已完成，见交付包）

`D:/workspace/quant/delivery/2026-12-06-ta/`：

```
ca/qpf-ca.crt(+key)                 根 CA（10 年）
server/qpf-server.crt|key|p12       我方服务端证书（SAN: qpf.quantpf.local / localhost / 127.0.0.1）
ta-client/ta-client.crt|key|p12     TA 客户端证书（EKU=clientAuth）
keys/hmac-uat.env                   5 套 HMAC 密钥（600，已同步 ~/.qpf-secrets/）
keys/p12-passwords.txt              p12 口令（与 p12 分离信道传递）
manifest.md                         指纹/摘要/keyId 对照 + 签名规范 + 交接方式
```

指纹（SHA-256）：
- CA `E8:22:E0:EB:…:82:E7:36`
- 服务端 `66:86:B6:47:…:A6:C7:ED`
- TA 客户端 `66:CC:04:1A:…:DB:3B:E1:03`

`openssl verify -CAfile ca/qpf-ca.crt server/qpf-server.crt ta-client/ta-client.crt` → 两条 `OK`。

## 6 密钥纪律（复用 §5.6.8 / 0.5 清单）

1. 私钥/密钥**不入仓、不入库、不入日志**；只有 `env:` 引用可入库。
2. 交付走两条不同信道：证书一套、口令一套。
3. 打印只允许 `len=` 与 `sha256[:6]`。
4. 撤销：任一泄露 → 立即换 key 行 + 重签 canonical + 通报对端；`keys/hmac-uat.env` 重生成。
