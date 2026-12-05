package com.quantpf.research.reference;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** MySQL makes authorization decisions. Redis is only an options/display optimization. */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResearchReferenceService {
    public static final String UNKNOWN_REFERENCE_CODE = "UNKNOWN_REFERENCE_CODE";
    public static final String MARKET_CAPABILITY_DISABLED = "MARKET_CAPABILITY_DISABLED";
    public static final String REFERENCE_DATA_UNAVAILABLE = "REFERENCE_DATA_UNAVAILABLE";
    static final Set<String> USES = Set.of("RESOLVE", "SNAPSHOT", "SCREEN", "EXTERNAL_RESEARCH");
    static final Set<String> ASSETS = Set.of("STOCK", "FUTURES", "OPTION", "FUND", "BOND", "FOREX", "CRYPTO", "SPOT", "INDEX", "OTHER");
    private static final Pattern COUNTRY = Pattern.compile("[A-Za-z]{2}");
    private static final Pattern PROVINCE = Pattern.compile("[A-Z]{2}-[A-Z0-9]{1,3}");
    private static final Pattern MARKET = Pattern.compile("[A-Z0-9][A-Z0-9_]{0,31}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    private static final Duration FRESH_FOR = Duration.ofHours(26);

    private final ResearchReferenceCatalog catalog;
    private final ResearchReferenceCache cache;
    private final List<ResearchMarketCapabilitySupport> adapters;
    private final Semaphore fallbackReads = new Semaphore(8);

    /** The caller checks scope combinations and passes (null, null) only for international-global. */
    public void requireRegion(String countryCode, String adminRegionCode) {
        if (countryCode == null && adminRegionCode == null) {
            return;
        }
        String country = countryCode(countryCode);
        String province = adminRegionCode;
        if (province != null && (!PROVINCE.matcher(province).matches() || !province.startsWith(country + "-"))) {
            throw reject(UNKNOWN_REFERENCE_CODE, "INVALID_PROVINCE_CODE", country, "invalid", null);
        }
        var decision = fromDatabase("REQUIRE_REGION", () -> catalog.region(country, province));
        if (decision == null || !decision.countryEnabled()
            || (province != null && !Boolean.TRUE.equals(decision.provinceEnabled()))) {
            throw reject(UNKNOWN_REFERENCE_CODE, "REGION_NOT_ENABLED", country, province,
                decision == null ? null : decision.provinceVersion() == null ? decision.countryVersion() : decision.provinceVersion());
        }
    }

    /** Does not imply readiness, materials authorization or permission to dispatch. */
    public void requireCapability(String marketCode, String assetClass, String capabilityCode) {
        if (marketCode == null || !MARKET.matcher(marketCode).matches() || assetClass == null || !ASSETS.contains(assetClass)
            || capabilityCode == null || !USES.contains(capabilityCode)) {
            throw reject(UNKNOWN_REFERENCE_CODE, "INVALID_MARKET_ASSET_OR_USE", null, null, null);
        }
        String key = marketCode + ":" + assetClass + ":" + capabilityCode;
        MarketPolicy policy = fromDatabase("REQUIRE_CAPABILITY", () -> catalog.capability(marketCode, assetClass, capabilityCode));
        String denial = unavailableReason(policy);
        if (denial != null) {
            throw reject(MARKET_CAPABILITY_DISABLED, denial, key, null, policy == null ? null : policy.policyVersion());
        }
        log.debug("reference capability allowed key={} policyVersion={}", key, policy.policyVersion());
    }

    public Options<CountryOption> countries() {
        return options("COUNTRIES", snapshot -> enabledCountries(snapshot.countries()),
            () -> enabledCountries(catalog.countries()));
    }

    /** Validate the requested parent against current MySQL before returning province options. */
    public Options<ProvinceOption> provinces(String countryCode) {
        String country = countryCode(countryCode);
        requireRegion(country, null);
        return options("PROVINCES", snapshot -> enabledProvinces(snapshot.provinces(), country),
            () -> enabledProvinces(catalog.provinces(country), country));
    }

    /** Show registered policies (including disabled entries); an empty result does not grant any use. */
    public Options<MarketOption> markets(String capabilityCode, String assetClass) {
        if (capabilityCode == null || !USES.contains(capabilityCode) || (assetClass != null && !ASSETS.contains(assetClass))) {
            throw reject(UNKNOWN_REFERENCE_CODE, "INVALID_ASSET_OR_USE", null, null, null);
        }
        return options("MARKETS", snapshot -> marketOptions(snapshot.capabilities(), capabilityCode, assetClass),
            () -> marketOptions(catalog.capabilities(capabilityCode, assetClass), capabilityCode, assetClass));
    }

    private <T> Options<T> options(String operation, Function<ResearchReferenceCatalog.Directory, List<T>> cached,
                                   Supplier<List<T>> database) {
        var snapshot = cache.read();
        if (snapshot != null && snapshot.publishedAt().isAfter(Instant.now().minus(FRESH_FOR))) {
            return new Options<>(cached.apply(snapshot.directory()), "CACHE", snapshot.publishedAt().toString());
        }
        try {
            return new Options<>(fromDatabase(operation, database), "DATABASE", Instant.now().toString());
        } catch (ServiceException e) {
            if (snapshot != null && Integer.valueOf(503).equals(e.getCode())) {
                return new Options<>(cached.apply(snapshot.directory()), "STALE_CACHE", snapshot.publishedAt().toString());
            }
            throw e;
        }
    }

    private <T> T fromDatabase(String operation, Supplier<T> read) {
        if (!fallbackReads.tryAcquire()) {
            log.warn("reference DB read limited operation={} errorCode={}", operation, REFERENCE_DATA_UNAVAILABLE);
            throw unavailable();
        }
        try {
            return read.get();
        } catch (RuntimeException e) {
            // Never print SQL/driver details or arbitrary user values.
            log.warn("reference DB read failed operation={} errorCode={} errorType={}", operation,
                REFERENCE_DATA_UNAVAILABLE, e.getClass().getSimpleName());
            throw unavailable();
        } finally {
            fallbackReads.release();
        }
    }

    private static List<CountryOption> enabledCountries(List<CountryOption> countries) {
        if (countries.isEmpty()) {
            throw new IllegalStateException("MISSING_COUNTRY_DIRECTORY");
        }
        return countries.stream().filter(CountryOption::enabled).toList();
    }

    private static List<ProvinceOption> enabledProvinces(List<ProvinceOption> provinces, String country) {
        return provinces.stream().filter(p -> p.enabled() && country.equals(p.countryCode())).toList();
    }

    private List<MarketOption> marketOptions(List<MarketPolicy> policies, String capability, String asset) {
        return policies.stream().filter(p -> capability.equals(p.capabilityCode()) && (asset == null || asset.equals(p.assetClass())))
            .map(p -> {
                String reason = unavailableReason(p);
                return new MarketOption(p.marketCode(), p.assetClass(), p.capabilityCode(), reason == null,
                    reason, p.enabled() ? null : p.disabledReason(), p.policyVersion());
            }).toList();
    }

    private String unavailableReason(MarketPolicy policy) {
        if (policy == null) {
            return "NOT_REGISTERED";
        }
        if (!policy.enabled()) {
            return "POLICY_DISABLED";
        }
        try {
            return adapters.stream().anyMatch(a -> a.supports(policy.marketCode(), policy.assetClass(), policy.capabilityCode()))
                ? null : "ADAPTER_UNSUPPORTED";
        } catch (RuntimeException e) {
            log.warn("reference adapter support check failed errorType={}", e.getClass().getSimpleName());
            return "ADAPTER_SUPPORT_UNAVAILABLE";
        }
    }

    private static String countryCode(String raw) {
        String trimmed = raw == null ? "" : raw.trim();
        if (!COUNTRY.matcher(trimmed).matches()) {
            throw reject(UNKNOWN_REFERENCE_CODE, "INVALID_COUNTRY_CODE", null, null, null);
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    static boolean validVersion(String version) {
        return version != null && VERSION.matcher(version).matches();
    }

    static boolean validCountry(String code) {
        return code != null && code.matches("[A-Z]{2}");
    }

    static boolean validProvince(String country, String code) {
        return code != null && PROVINCE.matcher(code).matches() && code.startsWith(country + "-");
    }

    static boolean validMarket(String market) {
        return market != null && MARKET.matcher(market).matches();
    }

    private static ServiceException reject(String code, String reason, String key, String secondaryKey, String version) {
        log.warn("reference validation rejected errorCode={} reason={} key={} secondaryKey={} version={}",
            code, reason, key, secondaryKey, validVersion(version) ? version : null);
        return new ServiceException(code + " " + reason, 400);
    }

    private static ServiceException unavailable() {
        return new ServiceException(REFERENCE_DATA_UNAVAILABLE + " 研究参考数据当前不可用，请重试", 503);
    }

    public record Options<T>(List<T> items, String source, String asOf) { }
    public record CountryOption(String countryCode, String nameZh, String nameEn, boolean enabled, String sourceVersion) { }
    public record ProvinceOption(String countryCode, String adminRegionCode, String displayName, boolean enabled, String sourceVersion) { }
    public record MarketOption(String marketCode, String assetClass, String capabilityCode, boolean available,
                               String unavailableReason, String disabledReason, String policyVersion) { }
    record MarketPolicy(String marketCode, String assetClass, String capabilityCode, boolean enabled,
                        String policyVersion, String disabledReason) {
        String key() { return marketCode + ":" + assetClass + ":" + capabilityCode; }
    }
}
