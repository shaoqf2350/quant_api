package com.quantpf.web.controller;

import com.quantpf.research.data.spi.*;
import com.quantpf.web.integration.AgentDataPaths;
import com.quantpf.web.integration.IntegrationErrorWriter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** 25 个数据接口（readiness 在 AgentDataV1Controller）：统一门禁 + 公共外壳。 */
@RestController
@RequestMapping(AgentDataPaths.BASE)
public class AgentDataV1DatasetController {

    private final AgentDataQueryService queryService;
    private final AgentDataAuditService audit;
    private final IntegrationErrorWriter errors;
    private final JdbcTemplate jdbc;
    private final com.quantpf.research.context.ResearchContextCredentialService credentials;

    public AgentDataV1DatasetController(AgentDataQueryService queryService, AgentDataAuditService audit,
                                        IntegrationErrorWriter errors, JdbcTemplate jdbc,
                                        com.quantpf.research.context.ResearchContextCredentialService credentials) {
        this.queryService = queryService;
        this.audit = audit;
        this.errors = errors;
        this.jdbc = jdbc;
        this.credentials = credentials;
    }

    private ResponseEntity<Map<String, Object>> respond(String dataset, Map<String, Object> raw,
                                                        HttpServletRequest request) {
        if (request.getAttribute(AgentDataPaths.VERIFIED_ATTRIBUTE) == null) {
            return errors.write(401, AgentDataPaths.SCHEMA_VERSION, "UNAUTHORIZED", "缺少验签结果", false,
                request.getHeader("X-Request-Id"));
        }
        // 研讨取数凭证（设计 §4.3）：缺失=旧调用方（不含来源数据）；非法=403，不静默回退。
        String credential = request.getHeader(ResearchContext.HEADER);
        if (credential != null && !credential.isBlank()) {
            try {
                var verified = credentials.verify(credential);
                raw.put(ResearchContext.RAW_KEY, new ResearchContext(verified.pCode(), verified.grantId(),
                    verified.environment(), verified.asOf(), verified.analysisDate(), verified.expiresAt()));
            } catch (com.quantpf.research.context.ResearchContextCredentialService.InvalidContextException ex) {
                return errors.write(403, AgentDataPaths.SCHEMA_VERSION, "INVALID_RESEARCH_CONTEXT",
                    ex.getMessage(), false, request.getHeader("X-Request-Id"));
            }
        }
        String market = str(raw, "market");
        String asOf = str(raw, "asOf");
        String analysisDate = str(raw, "analysisDate");
        if (market == null || market.isBlank() || asOf == null || asOf.isBlank() || analysisDate == null
            || analysisDate.isBlank()) {
            return errors.write(400, AgentDataPaths.SCHEMA_VERSION, "INVALID_PARAM",
                "market/asOf/analysisDate 必填", false, request.getHeader("X-Request-Id"));
        }
        long start = System.nanoTime();
        try {
            ProviderSlice slice = queryService.read(dataset, raw);
            Map<String, Object> body = AgentDataEnvelope.of(dataset, slice, asOf, analysisDate,
                audit.membership(jdbc));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("dataset", dataset);
            detail.put("dataStatus", slice.dataStatus());
            detail.put("elapsedMs", (System.nanoTime() - start) / 1_000_000);
            audit.audit("agent.data." + dataset, "OK", detail);
            return ResponseEntity.ok(body);
        } catch (DatasetUnavailableException ex) {
            audit.audit("agent.data." + dataset, "FAILED", Map.of("code", "UNAVAILABLE"));
            return errors.write(503, AgentDataPaths.SCHEMA_VERSION, "UNAVAILABLE", ex.getMessage(), true,
                request.getHeader("X-Request-Id"));
        } catch (DatasetInvalidParamException ex) {
            return errors.write(400, AgentDataPaths.SCHEMA_VERSION, "INVALID_PARAM", ex.getMessage(), false,
                request.getHeader("X-Request-Id"));
        } catch (DatasetNotReadyException ex) {
            return errors.write(503, AgentDataPaths.SCHEMA_VERSION, "UNAVAILABLE", ex.getMessage(), true,
                request.getHeader("X-Request-Id"));
        }
    }

