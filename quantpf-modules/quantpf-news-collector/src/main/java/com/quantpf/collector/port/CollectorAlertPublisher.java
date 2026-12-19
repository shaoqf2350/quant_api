package com.quantpf.collector.port;

import com.quantpf.collector.model.AlertNotice;

/**
 * 告警发布出口。实现放在 ruoyi-admin，复用既有 {@code MessageService.publishAll(PushPayloadDTO)}：
 * 全量广播存入 sys_message，所有已登录用户在消息盒子「系统」标签可见；
 * 不接企微/短信/邮件，不推给 TA。
 */
public interface CollectorAlertPublisher {

    void publish(AlertNotice notice);
}
