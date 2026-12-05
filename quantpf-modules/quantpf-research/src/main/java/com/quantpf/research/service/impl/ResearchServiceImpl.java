package com.quantpf.research.service.impl;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.bo.ResearchTaskBo;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.enums.*;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.domain.vo.*;
import com.quantpf.research.service.IResearchService;
import com.quantpf.research.task.IResearchTaskService;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** Compatibility facade: legacy URLs share the authoritative task lifecycle; no model or fact writes here. */
@Service
@RequiredArgsConstructor
public class ResearchServiceImpl implements IResearchService {
    private final AiResearchDraftMapper draftMapper;
    private final ResearchEventMapper eventMapper;
    private final EventEvidenceMapper evidenceMapper;
    private final DataRawSnapshotMapper snapshotMapper;
    private final DataSourceMapper dataSourceMapper;
    private final IResearchTaskService researchTaskService;
    private final com.quantpf.research.context.ResearchContextProvider contextProvider;

    @Override
    public PageResult<ResearchTaskVo> queryTaskPage(String status, String type, PageQuery page) {
        return researchTaskService.queryTaskPage(status, type, null, page);
    }
    @Override
    public ResearchTaskVo queryTaskById(Long id) { return researchTaskService.queryTaskById(id); }
    @Override
    public Long createTask(ResearchTaskBo bo) { return researchTaskService.createTask(bo); }
    @Override
    public void submitTask(Long id) { researchTaskService.submitTask(id); }

    @Override
    public PageResult<ResearchEventVo> queryEventPage(String status, String subjectType, PageQuery query) {
        Page<ResearchEvent> page = eventMapper.selectPage(query.build(), new LambdaQueryWrapper<ResearchEvent>()
            .eq(StrUtil.isNotBlank(status), ResearchEvent::getStatus, status)
            .eq(StrUtil.isNotBlank(subjectType), ResearchEvent::getSubjectType, subjectType)
            .orderByDesc(ResearchEvent::getCreateTime));
        return PageResult.build(page.getRecords().stream().map(this::eventVo).toList(), page.getTotal());
    }
    @Override
    public ResearchEventVo queryEventById(Long id) {
        ResearchEvent entity = eventMapper.selectById(id);
        return entity == null ? null : eventVo(entity);
    }
    @Override
    public List<AiResearchDraftVo> listDraftByTask(Long id) {
        return draftMapper.selectList(new LambdaQueryWrapper<AiResearchDraft>()
            .eq(AiResearchDraft::getResearchTaskId, id).orderByDesc(AiResearchDraft::getCreateTime))
            .stream().map(entity -> {
                AiResearchDraftVo vo = new AiResearchDraftVo(); BeanUtils.copyProperties(entity, vo);
                vo.setValidationStatusText(AiDraftValidationStatus.descOf(entity.getValidationStatus())); return vo;
            }).toList();
    }
    @Override
    public List<EventEvidenceVo> listEvidenceByEvent(Long id) {
        return evidenceMapper.selectList(new LambdaQueryWrapper<EventEvidence>()
            .eq(EventEvidence::getResearchEventId, id).orderByAsc(EventEvidence::getPkId))
            .stream().map(entity -> {
                EventEvidenceVo vo = new EventEvidenceVo(); BeanUtils.copyProperties(entity, vo);
                vo.setEvidenceTypeText(EvidenceType.descOf(entity.getEvidenceType())); return vo;
            }).toList();
    }
    @Override
    public PageResult<ResearchMaterialVo> queryMaterialPage(String keyword, PageQuery query) {
        return queryMaterialPage(keyword, null, null, query);
    }
    @Override
    public PageResult<ResearchMaterialVo> queryMaterialPage(String keyword, java.time.LocalDateTime start,
        java.time.LocalDateTime end, PageQuery query) {
        if (start != null && end != null && start.isAfter(end)) {
            throw new org.dromara.common.core.exception.ServiceException("开始时间不能晚于结束时间");
        }
        Page<DataRawSnapshot> page = snapshotMapper.selectPage(query.build(), new LambdaQueryWrapper<DataRawSnapshot>()
            .ge(start != null, DataRawSnapshot::getPublishedAt, start)
            .le(end != null, DataRawSnapshot::getPublishedAt, end)
            .and(StrUtil.isNotBlank(keyword), w -> w.like(DataRawSnapshot::getSnapshotId, keyword)
                .or().like(DataRawSnapshot::getExternalId, keyword)
                .or().like(DataRawSnapshot::getRawContent, keyword))
            .orderByDesc(DataRawSnapshot::getObservedAt));
        List<ResearchMaterialVo> rows = page.getRecords().stream().map(entity -> {
            ResearchMaterialVo vo = new ResearchMaterialVo(); BeanUtils.copyProperties(entity, vo);
            vo.setRawContent(null); vo.setRawContentReference(null); return vo;
        }).toList();
        List<Long> ids = rows.stream().map(ResearchMaterialVo::getSourceId).filter(Objects::nonNull).distinct().toList();
        if (!ids.isEmpty()) {
            Map<Long, DataSource> sources = dataSourceMapper.selectBatchIds(ids).stream()
                .collect(Collectors.toMap(DataSource::getPkId, x -> x, (a,b) -> a));
            rows.forEach(row -> { DataSource source = sources.get(row.getSourceId()); if (source != null) {
                row.setSourceCode(source.getSourceCode()); row.setSourceName(source.getSourceName());
            }});
        }
        return PageResult.build(rows, page.getTotal());
    }
    @Override
    public ResearchMaterialVo queryMaterialById(Long id) {
        DataRawSnapshot entity = snapshotMapper.selectById(id);
        if (entity == null) { return null; }
        ResearchMaterialVo vo = new ResearchMaterialVo();
        BeanUtils.copyProperties(entity, vo);
        if (!contextProvider.usable(entity, java.time.LocalDateTime.now())) {
            vo.setRawContent(null);
            vo.setRawContentReference(null);
        } else if (vo.getRawContentReference() != null
            && !vo.getRawContentReference().startsWith("https://")) {
            vo.setRawContentReference(null);
        }
        return vo;
    }
    private ResearchEventVo eventVo(ResearchEvent entity) {
        ResearchEventVo vo = new ResearchEventVo(); BeanUtils.copyProperties(entity, vo);
        vo.setStatusText(ResearchEventStatus.descOf(entity.getStatus()));
        vo.setDirectionText(ResearchDirection.descOf(entity.getDirection())); return vo;
    }
}
