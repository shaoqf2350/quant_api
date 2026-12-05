package com.quantpf.research.analysis;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static com.quantpf.research.analysis.AssetResearchResult.*;

/**
 * Pure Java, stateless analysis of authorized, point-in-time structured source metrics.
 * Does not read model output, query news, authorize material, forecast probability or suggest trades.
 * All amounts in a financial/commodity section must have one currency/unit, scope and comparable
 * periods, established by the caller from the original material (no automatic conversions).
 * Ratios are fractions (0.1 = 10%); missing or invalid values never become neutral/default scores.
 *
 * <p>Input contract (all sections optional; absent applicable core fields are reported):</p>
 * <pre>
 * asOf: ISO date, daily bars are completed end-of-day observations on/before this date
 * stock: {revenue, priorRevenue, netProfit, priorNetProfit, operatingCashFlow,
 *   receivables, priorReceivables, inventory, priorInventory, liabilities, assets,
 *   segments:[{name,revenue}], pe, peerPe, actualGrowth, consensusGrowth}
 * commodity: {supply, demand, inventory, priorInventory, seasonalInventory,
 *   utilization, priorUtilization, unitProfit, priorUnitProfit,
 *   upstreamPrice, priorUpstreamPrice, downstreamPrice, priorDownstreamPrice}
 * spot: {price,unit,currency,grade,region,date}
 * futures: [{contract,expiry,price,unit,currency,grade,region,date}]
 * basisContract: exact contract identifier (never a continuous/main-contract alias)
 * exposure: {inventoryQuantity,allowShortSpot} // only applicable to SPOT
 * dailyBars: [{date,open,high,low,close,volume,completed:true}]
 * </pre>
 * <p>Core = STOCK cash conversion/growth/balance risk and peer valuation; commodity balance and
 * inventory; SPOT additionally exposure. Other observations explicitly optional, not universal gates.
 * The two scores are evidence-backed research subscores, not win rates or a final PASS decision.
 * STOCK valuation scores describe relative cheapness and observed expectation gap; commodity
 * valuation scores describe comparable pricing evidence coverage, not profitable arbitrage.</p>
 */
public final class AssetResearchAnalyzer {
    public static final String RULE_VERSION = "asset-research-v1.0";
    private static final BigDecimal ZERO = BigDecimal.ZERO;
    private static final BigDecimal ONE = BigDecimal.ONE;
    private static final Set<String> CONTINUOUS = Set.of("MAIN", "CONTINUOUS", "DOMINANT", "INDEX", "主力", "连续");

    public AssetResearchResult analyze(String assetType, Map<String, Object> structuredData) {
        String type = normalize(assetType);
        State s = new State(type, structuredData == null ? Map.of() : structuredData);
        if (!Set.of("STOCK", "FUTURE", "SPOT").contains(type)) {
            s.rule("assetType", true, true, "Only STOCK/FUTURE/SPOT are supported");
            s.miss("assetType", List.of("assetType"), "Unsupported asset type", true);
            return s.result();
        }
        boolean stock = "STOCK".equals(type);
        s.rule("stock", stock, false, stock ? "Stock financial research" : "Not a stock");
        s.rule("commodity", !stock, false, stock ? "Not a commodity" : "Commodity fundamental research");
        s.rule("exposure", "SPOT".equals(type), "SPOT".equals(type),
            "Physical inventory and short-spot constraints apply only to SPOT");
        if (stock) {
            stock(s);
            s.rule("basis", false, false, "Not a commodity");
            s.rule("term", false, false, "Not a commodity");
        } else {
            commodity(s);
            pricing(s);
            if ("SPOT".equals(type)) exposure(s);
        }
        bars(s);
        return s.result();
    }

    private static String normalize(String type) {
        if (type == null) return "UNKNOWN";
        return switch (type.trim().toUpperCase(Locale.ROOT)) {
            case "FUTURES", "COMMODITY_FUTURES" -> "FUTURE";
            case "COMMODITY_SPOT" -> "SPOT";
            default -> type.trim().toUpperCase(Locale.ROOT);
        };
    }

