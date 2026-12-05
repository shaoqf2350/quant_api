package com.quantpf.research.context;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.crypto.digest.DigestUtil;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.research.support.AuditUsers;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.Set;

/** Privileged original-data import. It creates source/quality records, never an AI claim. */
@Service
@RequiredArgsConstructor
public class AuthorizedMaterialImportService {
    private final DataRawSnapshotMapper snapshotMapper;
    private final DataSourceMapper sourceMapper;
    private final DataQualityIssueMapper qualityMapper;
    private final Snowflake snowflake;

    @Transactional(rollbackFor=Exception.class)
    public Long importOriginal(Long sourceId, String externalId, LocalDateTime publishedAt,
        LocalDateTime availableAt, String rawContent, String authorizationBasis, String reviewReason) {
        DataSource source = sourceMapper.selectById(sourceId);
        if (source == null || !Set.of("ACTIVE","EXPIRING","DEGRADED").contains(java.util.Objects.toString(source.getStatus(), ""))
            || source.getExpiryDate() != null && source.getExpiryDate().isBefore(java.time.LocalDate.now())) {
            throw new ServiceException("来源尚未启用或已到期，请先完成供应商及授权配置");
        }
        LocalDateTime now=LocalDateTime.now();
        if (publishedAt.isAfter(now) || availableAt.isAfter(now) || publishedAt.isAfter(availableAt)) {
            throw new ServiceException("发布时间/可见时间非法，不得导入未来信息");
        }
        DataRawSnapshot snapshot=new DataRawSnapshot();
        snapshot.setPkId(snowflake.nextId()); snapshot.setSnapshotId("RS-"+snapshot.getPkId());
        snapshot.setSourceId(source.getPkId()); snapshot.setExternalId(externalId);
        snapshot.setPublishedAt(publishedAt); snapshot.setAvailableAt(availableAt);
        snapshot.setObservedAt(now); snapshot.setRequestTime(now); snapshot.setCreateTime(now);
        snapshot.setRawContent(rawContent); snapshot.setContentHash(DigestUtil.sha256Hex(rawContent));
        snapshot.setAuthorizationStatus("CONFIRMED"); snapshot.setResponseStatus("SUCCESS");
        snapshot.setParserVersion("manual-authorized-v1"); snapshot.setIdempotencyKey("manual:"+source.getPkId()+":"+snapshot.getContentHash());
        DataRawSnapshot existing=snapshotMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<DataRawSnapshot>()
            .eq(DataRawSnapshot::getIdempotencyKey,snapshot.getIdempotencyKey()));
        if(existing!=null){return existing.getPkId();}
        snapshotMapper.insert(snapshot);
        DataQualityIssue review=new DataQualityIssue(); review.setPkId(snowflake.nextId());
        review.setIssueCode("QR-"+review.getPkId()); review.setSnapshotId(snapshot.getPkId());
        review.setSourceId(source.getPkId()); review.setSubjectType("MATERIAL");review.setSubjectId(snapshot.getPkId());
        review.setDimension("AUTHORIZATION"); review.setQualityStatus("AVAILABLE"); review.setIssueStatus("VERIFIED");
        review.setSeverity("LOW");review.setHandler(String.valueOf(AuditUsers.currentUserOrNull()));
        review.setBasisRef(authorizationBasis);review.setActionTaken(reviewReason);
        review.setFixVersion(snapshot.getContentHash());review.setCreateTime(now);qualityMapper.insert(review);
        return snapshot.getPkId();
    }
}
