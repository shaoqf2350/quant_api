package com.quantpf.research.reference;

import com.quantpf.research.reference.ResearchReferenceService.CountryOption;
import com.quantpf.research.reference.ResearchReferenceService.MarketPolicy;
import com.quantpf.research.reference.ResearchReferenceService.ProvinceOption;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.List;

/** Prepared JDBC lookups use the app's primary data source and never derive SQL from request values. */
@Repository
class ResearchReferenceCatalog {
    private static final String COUNTRIES = "SELECT country_code, name_zh, name_en, enabled, source_version FROM quantpf_reference_country";
    private static final String PROVINCES = "SELECT country_code, admin_region_code, display_name, enabled, source_version FROM quantpf_reference_province";
    private static final String CAPABILITIES = "SELECT market_code, asset_class, capability_code, enabled, policy_version, "
        + "disabled_reason FROM quantpf_research_market_capability";
    private static final RowMapper<CountryOption> COUNTRY_ROW = (rs, row) -> new CountryOption(rs.getString("country_code"),
        rs.getString("name_zh"), rs.getString("name_en"), rs.getBoolean("enabled"), rs.getString("source_version"));
    private static final RowMapper<ProvinceOption> PROVINCE_ROW = (rs, row) -> new ProvinceOption(rs.getString("country_code"),
        rs.getString("admin_region_code"), rs.getString("display_name"), rs.getBoolean("enabled"), rs.getString("source_version"));
    private static final RowMapper<MarketPolicy> MARKET_ROW = (rs, row) -> new MarketPolicy(rs.getString("market_code"),
        rs.getString("asset_class"), rs.getString("capability_code"), rs.getBoolean("enabled"), rs.getString("policy_version"),
        rs.getString("disabled_reason"));

    private final JdbcTemplate jdbc;

    ResearchReferenceCatalog(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.jdbc.setQueryTimeout(3);
    }

    // A separate committed read avoids authorizing from a caller's older MySQL REPEATABLE READ snapshot.
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public RegionDecision region(String country, String province) {
        return jdbc.query("""
            SELECT c.enabled AS country_enabled, c.source_version AS country_version,
                   p.enabled AS province_enabled, p.source_version AS province_version,
                   c.country_code IS NOT NULL AS country_found
            FROM (SELECT 1) seed
            LEFT JOIN quantpf_reference_country c ON c.country_code = ?
            LEFT JOIN quantpf_reference_province p ON p.country_code = c.country_code AND p.admin_region_code = ?
            WHERE c.country_code IS NOT NULL OR EXISTS (SELECT 1 FROM quantpf_reference_country)
            """, rs -> {
                if (!rs.next()) {
                    throw new IllegalStateException("MISSING_COUNTRY_DIRECTORY");
                }
                return !rs.getBoolean("country_found") ? null : new RegionDecision(rs.getBoolean("country_enabled"),
                    rs.getString("country_version"), rs.getObject("province_enabled") == null ? null : rs.getBoolean("province_enabled"),
                    rs.getString("province_version"));
            }, country, province);
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW, timeout = 5)
    public MarketPolicy capability(String market, String asset, String capability) {
        return jdbc.query(CAPABILITIES + " WHERE market_code = ? AND asset_class = ? AND capability_code = ?",
            MARKET_ROW, market, asset, capability).stream().findFirst().orElse(null);
    }

    public List<CountryOption> countries() {
        return jdbc.query(COUNTRIES + " ORDER BY country_code", COUNTRY_ROW);
    }

    public List<ProvinceOption> provinces(String country) {
        return jdbc.query(PROVINCES + " WHERE country_code = ? ORDER BY admin_region_code", PROVINCE_ROW, country);
    }

    public List<MarketPolicy> capabilities(String capability, String asset) {
        return asset == null
            ? jdbc.query(CAPABILITIES + " WHERE capability_code = ? ORDER BY market_code, asset_class", MARKET_ROW, capability)
            : jdbc.query(CAPABILITIES + " WHERE capability_code = ? AND asset_class = ? ORDER BY market_code", MARKET_ROW, capability, asset);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, propagation = Propagation.REQUIRES_NEW, timeout = 10)
    public Directory snapshot() {
        return new Directory(countries(), jdbc.query(PROVINCES + " ORDER BY country_code, admin_region_code", PROVINCE_ROW),
            jdbc.query(CAPABILITIES + " ORDER BY market_code, asset_class, capability_code", MARKET_ROW));
    }

    record RegionDecision(boolean countryEnabled, String countryVersion, Boolean provinceEnabled, String provinceVersion) { }
    record Directory(List<CountryOption> countries, List<ProvinceOption> provinces, List<MarketPolicy> capabilities) { }
}
