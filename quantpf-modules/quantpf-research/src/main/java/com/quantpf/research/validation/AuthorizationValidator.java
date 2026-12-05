package com.quantpf.research.validation;

import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.DataSource;
import com.quantpf.domain.enums.DataSourceStatus;
import com.quantpf.domain.persistence.mapper.DataSourceMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 研究授权门禁：未知即阻断，不能用来源健康状态或非拒绝值推断研究授权。
 * 正向状态沿用模块一出站契约 CONFIRMED，以及总设的 PERSONAL_RESEARCH_ALLOWED。
 * 这两个值只代表研究使用，不能推导筛选、回测、Paper 或商业使用资格。
 */
@Component
@RequiredArgsConstructor
public class AuthorizationValidator implements DraftValidator {

    private static final Set<String> RESEARCH_AUTHORIZATION =
        Set.of("CONFIRMED", "PERSONAL_RESEARCH_ALLOWED");
    private static final Set<String> USABLE_SOURCE_STATUS = Set.of(
        DataSourceStatus.ACTIVE.name(), DataSourceStatus.DEGRADED.name(), DataSourceStatus.EXPIRING.name());

    private final DataSourceMapper dataSourceMapper;

    @Override
    public int getOrder() {
        return 40;
    }

    @Override
    public String code() {
        return "AUTHORIZATION_BLOCKED";
    }

    @Override
    public DraftValidationResult validate(DraftValidationContext ctx) {
        Object cached = ctx.getAttribute(CitationValidator.ATTR_MATERIALS);
        if (!(cached instanceof Map<?, ?> materials) || materials.isEmpty()) {
            return DraftValidationResult.fail(code(), "无已解析材料，无法确认研究授权；待人工补齐，禁止自动升级");
        }
        List<String> violations = new ArrayList<>();
        Set<Long> sourceIds = new LinkedHashSet<>();
        for (Map.Entry<?, ?> entry : materials.entrySet()) {
            if (!(entry.getValue() instanceof DataRawSnapshot snapshot)) {
                violations.add("材料[" + entry.getKey() + "]解析结果无效");
                continue;
            }
            String auth = snapshot.getAuthorizationStatus();
            if (StrUtil.isBlank(auth) || !RESEARCH_AUTHORIZATION.contains(auth.trim().toUpperCase(Locale.ROOT))) {
                violations.add("材料[" + entry.getKey() + "]研究授权未确认（" + auth + "）");
            }
            if (snapshot.getSourceId() == null) {
                violations.add("材料[" + entry.getKey() + "]缺少来源，无法确认授权资格");
            } else {
                sourceIds.add(snapshot.getSourceId());
            }
        }
        Map<Long, DataSource> sources = new LinkedHashMap<>();
        for (List<Long> batch : MaterialRefResolver.partition(new ArrayList<>(sourceIds), MaterialRefResolver.BATCH_SIZE)) {
            List<DataSource> found = dataSourceMapper.selectBatchIds(batch);
            if (found != null) {
                for (DataSource source : found) {
                    if (source != null && source.getPkId() != null) {
                        sources.put(source.getPkId(), source);
                    }
                }
            }
        }
        for (Long sourceId : sourceIds) {
            DataSource source = sources.get(sourceId);
            if (source == null) {
                violations.add("来源[" + sourceId + "]不存在，授权资格未知");
                continue;
            }
            if (!USABLE_SOURCE_STATUS.contains(StrUtil.nullToEmpty(source.getStatus()))) {
                violations.add("来源[" + sourceId + "]生命周期状态不允许使用（" + source.getStatus() + "）");
            }
            LocalDate expiry = source.getExpiryDate();
            if (expiry != null && (expiry.isBefore(LocalDate.now())
                || (ctx.getTask().getAsOfTime() != null && expiry.isBefore(ctx.getTask().getAsOfTime().toLocalDate())))) {
                violations.add("来源[" + sourceId + "]授权已到期（" + expiry + "）");
            }
        }
        if (!violations.isEmpty()) {
            return DraftValidationResult.fail(code(), "授权校验未通过："
                + String.join("；", violations.subList(0, Math.min(violations.size(), 5)))
                + "；待人工核验，不得推断授权通过");
        }
        return DraftValidationResult.ok("材料研究授权与来源生命周期校验通过（不代表下游用途资格）");
    }
}
