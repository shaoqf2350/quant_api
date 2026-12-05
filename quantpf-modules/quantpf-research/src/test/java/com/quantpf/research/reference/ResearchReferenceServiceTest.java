package com.quantpf.research.reference;

import com.quantpf.research.reference.ResearchReferenceCatalog.Directory;
import com.quantpf.research.reference.ResearchReferenceCatalog.RegionDecision;
import com.quantpf.research.reference.ResearchReferenceService.CountryOption;
import com.quantpf.research.reference.ResearchReferenceService.MarketPolicy;
import com.quantpf.research.reference.ResearchReferenceService.ProvinceOption;
import com.quantpf.research.seminar.CnStockResolveCapability;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ResearchReferenceServiceTest {
    private final ResearchReferenceCatalog catalog = mock(ResearchReferenceCatalog.class);
    private final ResearchReferenceCache cache = mock(ResearchReferenceCache.class);
    private final ResearchMarketCapabilitySupport stockResolver = (market, asset, use) ->
        "CN".equals(market) && "STOCK".equals(asset) && "RESOLVE".equals(use);
    private final ResearchReferenceService service = new ResearchReferenceService(catalog, cache, List.of(stockResolver));

    @Test
    void validatesRegionMembershipAndNeverConsultsRedisForNewWrites() {
        when(catalog.region("CN", "CN-GD")).thenReturn(new RegionDecision(true, "v1", true, "v1"));
        when(catalog.region("CN", null)).thenReturn(new RegionDecision(true, "v1", null, null));
        when(catalog.region("CN", "CN-SH")).thenReturn(new RegionDecision(true, "v1", false, "v2"));
        service.requireRegion(" cn ", "CN-GD");
        service.requireRegion("CN", null);
        service.requireRegion(null, null);
        assertFailure(ResearchReferenceService.UNKNOWN_REFERENCE_CODE, () -> service.requireRegion("ZZ", null));
        assertFailure(ResearchReferenceService.UNKNOWN_REFERENCE_CODE, () -> service.requireRegion("US", "CN-GD"));
        assertFailure(ResearchReferenceService.UNKNOWN_REFERENCE_CODE, () -> service.requireRegion("CN", "CN-SH"));
        assertFailure(ResearchReferenceService.UNKNOWN_REFERENCE_CODE, () -> service.requireRegion("CN", ""));
        assertFailure(ResearchReferenceService.UNKNOWN_REFERENCE_CODE, () -> service.requireRegion(null, "CN-GD"));
        verifyNoInteractions(cache);
        verify(catalog, never()).region("US", "CN-GD");
    }

    @Test
    void rejectsRevokedMissingAndUnsupportedCapabilityEvenWithAnOlderDisplaySnapshot() {
        var oldPolicy = new MarketPolicy("CN", "STOCK", "RESOLVE", true, "policy-v1", null);
        var revoked = new MarketPolicy("CN", "STOCK", "RESOLVE", false, "policy-v2", "Approval withdrawn");
        when(cache.read()).thenReturn(snapshot(Instant.now(), List.of(oldPolicy)));
        when(catalog.capability("CN", "STOCK", "RESOLVE")).thenReturn(oldPolicy, revoked);
        assertTrue(service.markets("RESOLVE", "STOCK").items().getFirst().available());
        service.requireCapability("CN", "STOCK", "RESOLVE");
        assertFailure(ResearchReferenceService.MARKET_CAPABILITY_DISABLED, () -> service.requireCapability("CN", "STOCK", "RESOLVE"));
        assertFailure(ResearchReferenceService.MARKET_CAPABILITY_DISABLED, () -> service.requireCapability("US", "STOCK", "RESOLVE"));
        var noAdapters = new ResearchReferenceService(catalog, cache, List.of());
        when(catalog.capability("CN", "STOCK", "RESOLVE")).thenReturn(oldPolicy);
        assertFailure(ResearchReferenceService.MARKET_CAPABILITY_DISABLED,
            () -> noAdapters.requireCapability("CN", "STOCK", "RESOLVE"));
        assertEquals("ADAPTER_UNSUPPORTED", noAdapters.markets("RESOLVE", null).items().getFirst().unavailableReason());
        assertFailure(ResearchReferenceService.UNKNOWN_REFERENCE_CODE, () -> service.requireCapability("CN", "FUTURE", "RESOLVE"));
    }

    @Test
    void fallsBackToDbAndLabelsStaleDisplayButDoesNotPermitAuthoritativeChecksDuringOutage() {
        var old = snapshot(Instant.now().minus(28, ChronoUnit.HOURS), List.of());
        when(catalog.countries()).thenReturn(old.directory().countries());
        assertEquals("DATABASE", service.countries().source());
        assertTrue(service.markets("SCREEN", null).items().isEmpty());
        when(cache.read()).thenReturn(old);
        var dbDown = new DataAccessResourceFailureException("unsafe driver detail");
        when(catalog.countries()).thenThrow(dbDown);
        when(catalog.region("CN", null)).thenThrow(dbDown);
        var fallback = service.countries();
        assertEquals("STALE_CACHE", fallback.source());
        assertEquals(old.publishedAt().toString(), fallback.asOf());
        var failure = assertFailure(ResearchReferenceService.REFERENCE_DATA_UNAVAILABLE, () -> service.requireRegion("CN", null));
        assertEquals(503, failure.getCode());
        assertFalse(failure.getMessage().contains("driver"));
        verify(catalog).region("CN", null);
    }

    @Test
    void firstWaveAllowsOnlyTheRegisteredStockResolver() {
        var bean = new CnStockResolveCapability();
        var approved = new MarketPolicy("CN_STOCK", "STOCK", "RESOLVE", true, "first-wave-20261125-v1", null);
        when(catalog.capability("CN_STOCK", "STOCK", "RESOLVE")).thenReturn(approved);
        when(catalog.capabilities("RESOLVE", null)).thenReturn(List.of(approved));
        var firstWave = new ResearchReferenceService(catalog, cache, List.of(bean));
        assertDoesNotThrow(() -> firstWave.requireCapability("CN_STOCK", "STOCK", "RESOLVE"));
        assertTrue(firstWave.markets("RESOLVE", null).items().getFirst().available());
        assertTrue(assertFailure(ResearchReferenceService.MARKET_CAPABILITY_DISABLED,
            () -> firstWave.requireCapability("US_STOCK", "STOCK", "RESOLVE")).getMessage().contains("NOT_REGISTERED"));
        assertTrue(assertFailure(ResearchReferenceService.MARKET_CAPABILITY_DISABLED,
            () -> firstWave.requireCapability("CN_STOCK", "STOCK", "SNAPSHOT")).getMessage().contains("NOT_REGISTERED"));
        for (String market : List.of("CN_STOCK", "US_STOCK", "CN_FUTURES", "GLOBAL_FUTURES", "FOREX", "GOLD", "ETF")) {
            for (String asset : ResearchReferenceService.ASSETS) {
                for (String use : ResearchReferenceService.USES) {
                    assertEquals("CN_STOCK".equals(market) && "STOCK".equals(asset) && "RESOLVE".equals(use),
                        bean.supports(market, asset, use), market + ":" + asset + ":" + use);
                }
            }
        }
    }

    private static ResearchReferenceCache.Snapshot snapshot(Instant time, List<MarketPolicy> policies) {
        return new ResearchReferenceCache.Snapshot(time, new Directory(
            List.of(new CountryOption("CN", "中国", "China", true, "v1")),
            List.of(new ProvinceOption("CN", "CN-GD", "广东省", true, "v1")), policies));
    }

    private static ServiceException assertFailure(String code, Runnable invocation) {
        var failure = assertThrows(ServiceException.class, invocation::run);
        assertTrue(failure.getMessage().startsWith(code));
        return failure;
    }
}
