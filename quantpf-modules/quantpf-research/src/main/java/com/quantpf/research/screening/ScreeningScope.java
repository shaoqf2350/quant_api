package com.quantpf.research.screening;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.InstrumentEntity;
import org.dromara.common.core.exception.ServiceException;
import java.util.*;

/** Validated, executable universe, not a decorative scope string. */
public record ScreeningScope(List<Long> instrumentIds, String productType) {
    public static ScreeningScope parse(String json) {
        if (json == null || json.isBlank()) { return new ScreeningScope(List.of(), null); }
        Map<String,Object> values;
        try { values = JSONUtil.parseObj(json); }
        catch (RuntimeException e) { throw new ServiceException("资产范围格式不正确"); }
        if (!Set.of("instrumentIds", "productType").containsAll(values.keySet())) {
            throw new ServiceException("资产范围只支持标的列表和资产类型，不会忽略未知条件");
        }
        List<Long> ids = new ArrayList<>();
        Object raw = values.get("instrumentIds");
        if (raw != null) {
            if (!(raw instanceof Collection<?> items) || items.size() > 5000) {
                throw new ServiceException("标的列表必须是数组且不超过5000项");
            }
            for (Object item : items) {
                try {
                    Long id = Long.valueOf(String.valueOf(item));
                    if (id <= 0) { throw new NumberFormatException(); }
                    ids.add(id);
                } catch (NumberFormatException e) { throw new ServiceException("标的ID必须是有效整数"); }
            }
        }
        String product = values.get("productType") == null ? null : String.valueOf(values.get("productType"));
        if (product != null && !Set.of("STOCK", "FUTURE").contains(product)) {
            throw new ServiceException("资产类型仅支持股票或期货");
        }
        return new ScreeningScope(ids.stream().distinct().toList(), product);
    }
    public void apply(LambdaQueryWrapper<InstrumentEntity> query) {
        if (!instrumentIds.isEmpty()) { query.in(InstrumentEntity::getId, instrumentIds); }
        if (productType != null) { query.eq(InstrumentEntity::getProductType, productType); }
    }
}
