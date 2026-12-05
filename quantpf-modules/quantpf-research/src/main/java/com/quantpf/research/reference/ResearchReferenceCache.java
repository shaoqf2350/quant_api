package com.quantpf.research.reference;

import com.quantpf.research.reference.ResearchReferenceCatalog.Directory;
import com.quantpf.research.reference.ResearchReferenceService.CountryOption;
import com.quantpf.research.reference.ResearchReferenceService.MarketPolicy;
import com.quantpf.research.reference.ResearchReferenceService.ProvinceOption;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/** Immutable versioned hashes, cluster-slot scoped keys and an owner-fenced atomic pointer swap. */
@Slf4j
@Component
class ResearchReferenceCache {
    private static final Duration LEASE = Duration.ofSeconds(90);
    private static final Duration RETENTION = Duration.ofDays(3);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String COUNT = "_count";
    private static final String STAGE = """
        redis.call('HSET', KEYS[1], unpack(ARGV, 2))
        redis.call('EXPIRE', KEYS[1], ARGV[1])
        return 1
        """;
    private static final String PUBLISH = """
        if redis.call('GET', KEYS[1]) ~= ARGV[1] then return 0 end
        if (redis.call('GET', KEYS[2]) or '') ~= ARGV[2] then return 0 end
        if ARGV[3] == '1' and redis.call('EXISTS', KEYS[6]) == 1 then return 2 end
        for i = 3, 5 do
            local expected = tonumber(ARGV[i + 2])
            if redis.call('HGET', KEYS[i], '_count') ~= ARGV[i + 2] or redis.call('HLEN', KEYS[i]) ~= expected + 1 then
                return 0
            end
        end
        if ARGV[3] == '1' then
            redis.call('MSET', KEYS[2], ARGV[4], KEYS[6], ARGV[1])
            redis.call('EXPIRE', KEYS[6], 691200)
        else
            redis.call('SET', KEYS[2], ARGV[4])
        end
        return 1
        """;
    private static final String RELEASE = """
        if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
        return 0
        """;

    private final RedissonClient redis;
    private final ResearchReferenceCatalog catalog;
    private final String environment;
    private final String namespace;
    private final AtomicLong readWarningAt = new AtomicLong();

    ResearchReferenceCache(RedissonClient redis, ResearchReferenceCatalog catalog,
                           @Value("${quantpf.research.reference.environment:${spring.profiles.active:default}}") String environment,
                           @Value("${spring.datasource.dynamic.primary:master}") String primary,
                           @Value("${quantpf.research.reference.datasource-scope:}") String scope,
                           org.springframework.core.env.Environment properties) {
        this.redis = redis;
        this.catalog = catalog;
        this.environment = environment.matches("[A-Za-z0-9_,.-]{1,64}") ? environment : "custom";
        String url = properties.getProperty("spring.datasource.dynamic.datasource." + primary + ".url",
            properties.getProperty("spring.datasource.url", ""));
        // Use the target rather than JDBC options (may contain credentials or instance-specific settings).
        String target = url.split("[?;]", 2)[0];
        this.namespace = "qpf:{" + this.environment + ":research-ref:" + digest(environment + "\n" + primary + "\n"
            + (scope.isBlank() ? target : scope)) + "}";
    }

