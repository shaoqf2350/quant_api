package com.quantpf.research.seminar;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 派发内容哈希 {@code ta_content_hash}（详设 §4.6 B2、spec §5.1）。
 *
 * <p>对“规范 JSON”取哈希，不是对请求 body 取哈希：</p>
 * <ul>
 *   <li>键按字典序升序，键与值之间无空格（等价 Python {@code separators=(",", ":")}）；</li>
 *   <li>{@code assets} 按 {@code symbol} 升序，元素内键亦按字典序；</li>
 *   <li>参与哈希的键是 {@code pcode}（小写），而请求字段是 {@code PCode}（大写）；</li>
 *   <li>{@code grantId} 必须在哈希内，改它即改哈希。</li>
 * </ul>
 *
 * <p>因此 body 允许美化打印，哈希不变；反之改任一字段值，哈希必变，TA 应返回
 * 409 {@code PCODE_CONFLICT}。</p>
 */
@Service
public class TaContentHashService {

    private static final Logger LOG = LoggerFactory.getLogger(TaContentHashService.class);

    /** 资产类别取值，本期只用 {@code STOCK}。 */
    private static final Set<String> ASSET_CLASSES =
        Set.of("STOCK", "FUTURES", "FOREX", "SPOT", "FUND", "ETF");

    /**
     * 参与哈希的标的。
     *
     * @param symbol        证券代码，不带交易所后缀
     * @param venue         交易所，如 {@code SSE}/{@code SZSE}
     * @param assetClass    资产类别
     * @param instrumentRef 台账主键，19 位数字
     */
    public record Asset(String symbol, String venue, String assetClass, String instrumentRef) {
    }

    /**
     * 计算 {@code ta_content_hash}。
     *
     * @param pcode        19 位 PCode
     * @param market       市场编码
     * @param analysisDate 市场本地分析日，{@code YYYY-MM-DD}
     * @param asOf         研究点时，ISO-8601 UTC
     * @param grantId      外发授权 ID
     * @param assets       标的列表，1–30 个
     * @return 64 位小写 hex
     * @throws IllegalArgumentException 入参不满足契约
     */
    public String hash(String pcode, String market, String analysisDate, String asOf,
                       String grantId, List<Asset> assets) {
        String canonical = canonicalJson(pcode, market, analysisDate, asOf, grantId, assets);
        String value = sha256Hex(canonical);
        LOG.debug("计算 ta_content_hash：pcode={}，market={}，analysisDate={}，assets={}，contentHash={}",
            pcode, market, analysisDate, assets == null ? 0 : assets.size(), value);
        return value;
    }

    /**
     * 生成规范 JSON，供排障比对与单测断言使用。
     *
     * @return 无空白、键序固定的 JSON 字符串
     */
    public String canonicalJson(String pcode, String market, String analysisDate, String asOf,
                                String grantId, List<Asset> assets) {
        require(pcode != null && pcode.matches("[0-9]{19}"), "PCode 必须是 19 位数字");
        require(notBlank(market), "market 不能为空");
        require(analysisDate != null && analysisDate.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"), "analysisDate 必须是 YYYY-MM-DD");
        require(notBlank(asOf), "asOf 不能为空");
        require(grantId != null && grantId.matches("[A-Za-z0-9._:-]{1,128}"), "grantId 格式非法");
        require(assets != null && !assets.isEmpty() && assets.size() <= 30, "assets 数量必须在 1–30 之间");

        List<Asset> sorted = new ArrayList<>(assets);
        sorted.sort(Comparator.comparing(Asset::symbol));
        Set<String> seen = new LinkedHashSet<>();
        for (Asset asset : sorted) {
            require(asset != null, "assets 含空元素");
            require(notBlank(asset.symbol()) && !asset.symbol().contains("."), "symbol 不能带交易所后缀");
            require(notBlank(asset.venue()), "venue 不能为空");
            require(asset.assetClass() != null && ASSET_CLASSES.contains(asset.assetClass()), "assetClass 不在枚举内");
            require(asset.instrumentRef() != null && asset.instrumentRef().matches("[0-9]{19}"), "instrumentRef 必须是 19 位数字");
            require(seen.add(asset.symbol()), "assets 存在重复 symbol: " + asset.symbol());
        }

        StringBuilder json = new StringBuilder(256);
        json.append('{');
        field(json, "analysisDate", analysisDate).append(',');
        field(json, "asOf", asOf).append(',');
        json.append("\"assets\":[");
        for (int i = 0; i < sorted.size(); i++) {
            Asset asset = sorted.get(i);
            if (i > 0) {
                json.append(',');
            }
            json.append('{');
            field(json, "assetClass", asset.assetClass()).append(',');
            field(json, "instrumentRef", asset.instrumentRef()).append(',');
            field(json, "symbol", asset.symbol()).append(',');
            field(json, "venue", asset.venue());
            json.append('}');
        }
        json.append("],");
        field(json, "grantId", grantId).append(',');
        field(json, "market", market).append(',');
        field(json, "pcode", pcode);
        return json.append('}').toString();
    }

    private static StringBuilder field(StringBuilder json, String name, String value) {
        json.append('"').append(name).append("\":\"");
        escape(json, value);
        return json.append('"');
    }

    /** 只处理 JSON 必需的转义，保持与 Python json.dumps 默认行为一致。 */
    private static void escape(StringBuilder json, String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                case '\b' -> json.append("\\b");
                case '\f' -> json.append("\\f");
                default -> {
                    if (c < 0x20) {
                        json.append(String.format("\\u%04x", (int) c));
                    } else {
                        json.append(c);
                    }
                }
            }
        }
    }

    private static String sha256Hex(String text) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }
}
