package com.quantpf.research.ta;

/**
 * TA-1 发送端口（详设 §5.1 服务端实现分解）。
 *
 * <p>只负责“把已冻结的外壳发出去、拿回原始响应并给出可重试性判定”，
 * 不做回执解析、不写库、不改状态。解析与落库分别由
 * {@link TaWorkflowReceiptParser} 与 {@link SeminarTaBatchService} 负责。</p>
 *
 * <p><b>实现约束</b>：HTTP 必须在事务外执行；发送前后不得持有数据库锁。
 * 日志只允许出现 pcode 与耗时，禁止记录 apiKey、Authorization 与完整请求体。</p>
 */
public interface TaWorkflowGateway {

    /**
     * 发送一次 TA-1 请求。
     *
     * @param envelopeJson Dify 请求外壳（{@code inputs.request_json} + blocking）
     * @param pcode        PCode，作为 {@code Idempotency-Key} 与日志关联键
     * @return 发送结果；网络结果未知用 {@link Outcome#UNKNOWN}
     */
    Result submit(String envelopeJson, String pcode);

    /**
     * 接收方身份，用于 outbox scope 三列与外发授权 {@code recipient_*} 比对。
     *
     * @return 不可变身份三元组
     */
    Target target();

    /** 发送结果分类。 */
    enum Outcome {
        /** 已拿到 2xx 响应，可进入回执解析。 */
        SUCCESS,
        /** 明确未受理，可安全重试（不产生副作用）。 */
        RETRYABLE,
        /** 明确拒绝，重试无意义。 */
        NON_RETRYABLE,
        /** 超时/连接中断/5xx 无响应体：可能已被受理，重试必须同 PCode。 */
        UNKNOWN
    }

    /**
     * 一次发送的结果。
     *
     * @param outcome  分类
     * @param httpStatus HTTP 状态码；网络失败时为 {@code 0}
     * @param body      响应体；非 2xx 或网络失败时为空字符串
     * @param durationMs 耗时
     * @param errorCode 稳定错误分类码，供 outbox {@code last_error_code} 使用
     */
    record Result(Outcome outcome, int httpStatus, String body, long durationMs, String errorCode) {
    }

    /**
     * 接收方身份。
     *
     * @param environment 接收方环境，如 {@code TEST}
     * @param provider    接收方提供方
     * @param principal   接收方服务主体
     */
    record Target(String environment, String provider, String principal) {
    }
}