    RefreshResult refresh(String trigger, LocalDate businessDay) {
        String generation = UUID.randomUUID().toString();
        String previous = null;
        Metadata metadata = null;
        Instant started = Instant.now();
        String lockKey = namespace + ":lease";
        String activeKey = namespace + ":active";
        String marker = namespace + ":midnight:" + (businessDay == null ? "unused" : businessDay);
        boolean acquired = false;
        RefreshResult result = RefreshResult.RETRY;
        try {
            acquired = bucket(lockKey).setIfAbsent(generation, LEASE);
            if (acquired) {
                if (businessDay != null && bucket(marker).isExists()) {
                    result = RefreshResult.ALREADY_SUCCEEDED;
                } else {
                    String raw = bucket(activeKey).get();
                    // A replaced pointer is never reverted, including when a lease expired mid-build.
                    try {
                        previous = raw == null ? null : parse(raw).generation();
                    } catch (RuntimeException ignored) {
                        // Recover from malformed cache metadata without logging raw Redis contents.
                    }
                    var maps = validatedMaps(catalog.snapshot());
                    stage(key(generation, "countries"), maps.countries());
                    stage(key(generation, "provinces"), maps.provinces());
                    stage(key(generation, "capabilities"), maps.capabilities());
                    metadata = maps.metadata(generation);
                    Long code = eval(PUBLISH, List.of(lockKey, activeKey, key(generation, "countries"),
                            key(generation, "provinces"), key(generation, "capabilities"), marker),
                        generation, Objects.toString(raw, ""), businessDay == null ? "0" : "1", JSON.writeValueAsString(metadata),
                        Integer.toString(metadata.countries()), Integer.toString(metadata.provinces()),
                        Integer.toString(metadata.capabilities()));
                    result = code == 1L ? RefreshResult.PUBLISHED : code == 2L ? RefreshResult.ALREADY_SUCCEEDED : RefreshResult.RETRY;
                }
            }
        } catch (InvalidDirectory e) {
            log.warn("reference directory rejected trigger={} environment={} refreshId={} issue={} key={}",
                trigger, environment, generation, e.issue, e.key);
        } catch (RuntimeException e) {
            log.warn("reference refresh error trigger={} environment={} refreshId={} errorCode={} errorType={}",
                trigger, environment, generation, ResearchReferenceService.REFERENCE_DATA_UNAVAILABLE, e.getClass().getSimpleName());
        } finally {
            if (acquired) {
                try {
                    eval(RELEASE, List.of(lockKey), generation);
                } catch (RuntimeException e) {
                    log.warn("reference lease release deferred environment={} refreshId={} errorType={}",
                        environment, generation, e.getClass().getSimpleName());
                }
            }
        }
        Instant finished = Instant.now();
        log.info("reference refresh trigger={} environment={} refreshId={} day={} oldGeneration={} newGeneration={} "
                + "startedAt={} finishedAt={} durationMs={} result={} metadata={}",
            trigger, environment, generation, businessDay, previous, result == RefreshResult.PUBLISHED ? generation : null,
            started, finished, Duration.between(started, finished).toMillis(), result, metadata);
        return result;
    }

    Snapshot read() {
        try {
            String raw = bucket(namespace + ":active").get();
            if (raw == null) {
                return null;
            }
            var meta = parse(raw);
            var directory = new Directory(
                readHash(meta.generation(), "countries", meta.countries(), CountryOption.class, CountryOption::countryCode),
                readHash(meta.generation(), "provinces", meta.provinces(), ProvinceOption.class,
                    p -> p.countryCode() + ":" + p.adminRegionCode()),
                readHash(meta.generation(), "capabilities", meta.capabilities(), MarketPolicy.class, MarketPolicy::key));
            validatedMaps(directory);
            return new Snapshot(Instant.ofEpochMilli(meta.publishedAt()), directory);
        } catch (RuntimeException e) {
            long now = System.currentTimeMillis();
            long last = readWarningAt.get();
            if (now - last >= 60_000 && readWarningAt.compareAndSet(last, now)) {
                log.warn("reference cache unavailable environment={} result=DB_FALLBACK errorType={}",
                    environment, e.getClass().getSimpleName());
            }
            return null;
        }
    }

    private Metadata parse(String raw) {
        Metadata meta = JSON.readValue(raw, Metadata.class);
        if (meta == null || meta.schema() != 1 || meta.publishedAt() <= 0 || meta.countries() <= 0 || meta.provinces() <= 0
            || meta.capabilities() < 0 || meta.generation() == null || !meta.generation().matches("[a-f0-9-]{36}")) {
            throw new IllegalStateException("INVALID_SNAPSHOT_METADATA");
        }
        return meta;
    }

    private <T> List<T> readHash(String generation, String suffix, int expected, Class<T> type, Function<T, String> keyOf) {
        Map<String, String> all = redis.<String, String>getMap(key(generation, suffix), StringCodec.INSTANCE).readAllMap();
        if (all.size() != expected + 1 || !Integer.toString(expected).equals(all.get(COUNT))) {
            throw new IllegalStateException("INCOMPLETE_SNAPSHOT");
        }
        return all.entrySet().stream().filter(e -> !COUNT.equals(e.getKey())).sorted(Map.Entry.comparingByKey()).map(entry -> {
            T row = JSON.readValue(entry.getValue(), type);
            if (row == null || !entry.getKey().equals(keyOf.apply(row))) {
                throw new IllegalStateException("INVALID_SNAPSHOT_KEY");
            }
            return row;
        }).toList();
    }

    private void stage(String key, Map<String, ?> rows) {
        // A generation is private until the fenced publish. The first chunk always sets a TTL,
        // including the marker-only hash that distinguishes an empty whitelist from a lost key.
        List<Object> args = new ArrayList<>();
        args.add(Long.toString(RETENTION.toSeconds()));
        args.add(COUNT);
        args.add(Integer.toString(rows.size()));
        for (var entry : rows.entrySet()) {
            args.add(entry.getKey());
            args.add(JSON.writeValueAsString(entry.getValue()));
            if (args.size() >= 501) {
                eval(STAGE, List.of(key), args.toArray());
                args.subList(1, args.size()).clear();
            }
        }
        if (args.size() > 1) {
            eval(STAGE, List.of(key), args.toArray());
        }
    }

