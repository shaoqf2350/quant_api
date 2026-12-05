package com.quantpf.web.controller;

import com.quantpf.research.seminar.SeminarDifyGateway;
import com.quantpf.research.seminar.SeminarDispatchQueue;
import com.quantpf.research.seminar.SeminarResultPayload;
import com.quantpf.research.seminar.SeminarExternalResultPolicy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.mockito.Mockito.mock;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DifySeminarWorkflowTransportTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void doesNotAcceptTransportReceiptWithoutWorkflowAndAdapterIdentity() {
        String accepted = "{\"workflow_run_id\":\"wr-1\",\"data\":{\"status\":\"succeeded\",\"outputs\":{\"accepted\":true,\"idempotency_key\":\"idem-1\",\"agent_run_id\":\"ta-1\",\"accepted_at\":\"2026-11-28T10:00:00Z\"}}}";
        assertEquals("wr-1", DifySeminarWorkflowTransport.acknowledgement(json.readTree(accepted), "idem-1").difyRunId());
        for (String invalid : List.of("{}", accepted.replace("\"accepted\":true", "\"accepted\":false"),
            accepted.replace("idem-1", "different"), accepted.replace("wr-1", ""), accepted.replace("ta-1", ""))) {
            assertThrows(RuntimeException.class, () -> DifySeminarWorkflowTransport.acknowledgement(json.readTree(invalid), "idem-1"));
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void noExternalCapabilityIsAdvertisedWithoutAConfiguredGatewayAndGrant() {
        ObjectProvider<SeminarDifyGateway> gateway = mock(ObjectProvider.class);
        ObjectProvider<SeminarExternalResultPolicy> policy = mock(ObjectProvider.class);
        var queue = new SeminarDispatchQueue(new JdbcTemplate(), new cn.hutool.core.lang.Snowflake(29, 29), gateway, policy);
        assertFalse(queue.supports("CN_STOCK", "STOCK", "EXTERNAL_RESEARCH"));
        assertThrows(RuntimeException.class, () -> DifySeminarWorkflowTransport.workflowUri("http://example.com/v1"));
    }
}
