package com.quantpf.web.integration;

import com.quantpf.collector.model.AlertNotice;
import com.quantpf.collector.port.CollectorAlertPublisher;
import lombok.RequiredArgsConstructor;
import org.dromara.system.api.MessageService;
import org.dromara.system.api.domain.PushPayloadDTO;
import org.springframework.stereotype.Component;

/**
 * 采集告警 → QuantPF 内部系统消息（阶段 1）。
 *
 * <p>复用既有 {@link MessageService#publishAll(PushPayloadDTO)}：全局广播写入 sys_message，
 * 所有已登录用户在消息盒子「系统」标签可见；不接企微/短信/邮件，不推给 TA。
 * 文本由引擎生成，只含来源编码/展示名/状态/错误码等，不含密钥或内网地址。</p>
 */
@Component
@RequiredArgsConstructor
public class CollectorAlertPublisherImpl implements CollectorAlertPublisher {

    private final MessageService messageService;

    @Override
    public void publish(AlertNotice notice) {
        // type=message, source=backend → SysMessage 分类为 system（消息盒子「系统」）
        PushPayloadDTO payload = PushPayloadDTO.of("message", "backend", notice.message(), notice.data());
        messageService.publishAll(payload);
    }
}
