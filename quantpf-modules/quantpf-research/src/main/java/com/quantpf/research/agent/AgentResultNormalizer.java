package com.quantpf.research.agent;

import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.AgentDebateMessage;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;

/**
 * 智能体结果静态裁剪器（《详设_2 代码落地指导文档》§2.3 AgentResultNormalizer，详设0 §5.10.4 第7条）。
 *
 * <p>Adapter 已裁剪越权执行性字段，落库前 Spring Boot 再做<strong>敏感字段二次校验</strong>：
 * 角色发言 content 中若含执行性字段（orderAction/submitOrder/下单 等关键词 JSON 字段），
 * <strong>拒收该条并 log.error 告警</strong>——Dify/TA 输出不得携带任何订单/执行语义（详设_2 §26.5 禁止项：
 * 候选只能交接模块三，不直达订单）。</p>
 *
 * <p>注意：confidence_raw（模型自报置信度）原样保存仅作展示，<strong>禁止作为概率、评分或仓位依据</strong>
 * （详设_2 §4.2 禁止通过项）。</p>
 *
 * @author QuantPF
 */
@Slf4j
public final class AgentResultNormalizer {

    /** 执行性字段关键词（JSON 字段名或明确执行指令语义；命中即整条拒收） */
    private static final String[] FORBIDDEN_TOKENS = {
        "orderAction", "submitOrder", "placeOrder", "createOrder", "executeOrder", "sendOrder",
        "tradeAction", "executeTrade", "\"action\":\"buy\"", "\"action\":\"sell\"",
        "下单", "委托下单", "报单指令", "执行交易"
    };

    /** 告警日志中 content 摘要长度（不打全文，防日志膨胀/敏感扩散） */
    private static final int LOG_SNIPPET_MAX = 200;

    private AgentResultNormalizer() {
    }

    /**
     * 单条发言安全检查：content 含执行性字段则拒收。
     *
     * @param message 待入库的角色发言
     * @return true=安全可入库；false=拒收
     */
    public static boolean isSafe(AgentDebateMessage message) {
        if (message == null || StrUtil.isBlank(message.getContent())) {
            return false;
        }
        String content = message.getContent();
        for (String token : FORBIDDEN_TOKENS) {
            if (StrUtil.containsIgnoreCase(content, token)) {
                // 越权执行性字段告警（详设0 §5.10.4 第7条）：拒收整条并留痕
                log.error("智能体发言含越权执行性字段，整条拒收并告警：keyword={}，roleCode={}，roundNo={}，contentSnippet={}",
                    token, message.getRoleCode(), message.getRoundNo(),
                    StrUtil.sub(content, 0, LOG_SNIPPET_MAX));
                return false;
            }
        }
        return true;
    }

    /**
     * 批量裁剪：过滤掉含执行性字段的发言（拒收条数 &gt; 0 时汇总告警）。
     *
     * @param messages 原始发言列表（可空）
     * @return 安全发言列表（永不 null；原文保真，不做任何"修复"或补全）
     */
    public static List<AgentDebateMessage> normalize(List<AgentDebateMessage> messages) {
        List<AgentDebateMessage> safe = new ArrayList<>();
        if (messages == null || messages.isEmpty()) {
            return safe;
        }
        int rejected = 0;
        for (AgentDebateMessage message : messages) {
            if (isSafe(message)) {
                safe.add(message);
            } else {
                rejected++;
            }
        }
        if (rejected > 0) {
            log.error("智能体发言裁剪完成：拒收 {} 条含执行性字段/空内容的发言（不得冒充完整辩论，缺失角色由 PARTIAL 列明），入库 {} 条",
                rejected, safe.size());
        }
        return safe;
    }
}