    private void stock(State s) {
        segments(s);
        String id = "stock.cashConversion";
        s.rule(id, true, true, "Operating cash flow / positive net profit");
        var v = s.numbers(id, true, "stock.operatingCashFlow", "stock.netProfit");
        if (v != null && positiveDenominator(s, id, "stock.netProfit", v[1], true)) {
            BigDecimal ratio = divide(v[0], v[1]);
            s.metric(id, "stock.cashFlowProfitRatio", ratio, "operatingCashFlow / netProfit",
                "stock.operatingCashFlow", "stock.netProfit");
            s.find(ratio.compareTo(ONE) >= 0, id, "Cash conversion " + ratio, "stock.cashFlowProfitRatio");
            s.score("RESEARCH_QUALITY", id, 4, ratio.compareTo(ONE) >= 0 ? 4 : ratio.signum() > 0 ? 2 : 0,
                "Cash conversion >=1:4, >0:2, otherwise:0");
        }
        id = "stock.growth";
        s.rule(id, true, true, "Comparable current/prior revenue and profit; no CAGR from absent history");
        BigDecimal revenueGrowth = growth(s, id, "stock.revenueGrowth", "stock.revenue", "stock.priorRevenue", true, false);
        BigDecimal profitGrowth = growth(s, id, "stock.profitGrowth", "stock.netProfit", "stock.priorNetProfit", true, true);
        if (revenueGrowth != null && profitGrowth != null) {
            s.find(revenueGrowth.signum() > 0 && profitGrowth.signum() > 0, id,
                "Comparable revenue/profit growth", "stock.revenueGrowth", "stock.profitGrowth");
            s.score("RESEARCH_QUALITY", id, 4, (revenueGrowth.signum() > 0 ? 2 : 0) + (profitGrowth.signum() > 0 ? 2 : 0),
                "Positive revenue/profit growth:2 each; loss base uses absolute prior profit");
        }
        risks(s, revenueGrowth);
        id = "stock.peerValuation";
        s.rule(id, true, true, "Comparable positive P/E, same trailing/forward period and peer scope supplied by caller");
        v = s.numbers(id, true, "stock.pe", "stock.peerPe");
        if (v != null && positiveDenominator(s, id, "stock.pe", v[0], true)
            && positiveDenominator(s, id, "stock.peerPe", v[1], true)) {
            BigDecimal discount = ONE.subtract(divide(v[0], v[1]));
            s.metric(id, "stock.peerDiscount", discount, "1 - pe / peerPe", "stock.pe", "stock.peerPe");
            s.find(discount.signum() > 0, id, "Peer P/E discount " + discount, "stock.peerDiscount");
            s.score("VALUATION_EXPECTATION_GAP", id, 10,
                discount.compareTo(new BigDecimal("0.2")) >= 0 ? 10 : discount.signum() > 0 ? 5 : 0,
                "Peer discount >=20%:10, >0:5, otherwise:0; not intrinsic fair value");
        }
        id = "stock.expectation";
        s.rule(id, true, false, "Optional actual versus consensus growth for the same period and definition");
        v = s.numbers(id, false, "stock.actualGrowth", "stock.consensusGrowth");
        if (v != null) {
            BigDecimal gap = v[0].subtract(v[1]);
            s.metric(id, "stock.expectationGap", gap, "actualGrowth - consensusGrowth", "stock.actualGrowth", "stock.consensusGrowth");
            s.find(gap.signum() > 0, id, "Observed consensus growth gap " + gap, "stock.expectationGap");
            s.score("VALUATION_EXPECTATION_GAP", id, 5, gap.signum() > 0 ? 5 : 0,
                "Positive observed gap:5; not a future return forecast");
        }
    }

