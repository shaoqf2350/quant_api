package com.quantpf.research.fact;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.domain.enums.DataQualityStatus;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

/** 事实元数据唯一来源：模块一快照、来源与质量治理记录，不接受 AI 自报元数据。 */
@Component
@RequiredArgsConstructor
public class FactMaterialAuthority {
    private final DataRawSnapshotMapper snapshotMapper;
    private final DataSourceMapper sourceMapper;
    private final DataQualityIssueMapper qualityMapper;

    public DataRawSnapshot resolve(ResearchTask task, Map<String, Object> candidate) {
        Set<String> refs = new LinkedHashSet<>();
        for (String key : List.of("materialId", "materialRef", "sourceRef", "snapshotId")) {
            Object value = candidate.get(key);
            if (value instanceof String || value instanceof Number) {
                if (StrUtil.isNotBlank(String.valueOf(value))) refs.add(String.valueOf(value).trim());
            }
        }
        if (refs.isEmpty() || StrUtil.isBlank(task.getMaterialIds())) {
            throw new ServiceException("事实候选缺少任务允许的材料引用");
        }
        Set<Long> allowed = new HashSet<>();
        for (String ref : task.getMaterialIds().split(",")) allowed.add(resolveOne(ref.trim()).getPkId());
        DataRawSnapshot material = null;
        for (String ref : refs) {
            DataRawSnapshot resolved = resolveOne(ref);
            if (!allowed.contains(resolved.getPkId()) || (material != null && !material.getPkId().equals(resolved.getPkId()))) {
                throw new ServiceException("事实引用越界或同一条目指向不同内容版本");
            }
            material = resolved;
        }
        String requestedHash = JsonSafe.str(candidate, "contentHash");
        if (requestedHash == null) requestedHash = JsonSafe.str(candidate, "materialVersion");
        if (requestedHash != null && !requestedHash.equals(material.getContentHash())) {
            throw new ServiceException("事实引用内容版本不匹配");
        }
        assertUsable(material, task.getAsOfTime());
        return material;
    }

    private DataRawSnapshot resolveOne(String ref) {
        Long id = JsonSafe.toLong(ref);
        if (id != null) {
            DataRawSnapshot material = snapshotMapper.selectById(id);
            if (material != null) return material;
        } else {
            List<DataRawSnapshot> found = snapshotMapper.selectList(new LambdaQueryWrapper<DataRawSnapshot>()
                .eq(DataRawSnapshot::getSnapshotId, ref).or().eq(DataRawSnapshot::getExternalId, ref));
            if (found != null && found.size() == 1) return found.get(0);
        }
        throw new ServiceException("材料引用不存在或有多个版本，必须唯一指定：" + ref);
    }

    public void populate(ResearchClaim claim, DataRawSnapshot material) {
        claim.setMaterialId(material.getPkId());
        claim.setMaterialVersion(material.getContentHash());
        claim.setPublishedAt(material.getPublishedAt());
        claim.setAvailableAt(material.getAvailableAt());
        claim.setAuthorizationStatus(material.getAuthorizationStatus());
        String quality = quality(material.getPkId());
        claim.setQualityStatus(quality);
        // 使用现有质量状态值，不创造另一套冲突编码；缺少治理结果不会取 AI 的 conflictStatus。
        claim.setConflictStatus("CONFLICTED".equals(quality) ? "CONFLICTED" : null);
    }

