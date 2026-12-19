package com.quantpf.research.message.cninfo;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 巨潮公告出站适配器（设计 §4.1）。只做取数与校验，不落库、不判断许可、不调用模型。
 *
 * <p>边界：固定 HTTPS 主机；不跟随重定向；响应上限 2 MiB；附件仅接受同源相对路径。
 * 请求必须携带 {@code User-Agent} 与 {@code Referer}（页面为前端异步渲染，裸请求易被拦）；
 * 请求间隔带随机抖动，连续失败按指数退避，单窗口请求数有上限。</p>
 */
@Component
public class CninfoAnnouncementClient {

    private static final Logger LOG = LoggerFactory.getLogger(CninfoAnnouncementClient.class);

    static final String SITE = "https://www.cninfo.com.cn";
    static final String STATIC_SITE = "https://static.cninfo.com.cn/";
    static final String MAPPING_PATH = "/new/data/szse_stock.json";
    static final String QUERY_PATH = "/new/hisAnnouncement/query";
    /** 固定标识我方的 UA；不使用浏览器 UA，避免伪装。 */
    static final String USER_AGENT = "QuantPF-pilot/1.0";
    /** 来源站公告列表页，作为 Referer。 */
    static final String REFERER = "https://www.cninfo.com.cn/new/commonUrl?url=disclosure/list/notice";
    static final int JITTER_MIN_MILLIS = 800;
    static final int JITTER_MAX_MILLIS = 1500;
    static final int MAX_REQUESTS_PER_WINDOW = 200;
    static final Duration DEFAULT_WINDOW = Duration.ofHours(3);
    static final long BACKOFF_BASE_MILLIS = 1000L;
    static final long BACKOFF_MAX_MILLIS = 60_000L;

    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PDF_BYTES = 20 * 1024 * 1024;
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");

    private final CninfoPilotProperties properties;
    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Sleeper sleeper;
    private final Random random;
    private final int maxRequestsPerWindow;
    private final long windowMillis;
    private final AtomicInteger requestsInWindow = new AtomicInteger();
    private final AtomicInteger consecutiveFailures = new AtomicInteger();
    private volatile long windowStartedAt = System.nanoTime();
    private volatile Map<String, String> mappingCache = Map.of();
    private volatile Instant mappingCachedAt = Instant.EPOCH;

    @Autowired
    public CninfoAnnouncementClient(CninfoPilotProperties properties) {
        this(properties, Thread::sleep, new Random(), MAX_REQUESTS_PER_WINDOW, DEFAULT_WINDOW);
    }