    private void segments(State s) {
        String id = "stock.businessMix";
        s.rule(id, true, false, "Optional segment breakdown; partial disjoint segment coverage allowed");
        BigDecimal total = s.number("stock.revenue");
        List<Map<String, Object>> segments = maps(s.raw.get("stock") instanceof Map<?, ?> m ? m.get("segments") : null);
        if (total == null || total.signum() <= 0 || segments.isEmpty()) {
            s.miss(id, List.of("stock.revenue", "stock.segments"), "Positive total revenue and segment list required", false);
            return;
        }
        BigDecimal sum = ZERO;
        Set<String> names = new LinkedHashSet<>();
        Map<String, BigDecimal> shares = new LinkedHashMap<>();
        for (Map<String, Object> segment : segments) {
            BigDecimal revenue = decimal(segment.get("revenue"));
            String name = text(segment.get("name"));
            if (name == null || !names.add(name) || revenue == null || revenue.signum() < 0) {
                s.miss(id, List.of("stock.segments"), "Segments need distinct names and nonnegative revenue", false);
                return;
            }
            sum = sum.add(revenue);
            shares.put(name, divide(revenue, total));
        }
        if (sum.compareTo(total) > 0) {
            s.miss(id, List.of("stock.segments"), "Segment sum exceeds revenue; do not mix overlapping classifications", false);
            return;
        }
        s.metric(id, "stock.businessRevenueShares", Collections.unmodifiableMap(shares), "segment revenue / total revenue", "stock.segments", "stock.revenue");
        s.metric(id, "stock.businessCoverage", divide(sum, total), "sum(disjoint segment revenue) / total revenue", "stock.segments", "stock.revenue");
        s.score("RESEARCH_QUALITY", id, 4, sum.compareTo(total) == 0 ? 4 : 2,
            "Complete disjoint revenue breakdown:4; partial breakdown:2");
    }

    private void risks(State s, BigDecimal revenueGrowth) {
        String id = "stock.balanceRisk";
        s.rule(id, true, true, "Receivables/inventory versus revenue growth; liabilities/assets");
        BigDecimal receivables = growth(s, id, "stock.receivablesGrowth", "stock.receivables", "stock.priorReceivables", true, false);
        BigDecimal inventory = growth(s, id, "stock.inventoryGrowth", "stock.inventory", "stock.priorInventory", true, false);
        BigDecimal[] v = s.numbers(id, true, "stock.liabilities", "stock.assets");
        BigDecimal debt = null;
        if (v != null && v[0].signum() >= 0 && positiveDenominator(s, id, "stock.assets", v[1], true)) {
            debt = divide(v[0], v[1]);
            s.metric(id, "stock.liabilityAssetRatio", debt, "liabilities / assets", "stock.liabilities", "stock.assets");
        } else if (v != null && v[0].signum() < 0) {
            s.miss(id, List.of("stock.liabilities"), "Liabilities cannot be negative", true);
        }
        if (receivables != null && inventory != null && debt != null && revenueGrowth != null) {
            boolean arRisk = receivables.subtract(revenueGrowth).compareTo(new BigDecimal("0.1")) > 0;
            boolean inventoryRisk = inventory.subtract(revenueGrowth).compareTo(new BigDecimal("0.1")) > 0;
            boolean debtRisk = debt.compareTo(new BigDecimal("0.7")) > 0;
            s.find(!arRisk, id, "Receivables growth exceeds revenue growth by >10pp: " + arRisk, "stock.receivablesGrowth", "stock.revenueGrowth");
            s.find(!inventoryRisk, id, "Inventory growth exceeds revenue growth by >10pp: " + inventoryRisk, "stock.inventoryGrowth", "stock.revenueGrowth");
            s.find(!debtRisk, id, "Liabilities/assets >70%: " + debtRisk, "stock.liabilityAssetRatio");
            s.score("RESEARCH_QUALITY", id, 8, (arRisk ? 0 : 3) + (inventoryRisk ? 0 : 3) + (debtRisk ? 0 : 2),
                "No receivables/inventory excess-growth risk:3 each; debt ratio <=70%:2; generic risk flags, not sector solvency verdicts");
        }
    }