    public void assertVerifiedMetadata(ResearchClaim claim, LocalDateTime asOf) {
        if (claim.getMaterialId() == null) throw new ServiceException("事实缺少权威材料引用");
        DataRawSnapshot material = snapshotMapper.selectById(claim.getMaterialId());
        assertUsable(material, asOf);
        if (!Objects.equals(material.getContentHash(), claim.getMaterialVersion())) {
            throw new ServiceException("事实引用已不是原内容版本，必须重研");
        }
        String quality = quality(material.getPkId());
        if (!"AVAILABLE".equals(quality) && !"PARTIAL".equals(quality)) {
            throw new ServiceException("事实材料质量需先处理：" + quality);
        }
        if (StrUtil.isBlank(claim.getQuoteText())) throw new ServiceException("事实缺少可人工核验的原文引用");
        if (StrUtil.isBlank(material.getRawContent())
            || !cn.hutool.crypto.digest.DigestUtil.sha256Hex(material.getRawContent()).equalsIgnoreCase(material.getContentHash())
            || !material.getRawContent().contains(claim.getQuoteText())) {
            throw new ServiceException("事实引文与权威原文/内容哈希不匹配");
        }
        if (claim.getValidTo() != null && !claim.getValidTo().isAfter(LocalDateTime.now())) {
            throw new ServiceException("事实已超出生效期限");
        }
        // 仅重新读取校验，不改写既有内容版本或历史元数据。
    }

    private void assertUsable(DataRawSnapshot material, LocalDateTime asOf) {
        if (material == null || StrUtil.isBlank(material.getContentHash())) throw new ServiceException("权威快照或内容版本缺失");
        if (!Set.of("CONFIRMED", "PERSONAL_RESEARCH_ALLOWED").contains(StrUtil.nullToEmpty(material.getAuthorizationStatus()))) {
            throw new ServiceException("材料研究授权未确认");
        }
        DataSource source = material.getSourceId() == null ? null : sourceMapper.selectById(material.getSourceId());
        if (source == null || !Set.of("ACTIVE", "DEGRADED", "EXPIRING").contains(StrUtil.nullToEmpty(source.getStatus()))
            || (source.getExpiryDate() != null && source.getExpiryDate().isBefore(LocalDate.now()))) {
            throw new ServiceException("材料来源不存在或授权生命周期不可用");
        }
        if (asOf == null || material.getAvailableAt() == null || material.getAvailableAt().isAfter(asOf)
            || (material.getPublishedAt() != null && material.getPublishedAt().isAfter(asOf))
            || (material.getObservedAt() != null && material.getObservedAt().isAfter(asOf))) {
            throw new ServiceException("材料在研究时点不可见或可见性未知");
        }
    }

    private String quality(Long materialId) {
        List<DataQualityIssue> issues = qualityMapper.selectList(new LambdaQueryWrapper<DataQualityIssue>()
            .and(q -> q.eq(DataQualityIssue::getSnapshotId, materialId)
                .or(s -> s.eq(DataQualityIssue::getSubjectType, "MATERIAL").eq(DataQualityIssue::getSubjectId, materialId))));
        if (issues == null || issues.isEmpty()) return null;
        // 问题表缺记录不等于已经通过质量检查；仅有模块一明确 AVAILABLE 记录才具备正向依据。
        List<String> ranking = List.of("AVAILABLE", "PENDING_REVIEW", "PARTIAL", "DELAYED", "STALE", "CONFLICTED", "INVALID", "UNAUTHORIZED");
        Set<String> closed = Set.of("RESOLVED", "VERIFIED", "CLOSED");
        Set<String> knownLifecycle = Set.of("OPEN", "ANALYZING", "WAITING_SOURCE", "WAITING_HUMAN", "RESOLVED", "VERIFIED", "CLOSED");
        String worst = null;
        boolean positive = false;
        for (DataQualityIssue issue : issues) {
            if (issue == null || !ranking.contains(issue.getQualityStatus()) || !knownLifecycle.contains(StrUtil.nullToEmpty(issue.getIssueStatus()))) return null;
            if (DataQualityStatus.AVAILABLE.name().equals(issue.getQualityStatus())) positive = true;
            if (!closed.contains(issue.getIssueStatus()) && (worst == null || ranking.indexOf(issue.getQualityStatus()) > ranking.indexOf(worst))) {
                worst = issue.getQualityStatus();
            }
        }
        return worst != null ? worst : positive ? DataQualityStatus.AVAILABLE.name() : null;
    }
}