    /** 测试与受控装配用构造：注入休眠器、随机源与窗口预算。 */
    CninfoAnnouncementClient(CninfoPilotProperties properties, Sleeper sleeper, Random random,
                             int maxRequestsPerWindow, Duration window) {
        this.properties = properties;
        this.sleeper = sleeper;
        this.random = random;
        this.maxRequestsPerWindow = Math.max(1, maxRequestsPerWindow);
        this.windowMillis = Math.max(1L, window.toMillis());
        this.http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(properties.getConnectTimeoutSeconds()))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    }

    /** 解析试点的“市场:代码”输入；唯一支持 A 股沪深。 */
    public Optional<PilotInstrument> resolve(String instrument) {
        if (instrument == null || instrument.isBlank()) {
            return Optional.empty();
        }
        String[] parts = instrument.trim().split(":");
        if (parts.length != 2) {
            return Optional.empty();
        }
        String venue = parts[0].trim().toUpperCase(Locale.ROOT);
        String code = parts[1].trim();
        if (!code.matches("^[0-9]{6}$") || !("SSE".equals(venue) || "SZSE".equals(venue))) {
            return Optional.empty();
        }
        return Optional.of(new PilotInstrument(venue, code));
    }

    /** 查询一页公告；返回来源声明的总数，供调用方判断是否需要继续翻页。 */
    public Page fetchPage(PilotInstrument instrument, LocalDate from, LocalDate to, int pageNum) {
        String orgId = orgId(instrument.code());
        Map<String, String> form = new java.util.LinkedHashMap<>();
        form.put("pageNum", Integer.toString(pageNum));
        form.put("pageSize", Integer.toString(properties.getPageSize()));
        form.put("column", "szse");
        form.put("tabName", "fulltext");
        form.put("plate", "");
        form.put("stock", instrument.code() + "," + orgId);
        form.put("searchkey", "");
        form.put("secid", "");
        form.put("category", "");
        form.put("trade", "");
        form.put("seDate", from + "~" + to);
        form.put("sortName", "");
        form.put("sortType", "");
        form.put("isHLtitle", "false");
        JsonNode root = postForm(QUERY_PATH, form);
        long total = root.path("totalAnnouncement").asLong(0L);
        JsonNode rows = root.path("announcements");
        List<CninfoAnnouncement> items = new ArrayList<>();
        if (rows.isArray()) {
            for (JsonNode row : rows) {
                items.add(toAnnouncement(row, instrument));
            }
        } else if (!rows.isMissingNode() && !rows.isNull()) {
            throw new IllegalStateException("巨潮返回 announcements 结构非法");
        }
        return new Page(total, items);
    }

    /** 映射缓存：24 小时内有效，过期后刷新失败则最多沿用 48 小时。 */
    String orgId(String code) {
        Instant now = Instant.now();
        Map<String, String> cache = mappingCache;
        long ageHours = Duration.between(mappingCachedAt, now).toHours();
        if (!cache.isEmpty() && ageHours < properties.getMappingCacheHours()) {
            String hit = cache.get(code);
            if (hit == null) {
                throw new IllegalStateException("巨潮映射无此证券：" + code);
            }
            return hit;
        }
        try {
            Map<String, String> refreshed = loadMapping();
            mappingCache = refreshed;
            mappingCachedAt = now;
            cache = refreshed;
        } catch (RuntimeException ex) {
            if (cache.isEmpty() || ageHours >= 48) {
                throw new IllegalStateException("巨潮证券映射不可用且无有效缓存", ex);
            }
            LOG.warn("巨潮映射刷新失败，沿用缓存（ageHours={}）：{}", ageHours, ex.getMessage());
        }
        String hit = cache.get(code);
        if (hit == null) {
            throw new IllegalStateException("巨潮映射无此证券：" + code);
        }
        return hit;
    }

    private Map<String, String> loadMapping() {
        HttpRequest request = withHeaders(HttpRequest.newBuilder(URI.create(SITE + MAPPING_PATH))
            .timeout(Duration.ofSeconds(properties.getRequestTimeoutSeconds())))
            .GET().build();
        String body = guarded(() -> send(request));
        JsonNode root = parse(body);
        JsonNode list = root.path("stockList");
        if (!list.isArray() || list.isEmpty()) {
            throw new IllegalStateException("巨潮证券映射为空");
        }
        Map<String, String> map = new HashMap<>();
        for (JsonNode item : list) {
            String code = item.path("code").asText("");
            String orgId = item.path("orgId").asText("");
            if (!code.isBlank() && !orgId.isBlank()) {
                map.put(code, orgId);
            }
        }
        return Map.copyOf(map);
    }

    private JsonNode postForm(String path, Map<String, String> form) {
        StringBuilder payload = new StringBuilder();
        for (Map.Entry<String, String> entry : form.entrySet()) {
            if (payload.length() > 0) {
                payload.append('&');
            }
            payload.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8))
                .append('=')
                .append(URLEncoder.encode(entry.getValue(), StandardCharsets.UTF_8));
        }
        HttpRequest request = withHeaders(HttpRequest.newBuilder(URI.create(SITE + path))
            .timeout(Duration.ofSeconds(properties.getRequestTimeoutSeconds())))
            .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            .POST(HttpRequest.BodyPublishers.ofString(payload.toString(), StandardCharsets.UTF_8))
            .build();
        String body = guarded(() -> send(request));
        return parse(body);
    }

    /** 统一出站头：UA + Referer + Accept。缺头会被来源站拦截，故集中一处，禁止各调用点自拼。 */
    static HttpRequest.Builder withHeaders(HttpRequest.Builder builder) {
        return builder
            .header("User-Agent", USER_AGENT)
            .header("Referer", REFERER)
            .header("Accept", "application/json, text/javascript, */*; q=0.01");
    }

    /** 单次请求的节流与失败记账：先抖动休眠，成功清零，失败按指数退避。 */
    private String guarded(SendCall call) {
        beforeRequest();
        try {
            String body = call.send();
            afterSuccess();
            return body;
        } catch (ThrottledException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            afterFailure();
            throw ex;
        }
    }

    /** 请求前：窗口预算检查 + 随机抖动。 */
    void beforeRequest() {
        rollWindowIfNeeded();
        if (requestsInWindow.incrementAndGet() > maxRequestsPerWindow) {
            requestsInWindow.decrementAndGet();
            throw new BudgetExhaustedException("本轮请求数已达上限 " + maxRequestsPerWindow + "，请顺延下一轮");
        }
        sleepJitter();
    }

    void afterSuccess() {
        consecutiveFailures.set(0);
    }

    /** 请求后失败：连续失败退避（1s 起、每次翻倍、封顶 60s）。 */
    void afterFailure() {
        int failures = consecutiveFailures.incrementAndGet();
        sleepQuietly(backoffMillis(failures));
        LOG.warn("巨潮请求失败，第 {} 次连续失败，已退避 {}ms", failures, backoffMillis(failures));
    }

    /** 退避序列：1000、2000、4000……封顶 60000。 */
    static long backoffMillis(int failures) {
        if (failures <= 1) {
            return BACKOFF_BASE_MILLIS;
        }
        long base = BACKOFF_BASE_MILLIS << Math.min(failures - 1, 6);
        return Math.min(base, BACKOFF_MAX_MILLIS);
    }

    /** 随机抖动区间：下限取 max(800ms, 配置的最小间隔)，上限 1500ms。 */
    int nextJitterMillis() {
        int lower = Math.max(JITTER_MIN_MILLIS, (int) Math.min(Integer.MAX_VALUE, properties.getMinIntervalMillis()));
        int upper = Math.max(lower, JITTER_MAX_MILLIS);
        return lower + random.nextInt(upper - lower + 1);
    }

    private void sleepJitter() {
        sleepQuietly(nextJitterMillis());
    }

    private void sleepQuietly(long millis) {
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("巨潮请求被中断", ex);
        }
    }

    private synchronized void rollWindowIfNeeded() {
        long now = System.nanoTime();
        if (now - windowStartedAt >= windowMillis * 1_000_000L) {
            requestsInWindow.set(0);
            windowStartedAt = now;
            LOG.info("巨潮请求窗口重置，预算 {} 次", maxRequestsPerWindow);
        }
    }

    private String send(HttpRequest request) {
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            return decodeBody(response.statusCode(), response.body());
        } catch (IOException ex) {
            throw new IllegalStateException("巨潮请求失败：" + ex.getClass().getSimpleName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("巨潮请求被中断", ex);
        }
    }

    /**
     * 下载官方 PDF（仅 static.cninfo.com.cn，HTTPS，≤20MB）。失败抛异常，调用方决定是否降级。
     */
    public byte[] downloadPdf(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("PDF 地址为空");
        }
        URI uri = URI.create(url.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || !"static.cninfo.com.cn".equalsIgnoreCase(uri.getHost())) {
            throw new IllegalStateException("PDF 地址不是巨潮静态域");
        }
        HttpRequest request = withHeaders(HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(Math.max(30, properties.getRequestTimeoutSeconds()))))
            .GET().build();
        beforeRequest();
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("PDF HTTP " + response.statusCode());
            }
            byte[] body = response.body();
            if (body == null || body.length < 1024) {
                throw new IllegalStateException("PDF 响应过小或为空");
            }
            if (body.length > MAX_PDF_BYTES) {
                throw new IllegalStateException("PDF 超过 20MB 上限");
            }
            afterSuccess();
            return body;
        } catch (java.io.IOException ex) {
            afterFailure();
            throw new IllegalStateException("PDF 下载失败：" + ex.getClass().getSimpleName(), ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("PDF 下载被中断", ex);
        } catch (RuntimeException ex) {
            afterFailure();
            throw ex;
        }
    }
    static String decodeBody(int status, byte[] body) {
        if (status == 429) {
            throw new ThrottledException("巨潮返回 429");
        }
        if (status == 403) {
            throw new IllegalStateException("巨潮拒绝访问（HTTP 403），请核查请求头与频率");
        }
        if (status != 200) {
            throw new IllegalStateException("巨潮 HTTP " + status);
        }
        if (body == null || body.length == 0) {
            throw new IllegalStateException("巨潮返回空响应，不能视为无公告");
        }
        if (body.length > MAX_BYTES) {
            throw new IllegalStateException("巨潮响应超过 2MiB 上限");
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    private JsonNode parse(String body) {
        try {
            return json.readTree(body);
        } catch (RuntimeException ex) {
            throw new IllegalStateException("巨潮响应不是合法 JSON", ex);
        }
    }

    CninfoAnnouncement toAnnouncement(JsonNode row, PilotInstrument instrument) {
        String id = row.path("announcementId").asText("");
        if (id.isBlank() || !id.matches("^[0-9]{1,32}$")) {
            throw new IllegalStateException("巨潮公告缺少合法 announcementId");
        }
        String secCode = row.path("secCode").asText("");
        if (!instrument.code().equals(secCode)) {
            throw new IllegalStateException("巨潮返回标的与请求不一致：" + secCode);
        }
        String orgId = row.path("orgId").asText("");
        String title = plainText(row.path("announcementTitle").asText(""));
        if (title.isBlank()) {
            throw new IllegalStateException("巨潮公告缺少标题");
        }
        long millis = row.path("announcementTime").asLong(0L);
        if (millis <= 0) {
            throw new IllegalStateException("巨潮公告缺少披露时间");
        }
        Instant instant = Instant.ofEpochMilli(millis);
        LocalDateTime marketTime = LocalDateTime.ofInstant(instant, MARKET_ZONE);
        String precision = marketTime.toLocalTime().equals(java.time.LocalTime.MIDNIGHT) ? "DAY" : "MINUTE";
        String detailUrl = SITE + "/new/disclosure/detail?stockCode=" + secCode
            + "&orgId=" + urlencode(orgId)
            + "&announcementId=" + id
            + "&announcementTime=" + marketTime.toLocalDate();
        String attachment = attachmentUrl(row.path("adjunctUrl").asText(""));
        return new CninfoAnnouncement(id, secCode, orgId, title, instant, marketTime.toLocalDate(),
            precision, detailUrl, attachment);
    }

    static String attachmentUrl(String adjunctUrl) {
        if (adjunctUrl == null || adjunctUrl.isBlank()) {
            return null;
        }
        String path = adjunctUrl.trim();
        if (path.startsWith("//") || path.contains("..") || path.contains(":") || path.startsWith("/")) {
            throw new IllegalStateException("巨潮附件路径非法");
        }
        if (!path.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            return null;
        }
        return STATIC_SITE + path;
    }

    static String plainText(String raw) {
        String text = raw.replaceAll("<[^>]*>", "").replace("&nbsp;", " ").trim();
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    private static String urlencode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    /** 休眠抽象：生产用 Thread.sleep，测试注入记录器，避免真睡。 */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    /** 可注入的单次发送（测试用）。 */
    private interface SendCall {
        String send();
    }

    /** 试点标的（市场 + 6 位代码）。 */
    public record PilotInstrument(String venue, String code) {
    }

    /** 单页结果。 */
    public record Page(long total, List<CninfoAnnouncement> items) {
    }

    /** 限流信号：调用方应停止本轮并顺延。 */
    public static class ThrottledException extends IllegalStateException {
        public ThrottledException(String message) {
            super(message);
        }
    }

    /** 单窗口请求预算耗尽：本轮回滚，顺延下一窗口。 */
    public static class BudgetExhaustedException extends IllegalStateException {
        public BudgetExhaustedException(String message) {
            super(message);
        }
    }
}
