package com.quantpf.collector.port;

import com.quantpf.collector.model.CollectorMessage;
import com.quantpf.collector.model.CollectorSource;

/**
 * 采集结果写入消息中心的唯一出口（阶段 2 由 quantpf-research 的新增适配器实现）。
 *
 * <p>实现必须幂等：同一 (source_id, source_external_id) 重复发布返回 {@link SinkResult#DUPLICATE}，
 * 不得重复插入消息/版本；新消息为 {@link SinkResult#CREATED}。实现不得绕过
 * {@code quantpf_research_message_source_policy} 的来源用途开关。</p>
 */
public interface CollectorMessageSink {

    enum SinkResult { CREATED, DUPLICATE }

    SinkResult publish(CollectorSource source, CollectorMessage message) throws Exception;
}
