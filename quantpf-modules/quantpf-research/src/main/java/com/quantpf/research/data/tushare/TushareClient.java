package com.quantpf.research.data.tushare;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tushare 客户端骨架（DATA-02 S4）：token 从环境变量注入，单次超时，零重试。
 * 已接通 {@code daily}（D1）与 {@code trade_cal}（D3 校验源，默认关闭）；无 token 时
 * {@link #available()} 为 false，调用方返回 NOT_READY 或跳过采集，不阻断启动。
 */
@Component
public class TushareClient {

    private static final Logger LOG = LoggerFactory.getLogger(TushareClient.class);
    private static final String API = "https://api.tushare.pro";

    private final String token;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final JsonMapper json = JsonMapper.builder().build();

    public TushareClient(@Value("${quantpf.research.data.tushare.token:}") String token) {
        this.token = token == null ? "" : token.trim();
    }

    /** token 是否已配置。 */
    public boolean available() {
        return !token.isEmpty();
    }

    /**
     * 日线拉取（仅 D1）。
     *
     * @param tsCode 标的代码（Tushare 口径）
     * @param startDate 起日
     * @param endDate 止日
     * @return 原始 JSON
     */
    public JsonNode daily(String tsCode, String startDate, String endDate) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("ts_code", tsCode);
        params.put("start_date", startDate);
        params.put("end_date", endDate);
        return post("daily", params, "market.bars");
    }

    /**
     * 交易日历拉取（D3 会员后的校验源，需 2000 积分；{@code trade-cal-enabled=false} 时不调用）。
     *
     * @param exchange 交易所（SSE/SZSE）
     * @param startDate 起日
     * @param endDate 止日
     * @return 原始 JSON
     */
    public JsonNode tradeCal(String exchange, String startDate, String endDate) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("exchange", exchange);
        params.put("start_date", startDate);
        params.put("end_date", endDate);
        params.put("is_open", "1");
        return post("trade_cal", params, "market.calendar");
    }

    /**
     * 股票列表（DATA-05 第一批，只读；写 {@code quantpf_instrument} 归 DATA-06）。
     *
     * @param listStatus L=上市 D=退市 P=暂停上市
     * @return 原始 JSON
     */
    public JsonNode stockBasic(String listStatus) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("list_status", listStatus);
        return post("stock_basic", params, "fundamentals.profile");
    }

    /**
     * 指数日线（DATA-05 第一批）。指数必须落 {@code asset_class='INDEX'} 的标的，
     * 不得与同码个股（如 000001.SH 上证指数 vs 000001.SZ 平安银行）串号。
     *
     * @param tsCode 指数代码（形如 000300.SH）
     * @param startDate 起日
     * @param endDate 止日
     * @return 原始 JSON
     */
    public JsonNode indexDaily(String tsCode, String startDate, String endDate) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("ts_code", tsCode);
        params.put("start_date", startDate);
        params.put("end_date", endDate);
        return post("index_daily", params, "market.bars");
    }

    /**
     * daily_basic：日频指标（换手率/量比/PE/PB/总市值）。配额 1 次/小时（2026-12-05 实测），
     * 一次调用给全市场当日快照，调用方据此同时回填 D1 的 turnover_rate 与 D2 的快照指标。
     *
     * @param tradeDate 交易日期（yyyyMMdd）
     * @return 原始 JSON
     */
    public JsonNode dailyBasic(String tradeDate) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("trade_date", tradeDate);
        return post("daily_basic", params, "market.snapshot");
    }

    private JsonNode post(String apiName, Map<String, Object> params, String datasetCode) {
        if (!available()) {
            throw new IllegalStateException("TUSHARE_TOKEN 未配置");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("api_name", apiName);
        body.put("token", token);
        body.put("params", params);
        body.put("fields", "");
        byte[] bytes = json.writeValueAsBytes(body);
        HttpRequest request = HttpRequest.newBuilder(URI.create(API)).timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofByteArray(bytes)).build();
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Tushare HTTP " + response.statusCode());
            }
            JsonNode root = json.readTree(new String(response.body(), java.nio.charset.StandardCharsets.UTF_8));
            int code = root.path("code").asInt(0);
            if (code != 0) {
                LOG.warn("Tushare 业务码非 0：api={} code={} msg={}", apiName, code, root.path("msg").asString(""));
                throw new com.quantpf.research.data.spi.DatasetNotReadyException(datasetCode,
                    "Tushare 拒绝：" + code);
            }
            return root;
        } catch (com.quantpf.research.data.spi.DatasetNotReadyException ex) {
            throw ex;
        } catch (java.io.IOException | RuntimeException ex) {
            throw new com.quantpf.research.data.spi.DatasetNotReadyException(datasetCode,
                "Tushare 不可达：" + ex.getClass().getSimpleName());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new com.quantpf.research.data.spi.DatasetNotReadyException(datasetCode, "Tushare 调用被中断");
        }
    }
}
