-- Query-only news: preserve URLs and historical data, update user-facing meaning.
UPDATE sys_menu SET menu_name='新闻与材料查询', remark='新闻消息仅查询、筛选、授权原文及来源追溯，不自动分析'
WHERE component='quant/research/index' AND path='news-chain';
