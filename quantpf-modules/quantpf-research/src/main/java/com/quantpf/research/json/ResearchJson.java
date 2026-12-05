package com.quantpf.research.json;

import cn.hutool.core.util.StrUtil;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模块二内部 JSON 读写工具（Jackson 3 = tools.jackson，与底座 ruoyi-common-json 同源实现）。
 *
 * <p>设计约束：Dify/AI 产出与历史 JSON 列一律视为<b>不可信输入</b>——所有解析方法
 * 静默降级（返回 null/空集合），不抛异常；序列化 null 安全。禁止用本类结果直接驱动
 * 状态机数值（结论数值必须由确定性代码生成，详设_2 §17）。</p>
 *
 * <p>独立静态 {@link JsonMapper}（不依赖 Spring 容器），供 screening/card/handoff/brief/qa
 * 各包共用，避免逐类重复 Jackson 样板代码。</p>
 *
 * @author QuantPF
 */
public final class ResearchJson {

    /** 模块内共享映射器（线程安全；不注册任何自定义模块，行为可预期） */
    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    private ResearchJson() {
    }

    /**
     * 对象序列化为 JSON 字符串（null 安全）。
     *
     * @param value 任意对象（Map/List/record 等）
     * @return JSON 字符串；入参 null 或序列化失败返回 null
     */
    public static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 安静解析 JSON 树。
     *
     * @param text JSON 文本
     * @return JsonNode；文本为空或非法 JSON 返回 null（不抛异常）
     */
    public static JsonNode readTree(String text) {
        if (StrUtil.isBlank(text)) {
            return null;
        }
        try {
            return MAPPER.readTree(text);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 安静解析 JSON 对象文本为 Map。
     *
     * @param text JSON 对象文本
     * @return 字段 Map（永不为 null）；非法/非对象文本返回空 Map
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> readMap(String text) {
        if (StrUtil.isBlank(text)) {
            return new LinkedHashMap<>();
        }
        try {
            Map<String, Object> parsed = MAPPER.readValue(text, Map.class);
            return parsed == null ? new LinkedHashMap<>() : parsed;
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * 安静解析 JSON 数组文本为长整型 ID 列表。
     *
     * <p>兼容两种元素形态：数值 {@code [1,2]} 与字符串 {@code ["1","2"]}；
     * 非数值元素跳过（不可信输入防御）。</p>
     *
     * @param text JSON 数组文本
     * @return ID 列表（永不为 null，保持原顺序去重）；非法文本返回空列表
     */
    public static List<Long> readLongList(String text) {
        List<Long> result = new ArrayList<>();
        JsonNode node = readTree(text);
        if (node == null || !node.isArray()) {
            return result;
        }
        for (JsonNode item : node) {
            Long value = null;
            if (item != null && item.isNumber()) {
                value = item.asLong();
            } else if (item != null && item.isString()) {
                try {
                    value = Long.valueOf(item.asText().trim());
                } catch (NumberFormatException ignored) {
                    // 非数值字符串元素：跳过（AI/历史数据不可信）
                }
            }
            if (value != null && !result.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }

    /**
     * 安静解析 JSON 数组文本为节点列表。
     *
     * @param text JSON 数组文本
     * @return 元素节点列表（永不为 null）；非法/非数组文本返回空列表
     */
    public static List<JsonNode> readArray(String text) {
        List<JsonNode> result = new ArrayList<>();
        JsonNode node = readTree(text);
        if (node == null || !node.isArray()) {
            return result;
        }
        node.forEach(result::add);
        return result;
    }

    /**
     * 取节点文本字段（null 安全）。
     *
     * @param node  JSON 节点（可为 null）
     * @param field 字段名
     * @return 字段文本；节点/字段缺失或为 null 返回 null
     */
    public static String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return null;
        }
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        // 标量取其文本表示；容器（对象/数组）返回序列化文本，避免 asText() 对容器返回空串丢信息
        return value.isValueNode() ? value.asText() : value.toString();
    }
}
