-- ============================================================
-- quantpf_dify_app 配置记录补全（2026-12-06）
-- 背景：Dify 工作室里有 11 个应用，本表原先只有 2 行（agent / workflow），
--       导致「系统管理 - Dify 应用」页面与 Dify 实际清单不一致。
-- 本脚本把 11 个应用全部落成配置行：8 个 QPF-01..08 + agent + 26-dataset 推送 + 历史 PoC（停用）。
--
-- 约定：
--   * api_key_ref 用 file: 引用（禁止明文）；文件由 tools/sync-dify-key-files.sh 从
--     ~/.qpf-secrets/dify-apps.env / dify.env 生成，改完 key 重新执行该脚本 + 页面点「刷新缓存」即生效，
--     不需要重启进程（env: 引用做不到这点，只能在启动时读一次）。
--   * api_key_hint 只存后 4 位，便于辨识，本身不是密钥。
--   * app_code 与 DifyAppType 解耦（表内路由键）；QPF-01..08 统一 qpfNN，历史 PoC 用 workflow-poc。
--   * 幂等：ON DUPLICATE KEY UPDATE 只更新名称/地址/引用/超时/备注，不改 enabled（避免覆盖人工停用）。
-- ============================================================

-- 老行纠正：app_code=workflow 实际对应「QPF 基础数据推送（26 dataset）」，
-- 原备注写成「QPF-TA桥接工作流」与 Dify 现状不符（历史 PoC 是另一个应用，见 workflow-poc）。
UPDATE quantpf_dify_app
   SET app_name      = 'QPF 基础数据推送（26 dataset）',
       api_key_hint  = 'gyCb',
       timeout_ms    = 60000,
       remark        = 'Dify app d01150a7-14c1-4268-95f4-e184ddfe59c0；按 dataset 逐条 POST payload_json，26 个 dataset 顺序推送',
       update_time   = NOW()
 WHERE app_code = 'workflow' AND del_flag = '0';

-- 存量两行也切到 file: 引用：与新增行统一「改完刷新缓存即生效」的口径。
UPDATE quantpf_dify_app SET api_key_ref = 'file:C:/Users/Administrator/.qpf-secrets/keys/DIFY_AGENT_API_KEY.key', update_time = NOW()
 WHERE app_code = 'agent' AND del_flag = '0';
UPDATE quantpf_dify_app SET api_key_ref = 'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_API_KEY.key', update_time = NOW()
 WHERE app_code = 'workflow' AND del_flag = '0';

INSERT INTO quantpf_dify_app
 (pk_id, app_code, app_name, app_mode, base_url, api_key_ref, api_key_hint, enabled, timeout_ms,
  usage_scope, direction, remark, create_time, update_time)
VALUES
 (2129000000000000201,'qpf01','QPF-01 行情与量能接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_MARKET.key','GXMm','Y',60000,'QPF','OUT',
  'Dify app 8853fa53-32cb-4c82-8b1a-4d3e4817f7d9；market.bars/snapshot/calendar/corporate-actions/context',NOW(),NOW()),
 (2129000000000000202,'qpf02','QPF-02 资讯与公告接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_NEWS.key','Y84r','Y',60000,'QPF','OUT',
  'Dify app 6242d877-240b-4120-85b9-643eed221413；news.ticker/announcements/industry/market',NOW(),NOW()),
 (2129000000000000203,'qpf03','QPF-03 情绪接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_SENTIMENT.key','PfcH','Y',60000,'QPF','OUT',
  'Dify app bdb7381f-5c5d-48a3-bba3-d7c74e12e853；sentiment.summary/posts',NOW(),NOW()),
 (2129000000000000204,'qpf04','QPF-04 宏观与基本面接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_MACRO.key','xJsQ','Y',60000,'QPF','OUT',
  'Dify app 8d0a0e3b-d57a-4ac9-b997-d2a9cdd347ba；macro.series/events、fundamentals、industry.indicators',NOW(),NOW()),
 (2129000000000000205,'qpf05','QPF-05 资金与全球接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_CAPITAL.key','q8It','Y',60000,'QPF','OUT',
  'Dify app 8da290e0-faa4-4869-9d40-4412a7c8e95e；capital.flows、futures、global.positioning、funds.data',NOW(),NOW()),
 (2129000000000000206,'qpf06','QPF-06 风险与参考接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_REF.key','tDQM','Y',60000,'QPF','OUT',
  'Dify app 259fa951-ff2d-4d9b-ac4b-2519cec99d6e；knowledge.search、risk.events、reference.dictionary/trading-constraints',NOW(),NOW()),
 (2129000000000000207,'qpf07','QPF-07 研讨报告回写接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_WRITEBACK.key','AsjW','Y',60000,'QPF','OUT',
  'Dify app cb179327-1dd7-4478-9668-6d0c7b1ecb04；multipart 十二段签名（E5 报告回写，409=REPORT_IDENTITY_CONFLICT）',NOW(),NOW()),
 (2129000000000000208,'qpf08','QPF-08 研讨事件回传接口','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_EVENT.key','1ALZ','Y',60000,'QPF','OUT',
  'Dify app 1906076e-b8d1-49d8-a72d-a83f4a3ad372；JSON 直通五段签名（E4 事件回传，202=受理）',NOW(),NOW()),
 (2129000000000000209,'workflow-poc','QPF-TA桥接工作流（历史PoC副本·勿用）','workflow','http://127.0.0.1:3000/v1',
  'file:C:/Users/Administrator/.qpf-secrets/keys/QPF_DIFY_KEY_TA_POC.key','w0Wz','N',60000,'QPF','OUT',
  'Dify app a9582499-d85d-4438-b9c5-49423120970a；历史 PoC 副本，仅供追溯，禁止启用；现役推送见 app_code=workflow',NOW(),NOW())
ON DUPLICATE KEY UPDATE
  app_name     = VALUES(app_name),
  app_mode     = VALUES(app_mode),
  base_url     = VALUES(base_url),
  api_key_ref  = VALUES(api_key_ref),
  api_key_hint = VALUES(api_key_hint),
  timeout_ms   = VALUES(timeout_ms),
  remark       = VALUES(remark),
  update_time  = NOW();

-- 校验：应返回 11 行（agent、workflow、qpf01..qpf08、workflow-poc）
SELECT app_code, app_name, app_mode, enabled, api_key_ref, api_key_hint
  FROM quantpf_dify_app WHERE del_flag = '0' ORDER BY app_code;