    private void commodity(State s) {
        String id = "commodity.balance";
        s.rule(id, true, true, "Comparable supply and demand volumes for the same period, scope and unit");
        BigDecimal[] v = s.numbers(id, true, "commodity.supply", "commodity.demand");
        if (v != null) {
            if (v[0].signum() < 0 || v[1].signum() <= 0) {
                s.miss(id, List.of("commodity.supply", "commodity.demand"), "Supply >=0 and demand >0 required", true);
            } else {
                BigDecimal balance = v[0].subtract(v[1]);
                s.metric(id, "commodity.supplyDemandBalance", balance, "supply - demand", "commodity.supply", "commodity.demand");
                s.metric(id, "commodity.balanceDemandRatio", divide(balance, v[1]), "(supply - demand) / demand", "commodity.supply", "commodity.demand");
                s.find(balance.signum() < 0, id, "Supply minus demand " + balance + "; support/conflict is for a tightening thesis", "commodity.supplyDemandBalance");
                s.score("RESEARCH_QUALITY", id, 8, 8, "Comparable observed supply/demand balance, not bullishness");
            }
        }
        id = "commodity.inventory";
        s.rule(id, true, true, "Comparable current/prior inventories");
        BigDecimal change = growth(s, id, "commodity.inventoryChange", "commodity.inventory", "commodity.priorInventory", true, false);
        if (change != null) {
            s.find(change.signum() < 0, id, "Inventory change " + change + "; tightening-thesis observation", "commodity.inventoryChange");
            s.score("RESEARCH_QUALITY", id, 6, 6, "Comparable observed inventory movement, not bullishness");
        }
        id = "commodity.seasonality";
        s.rule(id, true, false, "Optional historical inventory benchmark matched to season, scope and unit");
        BigDecimal seasonal = growth(s, id, "commodity.seasonalInventoryGap", "commodity.inventory", "commodity.seasonalInventory", false, false);
        if (seasonal != null) s.find(seasonal.signum() < 0, id, "Inventory versus seasonal benchmark " + seasonal, "commodity.seasonalInventoryGap");
        id = "commodity.operations";
        s.rule(id, true, false, "Optional utilization and unit-profit changes; no implied price prediction");
        v = s.numbers(id, false, "commodity.utilization", "commodity.priorUtilization", "commodity.unitProfit", "commodity.priorUnitProfit");
        if (v != null) {
            if (!fraction(v[0]) || !fraction(v[1])) {
                s.miss(id, List.of("commodity.utilization", "commodity.priorUtilization"), "Utilization must be between 0 and 1", false);
            } else {
                s.metric(id, "commodity.utilizationChange", v[0].subtract(v[1]), "utilization - priorUtilization", "commodity.utilization", "commodity.priorUtilization");
                s.metric(id, "commodity.unitProfitChange", v[2].subtract(v[3]), "unitProfit - priorUnitProfit", "commodity.unitProfit", "commodity.priorUnitProfit");
                s.score("RESEARCH_QUALITY", id, 6, 6, "Observed utilization and unit-profit changes; direction is context dependent");
            }
        }
        s.rule("commodity.upstream", true, false, "Optional comparable upstream input price change");
        growth(s, "commodity.upstream", "commodity.upstreamPriceChange", "commodity.upstreamPrice", "commodity.priorUpstreamPrice", false, false);
        s.rule("commodity.downstream", true, false, "Optional comparable downstream product price change");
        growth(s, "commodity.downstream", "commodity.downstreamPriceChange", "commodity.downstreamPrice", "commodity.priorDownstreamPrice", false, false);
    }

    private void pricing(State s) {
        s.rule("basis", true, false, "Optional exact-contract spot/future comparison, strictly identical quotation dimensions");
        s.rule("term", true, false, "Optional two or more dated, exact contracts with distinct expiries and matched quotations");
        Map<String, Object> spot = map(s.raw.get("spot"));
        List<Map<String, Object>> futures = maps(s.raw.get("futures"));
        String contract = text(s.raw.get("basisContract"));
        List<Map<String, Object>> selected = futures.stream().filter(f -> contract != null && contract.equals(text(f.get("contract")))).toList();
        if (contract == null || selected.size() != 1 || !concrete(contract)) {
            s.miss("basis", List.of("basisContract", "futures", "spot"), "Select exactly one concrete contract, not a main/continuous series", false);
        } else {
            Map<String, Object> future = selected.getFirst();
            if (compatible(s, "basis", spot, future, "spot", "futures[" + contract + "]")) {
                BigDecimal basis = decimal(spot.get("price")).subtract(decimal(future.get("price")));
                Map<String, Object> inputs = new LinkedHashMap<>();
                inputs.put("spot", freeze(spot)); inputs.put("futures[" + contract + "]", freeze(future));
                s.metrics.put("commodity.basis", basis);
                s.metrics.put("commodity.basisContract", contract);
                s.evidence.add(new Evidence("basis", Collections.unmodifiableMap(inputs), "spot.price - selected future.price (no conversion)", List.of("commodity.basis", "commodity.basisContract")));
                s.score("VALUATION_EXPECTATION_GAP", "basis", 8, 8, "Matched basis evidence; positive/negative basis alone is not cheapness or arbitrage profit");
            }
        }
        if (futures.size() < 2) {
            s.miss("term", List.of("futures"), "At least two concrete dated contracts required", false);
            return;
        }
        Set<String> contracts = new LinkedHashSet<>();
        Set<LocalDate> expiries = new LinkedHashSet<>();
        for (Map<String, Object> f : futures) {
            String name = text(f.get("contract"));
            LocalDate expiry = date(f.get("expiry"));
            if (!concrete(name) || !contracts.add(name) || expiry == null || !expiries.add(expiry)
                || !compatible(s, "term", futures.getFirst(), f, "futures[0]", "futures[" + name + "]")) {
                s.miss("term", List.of("futures"), "Contracts/expiries must be concrete, unique and quote-compatible", false);
                return;
            }
        }
        var ordered = new ArrayList<>(futures);
        ordered.sort(Comparator.comparing(f -> date(f.get("expiry"))));
        List<Map<String, Object>> spreads = new ArrayList<>();
        for (int i = 1; i < ordered.size(); i++) {
            var near = ordered.get(i - 1); var far = ordered.get(i);
            BigDecimal spread = decimal(far.get("price")).subtract(decimal(near.get("price")));
            spreads.add(Map.of("nearContract", near.get("contract"), "farContract", far.get("contract"),
                "farMinusNear", spread, "structure", spread.signum() > 0 ? "CONTANGO" : spread.signum() < 0 ? "BACKWARDATION" : "FLAT"));
        }
        s.metric("term", "commodity.termStructure", List.copyOf(spreads), "successive far.price - near.price ordered by expiry", "futures");
        s.score("VALUATION_EXPECTATION_GAP", "term", 7, 7, "Comparable term-structure evidence; no roll yield or transaction recommendation");
    }

