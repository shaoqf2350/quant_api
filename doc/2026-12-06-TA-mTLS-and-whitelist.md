# TA 双向 mTLS 指纹与白名单取证清单（阶段 0.5）

> 状态：**只出文档 + 校验脚本，不做联调**。本文件不含任何密钥值；KEY 只允许经 env 注入。
> 依据：详设 §2.11（HTTPS 强制）、§4.3（HMAC canonical）、PS-1/PS-2 联调前置。
> 生成日期：2026-12-06；适用：TA ↔ QuantPF 双向 TLS。

## 1 TA 侧 HTTPS 证书 SHA-256 指纹（双向 TLS）

### 1.1 取法（三种，任选其一，结果必须一致）

**A. OpenSSL（Linux / macOS / Git Bash）**

```bash
openssl s_client -connect ta.example.com:443 -servername ta.example.com </dev/null 2>/dev/null \
  | openssl x509 -noout -fingerprint -sha256 -dates -subject -issuer
# 输出形如：SHA256 Fingerprint=AA:BB:CC:...（去掉冒号、转大写后即落地值）
```

**B. 取整条证书链（双向 TLS 需要客户端信任链）**

```bash
openssl s_client -connect ta.example.com:443 -servername ta.example.com -showcerts </dev/null
# 把每段 -----BEGIN CERTIFICATE----- 另存为 ta-chain-N.pem，再逐个算：
openssl x509 -in ta-chain-0.pem -noout -fingerprint -sha256
```

**C. 本仓库脚本（Windows，无 openssl 依赖）**

```powershell
# 只打印，不落盘；可与 A/B 交叉校验
pwsh -File script/verify-ta-tls-fingerprint.ps1 -HostName ta.example.com -Port 443
# 带期望值时做比对（CI 用）：
pwsh -File script/verify-ta-tls-fingerprint.ps1 -HostName ta.example.com -Port 443 `
  -ExpectedSha256 $env:QPF_TA_TLS_SHA256
