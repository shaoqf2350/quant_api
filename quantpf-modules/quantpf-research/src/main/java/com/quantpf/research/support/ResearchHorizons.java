package com.quantpf.research.support;

import java.util.Locale;
import java.util.regex.*;

/** Explicit time-unit parsing: DAYS must never match the letter Y as YEARS. */
public final class ResearchHorizons {
    private static final Pattern PERIOD = Pattern.compile("^(\\d+)(Y|YEARS?|M|MONTHS?|D|DAYS?|_TRADING_DAYS)$");
    private ResearchHorizons() { }
    public static String period(String horizon) {
        if (horizon == null || horizon.isBlank()) { return null; }
        String value = horizon.trim().toUpperCase(Locale.ROOT);
        if (java.util.Set.of("SHORT", "MEDIUM", "LONG").contains(value)) { return value; }
        Matcher matcher = PERIOD.matcher(value);
        if (!matcher.matches()) { return null; }
        int length;
        try { length = Integer.parseInt(matcher.group(1)); } catch (NumberFormatException e) { return null; }
        if (length <= 0) { return null; }
        String unit = matcher.group(2);
        if (unit.startsWith("Y")) { return "LONG"; }
        if (unit.startsWith("M")) { return length >= 12 ? "LONG" : "MEDIUM"; }
        return length >= 252 ? "LONG" : length >= 60 ? "MEDIUM" : "SHORT";
    }
}
