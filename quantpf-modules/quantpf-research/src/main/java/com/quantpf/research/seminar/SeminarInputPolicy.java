package com.quantpf.research.seminar;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.quantpf.research.seminar.SeminarErrors.*;
import static com.quantpf.research.seminar.SeminarModels.*;

/** Strict schema and normalization. User input never supplies DB or integration fields. */
final class SeminarInputPolicy {
    static final String SCHEMA = "qpf.seminar-input.v1";
    static final String PROFILE = "stock-research-v1";
    static final int MAX_SUBJECTS = 20;
    private static final Set<String> TIMEFRAMES = Set.of("DAY", "WEEK");
    private static final Set<String> OPERATORS = Set.of("EQ", "NE", "GT", "GTE", "LT", "LTE", "BETWEEN", "IN");
    private static final String SYMBOL = "(?:[A-Z0-9]{1,16}:)?[A-Z0-9][A-Z0-9._/-]{0,63}";
    private static final String TOKEN = "[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}";
    private SeminarInputPolicy() {}

    static Input input(Input raw) {
        if (raw == null) throw invalid("input");
        if (!SCHEMA.equals(raw.schemaVersion())) throw unknownEnum("schemaVersion");
        List<String> markets = markets(raw.markets());
        String mode = enumValue(raw.selectionMode(), "SYMBOLS", SelectionMode.class, "selectionMode");
        String period = enumValue(raw.researchPeriod(), "MEDIUM", Period.class, "researchPeriod");
        String profile = text(raw.profile(), 64, false, "profile");
        if (profile != null && !PROFILE.equals(profile)) throw unknownEnum("profile");
        List<String> symbols = symbols(raw.symbolInputs(), false);
        Options options = options(raw.options());
        if (symbols.size() > options.maxSubjects()) throw invalid("options.maxSubjects");
        Filters filters = filters(raw.filters());
        List<PatternFilter> patterns = patterns(raw.patternFilters());
        if ("SCREENING".equals(mode) && symbols.isEmpty()) throw invalid("本地初筛需填写待筛选的 A 股标的");
        if ("SYMBOLS".equals(mode) && (!filters.conditions().isEmpty() || !patterns.isEmpty())) {
            throw invalid("筛选规则与 SYMBOLS 不兼容");
        }
        return new Input(SCHEMA, markets, mode, symbols, filters, patterns, references(raw.messageRefs()),
            text(raw.researchQuestion(), 8000, false, "researchQuestion"), period, PROFILE, options);
    }

    static List<String> markets(List<String> raw) {
        if (raw == null || raw.isEmpty() || raw.size() > Market.values().length) throw invalid("markets");
        Set<String> result = new LinkedHashSet<>();
        for (String item : raw) {
            String market = text(item, 32, true, "markets").toUpperCase(Locale.ROOT);
            result.add(enumValue(market, null, Market.class, "markets"));
        }
        return List.copyOf(result);
    }

    static List<String> symbols(List<String> raw, boolean required) {
        if (raw == null || raw.isEmpty()) {
            if (required) throw invalid("symbolInputs");
            return List.of();
        }
        if (raw.size() > MAX_SUBJECTS) throw invalid("symbolInputs");
        Set<String> result = new LinkedHashSet<>();
        for (String item : raw) {
            String symbol = text(item, 81, true, "symbolInputs").toUpperCase(Locale.ROOT);
            if (!symbol.matches(SYMBOL)) throw invalid("symbolInputs");
            result.add(symbol);
        }
        return List.copyOf(result);
    }

    static String text(String raw, int max, boolean required, String field) {
        if (raw == null || raw.isBlank()) {
            if (required) throw invalid(field);
            return null;
        }
        if (raw.length() > max || raw.indexOf('\0') >= 0) throw invalid(field);
        return raw.strip();
    }

    static long id(String raw) {
        if (raw == null || !raw.matches("[1-9][0-9]{0,18}")) throw invalid("id");
        try { return Long.parseLong(raw); }
        catch (NumberFormatException ex) { throw invalid("id"); }
    }

    static long version(Long value) {
        if (value == null || value < 0 || value >= Long.MAX_VALUE) throw invalid("expectedVersion");
        return value;
    }

    private static Options options(Options raw) {
        int subjects = raw == null || raw.maxSubjects() == null ? MAX_SUBJECTS : raw.maxSubjects();
        int rounds = raw == null || raw.maxRounds() == null ? 2 : raw.maxRounds();
        if (subjects < 1 || subjects > MAX_SUBJECTS || rounds < 1 || rounds > 5) throw invalid("options");
        return new Options(subjects, rounds);
    }

    private static Filters filters(Filters raw) {
        List<Condition> conditions = raw == null ? null : raw.conditions();
        String logic = enumValue(raw == null ? null : raw.logic(), "AND", Logic.class, "filters.logic");
        if (conditions == null) return new Filters(logic, List.of());
        if (conditions.size() > 50) throw invalid("filters.conditions");
        var result = new ArrayList<Condition>();
        for (Condition c : conditions) {
            if (c == null) throw invalid("filters.conditions");
            token(c.factorCode(), "filters.factorCode");
            token(c.ruleVersion(), "filters.ruleVersion");
            if (c.operator() == null || !OPERATORS.contains(c.operator())) throw unknownEnum("filters.operator");
            if (c.timeframe() == null || !TIMEFRAMES.contains(c.timeframe())) throw unknownEnum("filters.timeframe");
            List<BigDecimal> values = c.values();
            int count = values == null ? 0 : values.size();
            boolean validCount = switch (c.operator()) {
                case "BETWEEN" -> count == 2;
                case "IN" -> count >= 1 && count <= 20;
                default -> count == 1;
            };
            if (!validCount || values.stream().anyMatch(v -> v == null || v.precision() > 18 || v.scale() < -8 || v.scale() > 8)) {
                throw invalid("filters.values");
            }
            result.add(new Condition(c.factorCode(), c.operator(), List.copyOf(values), c.timeframe(), c.ruleVersion()));
        }
        return new Filters(logic, List.copyOf(result));
    }

    private static List<PatternFilter> patterns(List<PatternFilter> raw) {
        if (raw == null) return List.of();
        if (raw.size() > 20) throw invalid("patternFilters");
        for (PatternFilter p : raw) {
            if (p == null) throw invalid("patternFilters");
            token(p.patternCode(), "patternCode");
            token(p.version(), "patternVersion");
            if (p.timeframe() == null || !TIMEFRAMES.contains(p.timeframe())) throw unknownEnum("pattern.timeframe");
        }
        return List.copyOf(raw);
    }

    private static List<MessageRef> references(List<MessageRef> raw) {
        if (raw == null) return List.of();
        if (raw.size() > 100) throw invalid("messageRefs");
        for (MessageRef ref : raw) {
            if (ref == null || ref.versionNo() == null || ref.versionNo() < 1) throw invalid("messageRefs");
            id(ref.messageId());
        }
        return List.copyOf(new LinkedHashSet<>(raw));
    }

    private static void token(String raw, String field) {
        if (raw == null || !raw.matches(TOKEN)) throw invalid(field);
    }

    private static <E extends Enum<E>> String enumValue(String raw, String fallback, Class<E> type, String field) {
        String value = raw == null ? fallback : raw;
        try { return Enum.valueOf(type, value).name(); }
        catch (IllegalArgumentException | NullPointerException ex) { throw unknownEnum(field); }
    }

    private enum Logic { AND, OR }
}
