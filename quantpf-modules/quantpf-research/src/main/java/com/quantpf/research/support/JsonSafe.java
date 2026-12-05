package com.quantpf.research.support;

import cn.hutool.core.date.DateUtil;
import cn.hutool.core.util.NumberUtil;
import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import lombok.extern.slf4j.Slf4j;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/**
 * 不可信 JSON/Map 数据安全解析工具（模块二共用）。
 *
 * <p>Dify/TA 输出一律视为不可信外部输入：所有取值方法<strong>永不抛异常、永不返回需判空的意外类型</strong>，
 * 解析失败返回 null / 空集合并 log.debug（硬性要求：严禁空指针）。</p>
 *
 * @author QuantPF
 */
@Slf4j
public final class JsonSafe {

    private JsonSafe() {
    }

    /**
     * 对象转字符串（null 安全；空白串归一为 null）。
     */
    public static String str(Object value) {
        if (value == null) {
            return null;
        }
        String s = value instanceof String ? (String) value : String.valueOf(value);
        return StrUtil.isBlank(s) ? null : s;
    }

    /**
     * 从 Map 取字符串（Map/key 为 null 安全）。
     */
    public static String str(Map<String, Object> map, String key) {
        return map == null ? null : str(map.get(key));
    }

    /**
     * 对象转 Long（Number/数字字符串；解析失败返回 null）。
     */
    public static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(value).trim();
        return NumberUtil.isLong(s) ? Long.valueOf(s) : null;
    }

    /**
     * 对象转 Integer（Number/数字字符串；解析失败返回 null）。
     */
    public static Integer toInt(Object value) {
        Long l = toLong(value);
        return l == null ? null : l.intValue();
    }

    /**
     * 对象转 List&lt;Map&gt;：兼容 List 实例与 JSON 数组字符串；解析失败返回空列表（永不 null）。
     */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> listOfMaps(Object value) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (value == null) {
            return result;
        }
        try {
            Object source = value;
            if (source instanceof String s) {
                if (StrUtil.isBlank(s) || !JSONUtil.isTypeJSONArray(s)) {
                    return result;
                }
                source = JSONUtil.parseArray(s);
            }
            if (source instanceof Iterable<?> iterable) {
                for (Object item : iterable) {
                    if (item instanceof Map<?, ?> m) {
                        result.add((Map<String, Object>) m);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("listOfMaps 解析失败（返回已收集部分）：{}", e.getMessage());
        }
        return result;
    }

    /**
     * 对象转 Map：兼容 Map 实例与 JSON 对象字符串；解析失败返回 null。
     */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> mapOf(Object value) {
        if (value == null) {
            return null;
        }
        try {
            if (value instanceof Map<?, ?> m) {
                return (Map<String, Object>) m;
            }
            if (value instanceof String s && JSONUtil.isTypeJSONObject(s)) {
                return JSONUtil.parseObj(s);
            }
        } catch (Exception e) {
            log.debug("mapOf 解析失败：{}", e.getMessage());
        }
        return null;
    }

    /**
     * 对象转 LocalDateTime：兼容 LocalDateTime/Date/epoch 毫秒/常见时间字符串；解析失败返回 null。
     */
    public static LocalDateTime toTime(Object value) {
        if (value == null) {
            return null;
        }
        try {
            if (value instanceof LocalDateTime ldt) {
                return ldt;
            }
            if (value instanceof Date d) {
                return DateUtil.toLocalDateTime(d);
            }
            if (value instanceof Number n) {
                return DateUtil.toLocalDateTime(new Date(n.longValue()));
            }
            String s = String.valueOf(value).trim();
            if (StrUtil.isBlank(s)) {
                return null;
            }
            if (NumberUtil.isLong(s)) {
                return DateUtil.toLocalDateTime(new Date(Long.parseLong(s)));
            }
            return DateUtil.parse(s).toLocalDateTime();
        } catch (Exception e) {
            log.debug("toTime 解析失败，value={}：{}", value, e.getMessage());
            return null;
        }
    }

    /**
     * 对象序列化为 JSON 字符串（String 原样返回；null 返回 null）。
     */
    public static String toJson(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String s) {
            return s;
        }
        try {
            return JSONUtil.toJsonStr(value);
        } catch (Exception e) {
            log.debug("toJson 序列化失败：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 截断字符串到指定长度（null 安全，落库前防列溢出）。
     */
    public static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }
}