    private static CatalogMaps validatedMaps(Directory directory) {
        if (directory.countries().isEmpty() || directory.provinces().isEmpty()) {
            throw new InvalidDirectory("MISSING_COUNTRY_OR_PROVINCE_DIRECTORY", null);
        }
        var countries = new TreeMap<String, CountryOption>();
        var provinces = new TreeMap<String, ProvinceOption>();
        var capabilities = new TreeMap<String, MarketPolicy>();
        for (CountryOption row : directory.countries()) {
            if (!ResearchReferenceService.validCountry(row.countryCode())) {
                throw new InvalidDirectory("INVALID_COUNTRY", null);
            }
            if (!ResearchReferenceService.validVersion(row.sourceVersion()) || blank(row.nameZh())
                || countries.putIfAbsent(row.countryCode(), row) != null) {
                throw new InvalidDirectory("INVALID_OR_DUPLICATE_COUNTRY", row.countryCode());
            }
        }
        for (ProvinceOption row : directory.provinces()) {
            if (!ResearchReferenceService.validCountry(row.countryCode())
                || !ResearchReferenceService.validProvince(row.countryCode(), row.adminRegionCode())) {
                throw new InvalidDirectory("INVALID_PROVINCE", null);
            }
            String key = row.countryCode() + ":" + row.adminRegionCode();
            if (!countries.containsKey(row.countryCode()) || !ResearchReferenceService.validVersion(row.sourceVersion())
                || blank(row.displayName()) || provinces.putIfAbsent(key, row) != null) {
                throw new InvalidDirectory("INVALID_OR_DUPLICATE_PROVINCE", key);
            }
        }
        for (MarketPolicy row : directory.capabilities()) {
            if (!ResearchReferenceService.validMarket(row.marketCode()) || row.assetClass() == null
                || !ResearchReferenceService.ASSETS.contains(row.assetClass()) || row.capabilityCode() == null
                || !ResearchReferenceService.USES.contains(row.capabilityCode())) {
                throw new InvalidDirectory("INVALID_CAPABILITY", null);
            }
            if (!ResearchReferenceService.validVersion(row.policyVersion()) || capabilities.putIfAbsent(row.key(), row) != null) {
                throw new InvalidDirectory("INVALID_OR_DUPLICATE_CAPABILITY", row.key());
            }
        }
        return new CatalogMaps(countries, provinces, capabilities);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private RBucket<String> bucket(String key) {
        return redis.getBucket(key, StringCodec.INSTANCE);
    }

    private Long eval(String script, List<Object> keys, Object... args) {
        return redis.getScript(StringCodec.INSTANCE).eval(RScript.Mode.READ_WRITE, script, RScript.ReturnType.LONG, keys, args);
    }

    private String key(String generation, String suffix) {
        return namespace + ":" + generation + ":" + suffix;
    }

    private static String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)), 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    enum RefreshResult { PUBLISHED, ALREADY_SUCCEEDED, RETRY }
    record Snapshot(Instant publishedAt, Directory directory) { }
    record Metadata(int schema, String generation, long publishedAt, int countries, int provinces, int capabilities,
                    long enabledCountries, long enabledProvinces, long enabledCapabilities, Set<String> versions) { }
    private record CatalogMaps(Map<String, CountryOption> countries, Map<String, ProvinceOption> provinces,
                               Map<String, MarketPolicy> capabilities) {
        Metadata metadata(String generation) {
            Set<String> versions = new TreeSet<>();
            countries.values().forEach(c -> versions.add(c.sourceVersion()));
            provinces.values().forEach(p -> versions.add(p.sourceVersion()));
            capabilities.values().forEach(c -> versions.add(c.policyVersion()));
            return new Metadata(1, generation, Instant.now().toEpochMilli(), countries.size(), provinces.size(), capabilities.size(),
                countries.values().stream().filter(CountryOption::enabled).count(),
                provinces.values().stream().filter(ProvinceOption::enabled).count(),
                capabilities.values().stream().filter(MarketPolicy::enabled).count(), versions);
        }
    }
    private static final class InvalidDirectory extends RuntimeException {
        private final String issue;
        private final String key;

        private InvalidDirectory(String issue, String key) {
            this.issue = issue;
            this.key = key;
        }
    }
}
