package com.quantpf.domain.enums;

/**
 * 所属市场域（《2026-12-08-K线列表展示与查询增强-详细设计》§4）。
 * <p>一人三职：列表「所属市场」显示标签、前端下拉字典（{@code MarketDomain}）、
 * 列表筛选匹配规则——「展示」与「筛选」共用同一映射，口径不可能分叉。</p>
 * <p>归类规则（市场优先、资产类别兜底）：{@code market_code='US_STOCK'} → 美股；
 * 其后按资产类别 CRYPTO/STOCK/FUTURES/FOREX；{@code asset_class} 缺失时按
 * {@code product_type} 词汇归一（FUTURE↔FUTURES）兜底；其余归「指数/其他」。</p>
 */
public enum MarketDomain implements QuantDictEnum {

    US_STOCK("美股"),
    CRYPTO("币圈"),
    STOCK("股票"),
    FUTURES("期货"),
    FOREX("外汇"),
    INDEX_OTHER("指数/其他");

    private final String desc;

    MarketDomain(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 按优先级解析所属市场域：市场优先（US_STOCK），其后资产类别；
     * {@code asset_class} 为空时以 {@code product_type} 归一兜底。
     */
    public static MarketDomain resolve(String marketCode, String assetClass, String productType) {
        if ("US_STOCK".equals(marketCode)) {
            return US_STOCK;
        }
        String asset = (assetClass == null || assetClass.isBlank())
            ? normalizeProductType(productType)
            : assetClass;
        if ("CRYPTO".equals(asset)) {
            return CRYPTO;
        }
        if ("STOCK".equals(asset)) {
            return STOCK;
        }
        if ("FUTURES".equals(asset)) {
            return FUTURES;
        }
        if ("FOREX".equals(asset)) {
            return FOREX;
        }
        return INDEX_OTHER;
    }

    /**
     * 按存库值（=枚举名）取域；未知值返回 {@code null}（由 Web 层参数绑定统一拒绝）。
     */
    public static MarketDomain fromCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        for (MarketDomain item : values()) {
            if (item.name().equals(code.trim())) {
                return item;
            }
        }
        return null;
    }

    /**
     * product_type → 资产类别词汇归一（FUTURE 单数 ↔ FUTURES 复数等），未知返回 {@code null}。
     */
    private static String normalizeProductType(String productType) {
        if (productType == null) {
            return null;
        }
        return switch (productType.trim().toUpperCase()) {
            case "STOCK" -> "STOCK";
            case "FUTURE", "FUTURES" -> "FUTURES";
            case "FOREX" -> "FOREX";
            case "CRYPTO" -> "CRYPTO";
            case "INDEX" -> "INDEX";
            default -> null;
        };
    }
}