    private boolean compatible(State s, String id, Map<String, Object> a, Map<String, Object> b, String ap, String bp) {
        for (String key : List.of("unit", "currency", "grade", "region", "date")) {
            String left = text(a.get(key)), right = text(b.get(key));
            if (left == null || !left.equals(right)) {
                s.miss(id, List.of(ap + "." + key, bp + "." + key), "Quotation dimensions absent or inconsistent; no basis/term conversion inferred", false);
                return false;
            }
        }
        LocalDate quotation = date(a.get("date"));
        LocalDate asOf = date(s.raw.get("asOf"));
        if (quotation == null || asOf == null || quotation.isAfter(asOf)) {
            s.miss(id, List.of("asOf", ap + ".date"), "Valid quotation date on/before asOf required", false);
            return false;
        }
        for (var quote : List.of(a, b)) {
            BigDecimal price = decimal(quote.get("price"));
            // Negative futures prices are possible; do not invent a universal positive-price gate.
            if (price == null || (quote.containsKey("contract") && (date(quote.get("expiry")) == null
                || !date(quote.get("expiry")).isAfter(quotation)))) {
                s.miss(id, List.of(ap, bp), "Finite prices and futures expiry strictly after quotation required", false);
                return false;
            }
        }
        return true;
    }

    private void exposure(State s) {
        BigDecimal quantity = s.number("exposure.inventoryQuantity");
        Object shortAllowed = s.value("exposure.allowShortSpot");
        if (quantity == null || quantity.signum() < 0 || !(shortAllowed instanceof Boolean)) {
            s.miss("exposure", List.of("exposure.inventoryQuantity", "exposure.allowShortSpot"), "Nonnegative physical inventory and explicit short-spot permission required", true);
            return;
        }
        boolean none = quantity.signum() == 0;
        s.metric("exposure", "spot.exposureStatus", none ? "NO_SPOT_EXPOSURE" : "EXPOSURE_REQUIRES_SEPARATE_RISK_REVIEW",
            "inventoryQuantity == 0; permission cannot override absence of deliverable inventory", "exposure.inventoryQuantity", "exposure.allowShortSpot");
        s.metric("exposure", "spot.shortSpotAllowed", !none && Boolean.TRUE.equals(shortAllowed),
            "inventoryQuantity > 0 && allowShortSpot; inventory-covered only, never naked spot short", "exposure.inventoryQuantity", "exposure.allowShortSpot");
        if (none) s.conflict.add(new Finding("exposure", "No physical inventory: no held spot exposure and no naked spot short, even if short permission is supplied; pricing research is informational only", List.of("spot.exposureStatus", "spot.shortSpotAllowed")));
    }