```

### 1.2 落地位置（值待填）

| 项 | 落地位置 | 形态 | 说明 |
|---|---|---|---|
| TA 证书 SHA-256 指纹 | env `QPF_TA_TLS_SHA256` | 64 位 hex（不含冒号、大写） | 只读注入；系统启动时与实连证书比对，不一致即拒绝出站 |
| TA 根/中间 CA 链 | 私密目录 `~/.qpf-secrets/ta-chain.pem`（**不入库、不入仓**） | PEM 文件 | `server.ssl.trust-store` 或 HttpClient 自定义 trust manager 读取 |
| 我方对 TA 提供的客户端证书 | `~/.qpf-secrets/qpf-client.p12` + env `QPF_TA_MTLS_PASSWORD` | PKCS#12 | 双向 TLS 的客户端侧身份 |
| 指纹核对记录 | 本文件 §1.3 表格（只写指纹前 8 位 + 有效期） | 文本 | 便于审计比对，不写私钥信息 |

### 1.3 指纹登记表（待填）

| 环境 | 主机:端口 | SHA-256（前 8 位 + 后 8 位） | notAfter | 取证人 | 取证时间 |
|---|---|---|---|---|---|
| TA-UAT | `ta-uat.________:443` | `________…________` | `____-__-__` | | |
| TA-PROD | `ta.________:443` | `________…________` | `____-__-__` | | |

### 1.4 脚本自检（本机实测，非 TA 主机）

```text
target=www.baidu.com:443 sni=www.baidu.com
subject     : CN=baidu.com, O="Beijing Baidu Netcom Science Technology Co., Ltd.", L=Beijing, S=Beijing, C=CN
issuer      : CN=GlobalSign RSA OV SSL CA 2018, O=GlobalSign nv-sa, C=BE
notBefore   : 2026-07-09 02:32:55Z
notAfter    : 2027-01-24 02:32:55Z
sha256      : CA:56:88:C5:52:68:51:90:E9:8B:94:C4:0E:94:F8:42:EE:7F:DA:39:B0:88:46:FB:D4:D7:E2:ED:72:11:B4:F2
sha256_plain: CA5688C552685190E98B94C40E94F842EE7FDA39B08846FBD4D7E2ED7211B4F2
```

说明：该次仅证明脚本能连通 TLS 并算出指纹；TA 正式指纹待 §1.3 表格填写。

## 2 双向白名单（值待用户填）

### 2.1 本系统 → TA（出站）

| # | 方向 | 用途 | 源（本系统） | 目标（TA） | 端口/协议 | 状态 |
|---|---|---|---|---|---|---|
| O-1 | 出站 | PS-1 报告上传（multipart） | `__.__.__.__`（待填） | `ta.________`（待填） | 443 / HTTPS | 待填 |
| O-2 | 出站 | PS-2 回执/状态查询 | `__.__.__.__`（待填） | `ta.________`（待填） | 443 / HTTPS | 待填 |
| O-3 | 出站 | Dify 应用调用（如走公网） | `__.__.__.__`（待填） | `dify.________`（待填） | 443 / HTTPS | 待填 |

- 若多出口（NAT 池 / 双活），**每个出口 IP 单列一行**，不允许写成网段。
- 出站还需在 TA 侧登记；登记来源为本表 O-* 行。

### 2.2 TA → 本系统（入站）

| # | 方向 | 用途 | 源（TA） | 目标（本系统） | 端口/协议 | 状态 |
|---|---|---|---|---|---|---|
| I-1 | 入站 | PS-1 报告上传回调 | `__.__.__.__`（待填） | `qpf.________`（待填） | 443 / HTTPS | 待填 |
| I-2 | 入站 | AGENT-DATA 25 接口 + readiness | `__.__.__.__`（待填） | `qpf.________`（待填） | 443 / HTTPS | 待填 |
| I-3 | 入站 | 运维/健康检查（可选） | `__.__.__.__`（待填） | `qpf.________`（待填） | 443 / HTTPS | 待填 |

- 入站白名单由 `IntegrationIpGuardFilter` 生效（详设 §5.10.0）；本表值需同步进 `QPF_INTEGRATION_IP_ALLOWLIST`（逗号分隔，**禁通配符**）。
- 现行配置名与代码一致：`quantpf.integration.ip-allowlist`。

### 2.3 校验规则

1. 每条白名单必须是**单个 IPv4/IPv6 字面量**，不含 `*`、网段或域名。
2. 入站与出站分别登记，不得复用同一行。
3. 变更需走变更单；本表与 env 不一致时以 env 为准，并在本表追加修订记录。

| 修订 | 日期 | 变更内容 | 操作人 |
|---|---|---|---|
| v1 | 2026-12-06 | 初版清单（值为占位） | QuantPF |

## 3 五套 KEY 占位清单（仅 env 注入）

> 铁律：**禁入库、禁打印、禁入仓、禁写日志**。运维只在本机导出 env 后启动进程；排障时只允许输出"是否存在/长度/指纹前 6 位"。

| # | 用途 | env 变量（占位） | 取用点 | 泄露处置 |
|---|---|---|---|---|
| K-1 | Dify 应用 API Key | `QPF_DIFY_API_KEY` | `DifyAppController` → Dify HTTP | 立即在 Dify 控制台轮换 + 审计 24h 调用 |
| K-2 | TA 双向认证/签名 | `QPF_TA_KEY_ID` / `QPF_TA_HMAC_SECRET` / `QPF_TA_MTLS_PASSWORD` | PS-1/PS-2、AGENT-DATA HMAC | 轮换 key 并重签 canonical；通报 TA |
| K-3 | MinIO 访问 | `QPF_MINIO_ACCESS_KEY` / `QPF_MINIO_SECRET_KEY` | `SeminarArtifactStorage` | 轮换 + 校验桶策略与对象 ACL |
| K-4 | MySQL 连接 | `QPF_DB_URL` / `QPF_DB_USER` / `QPF_DB_PASSWORD` | 数据源 | 轮换账号口令 + 审计慢查询 |
| K-5 | Tushare Token | `QPF_TUSHARE_TOKEN` | `TushareClient` | 控制台重置；注意接口配额会随 token 重置 |

### 3.1 自检要求（启动期）

- 任一 KEY 缺失：**不阻断启动**，但对应能力降级为 NOT_READY/跳过采集，并在 readiness 的 `source.membership` 反映。
- 任一 KEY 出现在仓库/日志：CI 侧用 token 前缀（取 env 的前 4 位，不写字面量）与 `secret|password` 关键字双查，命中数必须为 0 才允许合并。
- 打印约束：只允许 `length=` 与 `sha256[:6]`，禁止拼接明文。

## 4 阶段 0.5 交付物清单

| 交付物 | 路径 | 状态 |
|---|---|---|
| 本取证清单 | `doc/2026-12-06-TA-mTLS-and-whitelist.md` | ✅ |
| 指纹校验脚本 | `script/verify-ta-tls-fingerprint.ps1` | ✅ |
| 白名单登记表 | 本文件 §2（值待用户填） | ⏳ 待填 |
| KEY 注入核对 | 本文件 §3（值待 env 注入） | ⏳ 待注入 |
| 联调 | —— | 本阶段不做 |