    private static String str(Map<String, Object> raw, String key) {
        Object value = raw == null ? null : raw.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static Map<String, Object> raw(String market, String symbol, String asOf, String analysisDate) {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("market", market);
        raw.put("symbol", symbol);
        raw.put("asOf", asOf);
        raw.put("analysisDate", analysisDate);
        return raw;
    }
    @PostMapping("/market/bars")
    public ResponseEntity<Map<String, Object>> marketBars(@RequestBody(required = false) AgentMarketBarsRequest body,
                                                         HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null) {
            raw.put("period", body.period());
            raw.put("startDate", body.startDate());
            raw.put("endDate", body.endDate());
            raw.put("adjust", body.adjust());
        }
        return respond("market.bars", raw, request);
    }
    @PostMapping("/market/snapshot")
    public ResponseEntity<Map<String, Object>> marketSnapshot(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("market.snapshot", raw, request);
    }
    @PostMapping("/market/calendar")
    public ResponseEntity<Map<String, Object>> marketCalendar(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("market.calendar", raw, request);
    }
    @PostMapping("/market/corporate-actions")
    public ResponseEntity<Map<String, Object>> marketCorporateactions(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("market.corporate-actions", raw, request);
    }
    @PostMapping("/market/context")
    public ResponseEntity<Map<String, Object>> marketContext(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("market.context", raw, request);
    }
    @PostMapping("/news/ticker")
    public ResponseEntity<Map<String, Object>> newsTicker(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("news.ticker", raw, request);
    }
    @PostMapping("/news/announcements")
    public ResponseEntity<Map<String, Object>> newsAnnouncements(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("news.announcements", raw, request);
    }
    @PostMapping("/news/industry")
    public ResponseEntity<Map<String, Object>> newsIndustry(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("news.industry", raw, request);
    }
    @PostMapping("/news/market")
    public ResponseEntity<Map<String, Object>> newsMarket(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("news.market", raw, request);
    }
    @PostMapping("/macro/series")
    public ResponseEntity<Map<String, Object>> macroSeries(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("macro.series", raw, request);
    }
    @PostMapping("/macro/events")
    public ResponseEntity<Map<String, Object>> macroEvents(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("macro.events", raw, request);
    }
    @PostMapping("/fundamentals/profile")
    public ResponseEntity<Map<String, Object>> fundamentalsProfile(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("fundamentals.profile", raw, request);
    }
    @PostMapping("/fundamentals/statements")
    public ResponseEntity<Map<String, Object>> fundamentalsStatements(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("fundamentals.statements", raw, request);
    }
    @PostMapping("/fundamentals/earnings-calendar")
    public ResponseEntity<Map<String, Object>> fundamentalsEarningscalendar(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("fundamentals.earnings-calendar", raw, request);
    }
    @PostMapping("/sentiment/summary")
    public ResponseEntity<Map<String, Object>> sentimentSummary(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("sentiment.summary", raw, request);
    }
    @PostMapping("/sentiment/posts")
    public ResponseEntity<Map<String, Object>> sentimentPosts(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("sentiment.posts", raw, request);
    }
    @PostMapping("/capital/flows")
    public ResponseEntity<Map<String, Object>> capitalFlows(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("capital.flows", raw, request);
    }
    @PostMapping("/futures/supply-demand")
    public ResponseEntity<Map<String, Object>> futuresSupplydemand(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("futures.supply-demand", raw, request);
    }
    @PostMapping("/global/positioning")
    public ResponseEntity<Map<String, Object>> globalPositioning(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("global.positioning", raw, request);
    }
    @PostMapping("/funds/data")
    public ResponseEntity<Map<String, Object>> fundsData(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("funds.data", raw, request);
    }
    @PostMapping("/knowledge/search")
    public ResponseEntity<Map<String, Object>> knowledgeSearch(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("knowledge.search", raw, request);
    }
    @PostMapping("/risk/events")
    public ResponseEntity<Map<String, Object>> riskEvents(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("risk.events", raw, request);
    }
    @PostMapping("/industry/indicators")
    public ResponseEntity<Map<String, Object>> industryIndicators(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("industry.indicators", raw, request);
    }
    @PostMapping("/reference/dictionary")
    public ResponseEntity<Map<String, Object>> referenceDictionary(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("reference.dictionary", raw, request);
    }
    @PostMapping("/reference/trading-constraints")
    public ResponseEntity<Map<String, Object>> referenceTradingconstraints(@RequestBody(required = false) AgentDataGenericRequest body,
                                                       HttpServletRequest request) {
        Map<String, Object> raw = raw(body == null ? null : body.market(), body == null ? null : body.symbol(),
            body == null ? null : body.asOf(), body == null ? null : body.analysisDate());
        if (body != null && body.extras() != null) {
            body.extras().forEach(raw::put);
        }
        return respond("reference.trading-constraints", raw, request);
    }}