    private void bars(State s) {
        String id = "dailyBars";
        s.rule(id, true, false, "Optional basic daily observations only; >=21 completed bars for prior-20 comparisons, >=22 for previous breakout");
        LocalDate asOf = date(s.raw.get("asOf"));
        List<Map<String, Object>> input = maps(s.raw.get("dailyBars"));
        if (asOf == null || input.isEmpty()) {
            s.miss(id, List.of("asOf", "dailyBars"), "ISO asOf date and completed daily bars required", false);
            return;
        }
        List<Map<String, Object>> visible = new ArrayList<>();
        Set<LocalDate> dates = new LinkedHashSet<>();
        int excluded = 0;
        for (Map<String, Object> bar : input) {
            LocalDate d = date(bar.get("date"));
            if (d == null) {
                s.miss(id, List.of("dailyBars.date"), "Invalid bar date", false); return;
            }
            if (d.isAfter(asOf) || !Boolean.TRUE.equals(bar.get("completed"))) { excluded++; continue; }
            BigDecimal open = decimal(bar.get("open")), high = decimal(bar.get("high")), low = decimal(bar.get("low"));
            BigDecimal close = decimal(bar.get("close")), volume = decimal(bar.get("volume"));
            if (!dates.add(d) || open == null || high == null || low == null || close == null || volume == null
                || low.signum() <= 0 || volume.signum() < 0 || high.compareTo(low) < 0
                || open.compareTo(low) < 0 || open.compareTo(high) > 0 || close.compareTo(low) < 0 || close.compareTo(high) > 0) {
                s.miss(id, List.of("dailyBars"), "Visible dates must be unique with valid positive OHLC and nonnegative volume; do not drop bad rows", false); return;
            }
            visible.add(bar);
        }
        visible.sort(Comparator.comparing(b -> date(b.get("date"))));
        s.metrics.put("priceVolume.visibleBars", visible.size());
        s.metrics.put("priceVolume.excludedFutureOrIncompleteBars", excluded);
        if (visible.size() < 21) {
            s.miss(id, List.of("dailyBars"), "Need latest bar plus 20 prior completed samples; observed " + visible.size(), false); return;
        }
        int n = visible.size();
        List<Map<String, Object>> prior = visible.subList(n - 21, n - 1);
        Map<String, Object> latest = visible.getLast();
        BigDecimal high20 = extreme(prior, "high", true), low20 = extreme(prior, "low", false);
        BigDecimal sum = prior.stream().map(b -> decimal(b.get("volume"))).reduce(ZERO, BigDecimal::add);
        BigDecimal close = decimal(latest.get("close"));
        boolean breakout = close.compareTo(high20) > 0, breakdown = close.compareTo(low20) < 0;
        s.metrics.put("priceVolume.date", latest.get("date"));
        s.metrics.put("priceVolume.prior20High", high20); s.metrics.put("priceVolume.prior20Low", low20);
        s.metrics.put("priceVolume.breakout20", breakout); s.metrics.put("priceVolume.breakdown20", breakdown);
        if (sum.signum() > 0) {
            BigDecimal rvol = divide(decimal(latest.get("volume")).multiply(BigDecimal.valueOf(20)), sum);
            s.metrics.put("priceVolume.rvol20", rvol);
            s.metrics.put("priceVolume.priceVolumeDivergence", (breakout || breakdown) && rvol.compareTo(ONE) < 0);
        } else {
            s.miss(id, List.of("dailyBars.volume"), "Prior-20 mean volume is zero: RVOL/divergence undefined", false);
        }
        if (n >= 22) {
            var previous = visible.get(n - 2);
            BigDecimal previousHigh = extreme(visible.subList(n - 22, n - 2), "high", true);
            boolean priorBreakout = decimal(previous.get("close")).compareTo(previousHigh) > 0;
            s.metrics.put("priceVolume.failedBreakout", priorBreakout && close.compareTo(previousHigh) <= 0);
            s.metrics.put("priceVolume.pullbackHoldsBreakout", priorBreakout && close.compareTo(decimal(previous.get("close"))) < 0
                && close.compareTo(previousHigh) >= 0 && close.compareTo(previousHigh.multiply(new BigDecimal("1.03"))) <= 0);
        } else {
            s.miss(id, List.of("dailyBars"), "22 samples required to evaluate previous-bar breakout failure/pullback", false);
        }
        s.evidence.add(new Evidence(id, Map.of("asOf", asOf.toString(), "dailyBars", freeze(visible.subList(Math.max(0, n - 22), n))),
            "RVOL = latest volume / prior20 mean; close > prior20 high / < prior20 low; previous-bar breakout compared only to its own prior20; divergence = breakout/breakdown with RVOL<1; pullback holds within 3% above previous breakout level",
            s.metrics.keySet().stream().filter(k -> k.startsWith("priceVolume.")).toList()));
    }

