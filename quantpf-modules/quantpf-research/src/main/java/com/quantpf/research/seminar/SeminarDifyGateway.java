package com.quantpf.research.seminar;

import java.time.Instant;
import java.util.Map;

/** A registered Dify workflow transport; never a direct TradingAgents connection. */
public interface SeminarDifyGateway {
    Target target();

    /** Must not retransmit unless the workflow/TA adapter guarantees the same idempotency key cannot start another run. */
    Acknowledgement submit(String idempotencyKey, Map<String, Object> request);

    record Target(String environment, String provider, String principal, String workflowVersion, String promptVersion) {}
    record Acknowledgement(String difyRunId, String agentRunId, Instant acceptedAt) {}
}
