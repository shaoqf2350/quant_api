package com.quantpf.research.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模块二「研究与候选发现」配置属性。
 *
 * <p>对应 {@code application.yml} 的 {@code quantpf.research.*} 配置块
 * （《详设_2 代码落地指导文档》§2.6）。只承载配置，不含业务逻辑。</p>
 *
 * @author QuantPF
 */
@Data
@Component
@ConfigurationProperties(prefix = "quantpf.research")
public class ResearchProperties {

    /** 任务队列（Redis Stream）配置 */
    private Queue queue = new Queue();

    /** Dify Workflow 调用配置 */
    private Dify dify = new Dify();

    /** TradingAgents 多智能体配置 */
    private Agent agent = new Agent();

    /** 每日速递配置 */
    private Brief brief = new Brief();

    /** 研究问答配置 */
    private Qa qa = new Qa();

    /** 通知配置 */
    private Notify notify = new Notify();

    /** Dify(TA) 内部只读接口配置 */
    private AgentApi agentApi = new AgentApi();

    /**
     * 任务队列配置（详设文档 §1.7）。
     */
    @Data
    public static class Queue {
        /** 任务队列 Redis Stream 键 */
        private String streamKey = "quant:research:queue:task";
        /** 消费者组名称 */
        private String consumerGroup = "quantpf-research";
        /** 有界重试上限 */
        private int retryMax = 2;
        /** 重试退避秒数 */
        private int retryBackoffSeconds = 30;
        /** 补偿扫描 cron（超时/可重试任务扫表兜底） */
        private String deadLetterScanCron = "0 */5 * * * ?";
    }

    /**
     * Dify Workflow 调用配置（详设文档 §2.4）。
     */
    @Data
    public static class Dify {
        /** 任务类型 → Dify Workflow 名称映射（未登记类型拒绝提交，防误路由） */
        private Map<String, String> workflowMapping = new LinkedHashMap<>();
        /** Single app is valid only when its published workflow explicitly dispatches by workflowName. */
        private boolean dispatcherEnabled = false;
        /** 任务默认整体超时（秒） */
        private int defaultTaskTimeoutSeconds = 180;
    }

    /**
     * TradingAgents 多智能体配置（详设文档 §2.4/§2.6）。
     */
    @Data
    public static class Agent {
        /** 是否启用 TradingAgents 深度研究 */
        private boolean enabled = true;
        /** 一期辩论轮次上限（详设0 §5.10.3） */
        private int maxDebateRounds = 2;
        /** TA 异步 Run 轮询间隔毫秒（禁止无限轮询） */
        private long runPollIntervalMs = 2000L;
        /** TA 异步 Run 轮询次数上限 */
        private int runPollMaxAttempts = 60;
        /** 单次辩论输出 Token 上限 */
        private int maxOutputTokens = 32000;
    }

    /**
     * 每日速递配置（决策 J5）。
     */
    @Data
    public static class Brief {
        /** 是否启用每日速递 */
        private boolean enabled = false;
        /** news_code 当日序号 Redis 键前缀 */
        private String codeSeqKeyPrefix = "quant:research:brief:seq";
        /** 自动生成速递的新闻分类白名单（CSV） */
        private String autoGenerateCategories = "MACRO,POLICY,INDUSTRY,COMPANY,COMMODITY";
        /** 校验未通过不得发布 */
        private boolean publishRequireValidation = true;
    }

    /**
     * 研究问答配置（详设文档 §2.6）。
     */
    @Data
    public static class Qa {
        /** 是否启用研究问答 */
        private boolean enabled = true;
        /** 会话上下文缓存 TTL（分钟） */
        private int conversationTtlMinutes = 30;
        /** 单次问答最大引用上下文条数 */
        private int maxContextRefs = 20;
    }

    /**
     * 通知配置（决策 J3）。
     */
    @Data
    public static class Notify {
        /** 默认通知渠道（CSV：SSE,EMAIL） */
        private String channels = "SSE";
        /** 触发通知的业务事件（CSV） */
        private String onEvents = "TASK_COMPLETED,REVIEW_PENDING,HANDOFF_REJECTED,BRIEF_PUBLISHED,FACT_REVISED";
    }

    /**
     * Dify(TA) 内部只读接口配置（详设文档 §2.5）。
     */
    @Data
    public static class AgentApi {
        /** 统一基础路径 */
        private String basePath = "/api/quant/agent/v1";
        /** 内部服务 Token（仅环境变量注入；为空时拒绝一切请求，安全默认） */
        private String internalToken = "";
        /** IP 白名单（CSV，含 IPv6 环回） */
        private String allowedIps = "127.0.0.1,0:0:0:0:0:0:0:1";
    }
}
