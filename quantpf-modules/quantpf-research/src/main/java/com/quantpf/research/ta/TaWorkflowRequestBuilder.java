package com.quantpf.research.ta;

import com.quantpf.research.seminar.TaContentHashService;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * TA-1 请求体装配（详设 §5.1 入参）。
 *
 * <p>两段式：</p>
 * <ol>
 *   <li>{@link #taskBody(TaSubmitCommand)}：{@code qpf.ta.task.v1} 业务体，键按字典序固定，
 *       便于落库后重发保持一致；</li>
 *   <li>{@link #envelopeJson(JsonNode, String)}：Dify {@code /v1/workflows/run} 外壳，
 *       把业务体序列化成 {@code inputs.request_json} 并固定 {@code response_mode=blocking}。</li>
 * </ol>
 *
 * <p>{@code contentHash} 一律由 {@link TaContentHashService} 计算，本类不另实现哈希口径。</p>
 */
@Service
public class TaWorkflowRequestBuilder {

    /** 固定契约版本，不接受外部覆盖。 */
    public static final String SCHEMA = "qpf.ta.task.v1";

    private final TaContentHashService contentHashService;
    private final JsonMapper json = JsonMapper.builder().build();

    public TaWorkflowRequestBuilder(TaContentHashService contentHashService) {
        this.contentHashService = contentHashService;
    }

    /**
     * 计算并返回 {@code ta_content_hash}。
     *
     * @param command 冻结的派发输入
     * @return 64 位小写 hex
     */
    public String contentHash(TaSubmitCommand command) {
        return contentHashService.hash(command.pcode(), command.market(), command.analysisDate(),
            asOf(command), command.grantId(), command.assets());
    }

    /**
     * 生成 {@code qpf.ta.task.v1} 业务体；键序固定，重发字节一致。
     *
     * @param command 冻结的派发输入
     * @return 有序 Map，调用方负责序列化后落库
     */
    public Map<String, Object> taskBody(TaSubmitCommand command) {
        return taskBody(command, contentHash(command));
    }

    /**
     * 用已冻结的 {@code contentHash} 生成业务体。
     *
     * <p>补偿任务重放时必须用库上已存的 hash，**不得重算**：{@code asOf} 经
     * {@code DATETIME(3)} 往返后重算可能漂移，一旦漂移 TA 会判 409。</p>
     *
     * @param command     冻结的派发输入
     * @param contentHash 已落库的 {@code ta_content_hash}
     * @return 有序 Map
     */
    public Map<String, Object> taskBody(TaSubmitCommand command, String contentHash) {
        var body = new TreeMap<String, Object>();
        body.put("schemaVersion", SCHEMA);
        body.put("PCode", command.pcode());
        body.put("contentHash", contentHash);
        body.put("grantId", command.grantId());
        body.put("market", command.market());
        body.put("analysisDate", command.analysisDate());
        body.put("asOf", asOf(command));
        var assets = new ArrayList<Map<String, Object>>(command.assetCount());
        for (TaContentHashService.Asset asset : command.assets()) {
            var item = new TreeMap<String, Object>();
            item.put("symbol", asset.symbol());
            item.put("venue", asset.venue());
            item.put("assetClass", asset.assetClass());
            item.put("instrumentRef", asset.instrumentRef());
            assets.add(item);
        }
        body.put("assets", assets);
        return body;
    }

    /**
     * 业务体序列化，用于 {@code integration_outbox.body} 与 {@code body_hash}。
     *
     * @param command 冻结的派发输入
     * @return 紧凑 JSON
     */
    public String bodyJson(TaSubmitCommand command) {
        return json.writeValueAsString(taskBody(command));
    }

    /**
     * 用已冻结的 {@code contentHash} 序列化业务体。
     *
     * @param command     冻结的派发输入
     * @param contentHash 已落库的 {@code ta_content_hash}
     * @return 紧凑 JSON
     */
    public String bodyJson(TaSubmitCommand command, String contentHash) {
        return json.writeValueAsString(taskBody(command, contentHash));
    }

    /**
     * 生成 Dify 请求外壳（详设 §5.1 入参示例）。
     *
     * @param body  已落库的业务体节点；序列化后再转义进 {@code request_json}
     * @param pcode PCode，作为 {@code user}
     * @return 紧凑 JSON 外壳
     */
    public String envelopeJson(JsonNode body, String pcode) {
        var envelope = new LinkedHashMap<String, Object>();
        envelope.put("inputs", Map.of("request_json", json.writeValueAsString(body)));
        envelope.put("response_mode", "blocking");
        envelope.put("user", "qpf-" + pcode);
        return json.writeValueAsString(envelope);
    }

    private static String asOf(TaSubmitCommand command) {
        return DateTimeFormatter.ISO_INSTANT.format(command.asOf());
    }
}