    private static BigDecimal extreme(List<Map<String, Object>> bars, String key, boolean max) {
        return bars.stream().map(b -> decimal(b.get(key))).reduce((a, b) -> max ? a.max(b) : a.min(b)).orElseThrow();
    }

    private BigDecimal growth(State s, String id, String metric, String current, String prior, boolean required, boolean allowLoss) {
        BigDecimal[] v = s.numbers(id, required, current, prior);
        if (v == null) return null;
        if (v[1].signum() == 0 || (!allowLoss && (v[1].signum() < 0 || v[0].signum() < 0))) {
            s.miss(id, List.of(current, prior), "Nonzero comparison base required; negative physical/revenue balances invalid", required); return null;
        }
        BigDecimal change = divide(v[0].subtract(v[1]), v[1].abs());
        s.metric(id, metric, change, "(current - prior) / abs(prior)", current, prior);
        return change;
    }

    private static boolean positiveDenominator(State s, String id, String field, BigDecimal value, boolean required) {
        if (value.signum() > 0) return true;
        s.miss(id, List.of(field), "Positive denominator required; loss/zero-profit cash conversion or nonpositive P/E not comparable", required);
        return false;
    }

    private static boolean fraction(BigDecimal x) { return x.signum() >= 0 && x.compareTo(ONE) <= 0; }
    private static BigDecimal divide(BigDecimal a, BigDecimal b) { return a.divide(b, 8, RoundingMode.HALF_UP).stripTrailingZeros(); }
    private static BigDecimal decimal(Object value) {
        if (!(value instanceof Number) && !(value instanceof String)) return null;
        try { return new BigDecimal(value.toString()); } catch (NumberFormatException ex) { return null; }
    }
    private static String text(Object v) { return v instanceof String t && !t.isBlank() ? t.trim() : null; }
    private static LocalDate date(Object v) {
        try { return v instanceof LocalDate d ? d : LocalDate.parse(String.valueOf(v)); }
        catch (DateTimeParseException ex) { return null; }
    }
    private static boolean concrete(String name) {
        return name != null && !CONTINUOUS.contains(name.toUpperCase(Locale.ROOT)) && name.chars().anyMatch(Character::isDigit)
            && !name.matches("(?i).*(CONTINUOUS|MAIN|主力|连续).*");
    }
    private static Map<String, Object> map(Object value) {
        if (!(value instanceof Map<?, ?> m)) return Map.of();
        Map<String, Object> result = new LinkedHashMap<>();
        m.forEach((k, v) -> { if (k instanceof String key) result.put(key, v); });
        return result;
    }
    private static List<Map<String, Object>> maps(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        return list.stream().map(AssetResearchAnalyzer::map).toList();
    }
    private static Object freeze(Object value) {
        if (value instanceof Map<?, ?> m) {
            Map<String, Object> copy = new LinkedHashMap<>();
            m.forEach((k, v) -> copy.put(String.valueOf(k), freeze(v)));
            return Collections.unmodifiableMap(copy);
        }
        if (value instanceof List<?> list) return list.stream().map(AssetResearchAnalyzer::freeze).toList();
        if (value == null || value instanceof String || value instanceof Boolean || value instanceof Number || value instanceof LocalDate) return value;
        return String.valueOf(value);
    }

