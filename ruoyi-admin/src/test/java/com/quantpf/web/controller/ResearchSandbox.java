package com.quantpf.web.controller;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Explicitly opt in. This suite must never use application-dev.yml or a business database. */
public final class ResearchSandbox {
    private ResearchSandbox() {}

    public static DriverManagerDataSource dataSource() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        assertEquals("jdbc:mysql://127.0.0.1:33317/qpf_accept_20261126?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC", url);
        var ds = new DriverManagerDataSource(url, "root", "");
        assertTrue(new JdbcTemplate(ds).queryForObject("SELECT @@datadir", String.class).contains("quantpf-isolated-8030-20261126"));
        return ds;
    }
}
