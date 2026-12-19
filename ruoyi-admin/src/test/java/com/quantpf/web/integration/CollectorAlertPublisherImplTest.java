package com.quantpf.web.integration;

import com.quantpf.collector.model.AlertNotice;
import org.dromara.system.api.MessageService;
import org.dromara.system.api.domain.PushPayloadDTO;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 采集告警只走内部系统消息（publishAll）；无外部/TA 通知。
 */
class CollectorAlertPublisherImplTest {

    @Test
    void publishesInternalSystemMessageForAllUsers() {
        MessageService messageService = mock(MessageService.class);
        CollectorAlertPublisherImpl publisher = new CollectorAlertPublisherImpl(messageService);
        String text = "【采集告警】源「测试源」(TEST_SRC) 连续失败 3 次，已暂停自动采集；时间：2026-12-17T02:00Z";
        AlertNotice notice = new AlertNotice("TEST_SRC", "ALERT", "CONSECUTIVE_FAILURES", text,
            Map.of("sourceCode", "TEST_SRC", "event", "ALERT"));

        publisher.publish(notice);

        ArgumentCaptor<PushPayloadDTO> captor = ArgumentCaptor.forClass(PushPayloadDTO.class);
        verify(messageService).publishAll(captor.capture());
        PushPayloadDTO payload = captor.getValue();
        assertEquals("message", payload.getType());
        assertEquals("backend", payload.getSource());
        assertEquals(text, payload.getMessage());
        assertEquals("TEST_SRC", ((Map<?, ?>) payload.getData()).get("sourceCode"));
    }
}
