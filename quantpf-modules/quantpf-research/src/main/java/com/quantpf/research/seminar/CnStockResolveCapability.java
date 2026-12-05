package com.quantpf.research.seminar;

import com.quantpf.research.reference.ResearchMarketCapabilitySupport;
import org.springframework.stereotype.Component;

/** Advertises only the existing seminar A-share instrument-ledger resolver, not market data readiness. */
@Component
public final class CnStockResolveCapability implements ResearchMarketCapabilitySupport {
    static final String MARKET = "CN_STOCK";
    static final String ASSET = "STOCK";
    static final String USE = "RESOLVE";

    @Override
    public boolean supports(String marketCode, String assetClass, String capabilityCode) {
        return MARKET.equals(marketCode) && ASSET.equals(assetClass) && USE.equals(capabilityCode);
    }
}
