package com.quantpf.collector.adapter.shfe;

import com.quantpf.collector.model.CollectorMessage;
import com.quantpf.collector.model.CollectorPayload;
import com.quantpf.collector.model.CollectorSource;
import com.quantpf.collector.port.CollectorSourceAdapter;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

/**
 * 上期所日行情正式 adapter（阶段 2 首个源；默认关闭，不接 sink）。
 *
 * <p>只做“取数 + 解析 + 归一化消息”；是否落库由引擎的 {@code CollectorMessageSink} 决定。
 * 限速默认 120 秒/次、30 次/小时、100 次/日；引擎总开关与源 enabled 同时打开才会被调度。</p>
 */
@Component
public class ShfeDailyAdapter implements CollectorSourceAdapter {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId MARKET = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter BASIC = DateTimeFormatter.BASIC_ISO_DATE;

    private final ShfeProperties properties;
    private final ShfeRateLimiter limiter;
    private final HttpClient http;

    public ShfeDailyAdapter(ShfeProperties properties) {
        this.properties = properties;
        this.limiter = new ShfeRateLimiter(properties, java.time.Clock.systemUTC());
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    }

    @Override
    public String parserKey() {
        return "shfe-daily";
    }

    @Override
    public String parserVersion() {
        return "v1";
    }

    @Override
    public CollectorPayload fetch(CollectorSource source) throws Exception {
        if (!properties.isEnabled()) {
            throw new IllegalStateException("SHFE adapter disabled");
        }
        LocalDate tradeDate = tradeDate(source);
        String url = url(source, tradeDate);
        long wait = limiter.reserve(java.time.Instant.now());
        if (wait > 0) {
            Thread.sleep(wait);
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds() + 30L))
            .header("User-Agent", properties.getUserAgent())
            .header("Referer", properties.getReferer())
            .header("Accept", "application/json")
            .GET()
            .build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        String body = response.body() == null ? "" : response.body();
        if (response.statusCode() != 200) {
            return new CollectorPayload(response.statusCode(),
                response.headers().firstValue("Content-Type").orElse(""), body, List.of());
        }
        ShfeDailyParser.Page page = ShfeDailyParser.parse(body);
        List<CollectorMessage> messages = new ArrayList<>(page.quotes().size());
        for (ShfeDailyParser.ShfeQuote quote : page.quotes()) {
            messages.add(new CollectorMessage(
                "shfe:" + page.tradeDate() + ":" + quote.productId() + ":" + quote.deliveryMonth(),
                quote.productName() + " " + quote.deliveryMonth() + " 日行情",
                "开=" + quote.openPrice() + " 高=" + quote.highPrice() + " 低=" + quote.lowPrice()
                    + " 收=" + quote.closePrice() + " 结算=" + quote.settlementPrice()
                    + " 量=" + quote.volume() + " 持仓=" + quote.openInterest(),
                null,
                url,
                LocalDateTime.of(page.tradeDate(), LocalTime.of(15, 0))
                    .atZone(MARKET).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()));
        }
        return new CollectorPayload(200,
            response.headers().firstValue("Content-Type").orElse("application/json"), body, messages);
    }

    private static LocalDate tradeDate(CollectorSource source) {
        String json = source == null ? null : source.paramsJson();
        if (json != null && !json.isBlank()) {
            try {
                JsonNode params = JSON.readTree(json);
                String raw = params.path("tradeDate").asText("");
                if (raw.matches("\\d{8}")) {
                    return LocalDate.parse(raw, BASIC);
                }
                if (raw.matches("\\d{4}-\\d{2}-\\d{2}")) {
                    return LocalDate.parse(raw);
                }
            } catch (RuntimeException ignored) {
                // 参数坏时走默认日期，不把原始参数写进日志。
            }
        }
        return LocalDate.now(MARKET);
    }

    private String url(CollectorSource source, LocalDate tradeDate) {
        String template = source == null || source.endpointTemplate() == null
            || source.endpointTemplate().isBlank()
            ? properties.getDailyUrlTemplate() : source.endpointTemplate();
        return template.replace("{date}", tradeDate.format(BASIC));
    }
}
