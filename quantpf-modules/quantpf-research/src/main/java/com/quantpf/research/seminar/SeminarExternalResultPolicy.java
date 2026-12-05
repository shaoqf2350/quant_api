package com.quantpf.research.seminar;

import java.util.List;

import tools.jackson.databind.JsonNode;

/** Deployment-specific proof of current third-party model-use grants, independent of the market allowlist. */
public interface SeminarExternalResultPolicy {
    /** Optional, expressly approved grant for the specific frozen subject/field set and recipient; no network I/O. */
    default java.util.Optional<String> externalGrant(SeminarDifyGateway.Target target, JsonNode manifest, JsonNode localAuthorization) {
        return java.util.Optional.empty();
    }

    /** No network I/O: checks a freshly prepared snapshot for outbound use. Default is never to export. */
    default void requireOutbound(SeminarDifyGateway.Target target, JsonNode manifest, JsonNode authorization) {
        throw SeminarErrors.unsupported("未登记可外发的数据、接收方和工作流授权");
    }

    /** Returns the approved audit subject ID, or throws when any entitlement or citation cannot be verified. */
    long requireAllowed(String environment, String provider, String principal, JsonNode manifest,
                        JsonNode authorization, List<SeminarResultPayload.Citation> citations);
}