    private static final class State {
        final String type;
        final Map<String, Object> raw;
        final Map<String, Object> metrics = new LinkedHashMap<>();
        final List<Finding> support = new ArrayList<>(), conflict = new ArrayList<>();
        final List<Missing> missing = new ArrayList<>();
        final List<Evidence> evidence = new ArrayList<>();
        final Map<String, Applicability> applicability = new LinkedHashMap<>();
        final Map<String, List<ScoreComponent>> components = new LinkedHashMap<>();
        State(String type, Map<String, Object> raw) { this.type = type; this.raw = raw; }
        Object value(String path) {
            Object v = raw;
            for (String key : path.split("\\.")) { if (!(v instanceof Map<?, ?> m)) return null; v = m.get(key); }
            return v;
        }
        BigDecimal number(String path) { return decimal(value(path)); }
        void rule(String id, boolean applicable, boolean required, String reason) {
            applicability.put(id, new Applicability(applicable, required, reason));
        }
        void miss(String id, List<String> fields, String reason, boolean required) {
            missing.add(new Missing(id, fields, reason, required));
        }
        BigDecimal[] numbers(String id, boolean required, String... paths) {
            BigDecimal[] numbers = new BigDecimal[paths.length];
            List<String> absent = new ArrayList<>();
            for (int i = 0; i < paths.length; i++) {
                numbers[i] = number(paths[i]); if (numbers[i] == null) absent.add(paths[i]);
            }
            if (absent.isEmpty()) return numbers;
            miss(id, List.copyOf(absent), "Absent or non-finite/non-numeric structured metric", required); return null;
        }
        void metric(String id, String key, Object value, String formula, String... paths) {
            metrics.put(key, value);
            Map<String, Object> inputs = new LinkedHashMap<>();
            for (String path : paths) inputs.put(path, freeze(value(path)));
            evidence.add(new Evidence(id, Collections.unmodifiableMap(inputs), formula, List.of(key)));
        }
        void find(boolean positive, String id, String message, String... keys) {
            (positive ? support : conflict).add(new Finding(id, message, List.of(keys)));
        }
        void score(String dimension, String id, int max, int points, String note) {
            components.computeIfAbsent(dimension, k -> new ArrayList<>()).add(new ScoreComponent(id, max, BigDecimal.valueOf(points), note));
        }
        AssetResearchResult result() {
            Map<String, DimensionScore> scores = new LinkedHashMap<>();
            List<String> qualityIds = "STOCK".equals(type)
                ? List.of("stock.businessMix", "stock.cashConversion", "stock.growth", "stock.balanceRisk")
                : List.of("commodity.balance", "commodity.inventory", "commodity.operations");
            List<String> valuationIds = "STOCK".equals(type) ? List.of("stock.peerValuation", "stock.expectation") : List.of("basis", "term");
            for (String dim : List.of("RESEARCH_QUALITY", "VALUATION_EXPECTATION_GAP")) {
                boolean quality = "RESEARCH_QUALITY".equals(dim);
                List<ScoreComponent> parts = new ArrayList<>(components.getOrDefault(dim, List.of()));
                for (String id : quality ? qualityIds : valuationIds) {
                    if (parts.stream().noneMatch(p -> p.ruleId().equals(id))) {
                        int max = switch (id) {
                            case "stock.balanceRisk", "commodity.balance", "basis" -> 8;
                            case "stock.peerValuation" -> 10;
                            case "stock.expectation" -> 5;
                            case "commodity.inventory", "commodity.operations" -> 6;
                            case "term" -> 7;
                            default -> 4;
                        };
                        parts.add(new ScoreComponent(id, max, null, "Missing/not evaluated; no default score"));
                    }
                }
                int observedMax = parts.stream().filter(p -> p.score() != null).mapToInt(ScoreComponent::maxScore).sum();
                BigDecimal score = observedMax == 0 ? null : parts.stream().map(ScoreComponent::score).filter(java.util.Objects::nonNull).reduce(ZERO, BigDecimal::add);
                scores.put(dim, new DimensionScore(quality ? 20 : 15, score, observedMax, parts.stream().anyMatch(p -> p.score() == null), List.copyOf(parts)));
            }
            boolean coreMissing = missing.stream().anyMatch(Missing::requiredForCore);
            String status = metrics.isEmpty() ? "INSUFFICIENT" : coreMissing ? "PARTIAL" : "COMPLETE";
            return new AssetResearchResult(type, RULE_VERSION, status, Collections.unmodifiableMap(new LinkedHashMap<>(metrics)),
                List.copyOf(support), List.copyOf(conflict), List.copyOf(missing), List.copyOf(evidence),
                Collections.unmodifiableMap(new LinkedHashMap<>(applicability)), Collections.unmodifiableMap(scores));
        }
    }
}
