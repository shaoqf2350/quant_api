package com.quantpf.research.reference;

/**
 * Deployment-specific proof of an implemented research adapter for a market/asset/use tuple.
 * Implementations are local support checks, not readiness probes or permission grants.
 * No provider is registered by the reference foundation.
 */
@FunctionalInterface
public interface ResearchMarketCapabilitySupport {
    boolean supports(String marketCode, String assetClass, String capabilityCode);
}
