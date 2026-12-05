package com.quantpf.research.fact;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.research.support.AuditUsers;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import cn.hutool.core.lang.Snowflake;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FactMaterialAuthorityTest {
    @BeforeAll
    static void metadata() {
        for (Class<?> type : List.of(DataRawSnapshot.class, DataQualityIssue.class, ResearchClaim.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), type);
        }
    }

    @Test
    void aiMetadataIsReplacedByAuthoritativeSnapshotAndGovernance() {
        var snapshots = mock(DataRawSnapshotMapper.class);
        var sources = mock(DataSourceMapper.class);
        var quality = mock(DataQualityIssueMapper.class);
        var material = material();
        when(snapshots.selectById(1L)).thenReturn(material);
        var source = new DataSource(); source.setPkId(10L); source.setStatus("ACTIVE");
        when(sources.selectById(10L)).thenReturn(source);
        var positiveQuality = new DataQualityIssue(); positiveQuality.setQualityStatus("AVAILABLE"); positiveQuality.setIssueStatus("VERIFIED");
        when(quality.selectList(any())).thenReturn(List.of(positiveQuality));
        var authority = new FactMaterialAuthority(snapshots, sources, quality);
        var claimMapper = mock(ResearchClaimMapper.class);
        var links = mock(ResearchEvidenceLinkMapper.class);
        var service = new ClaimService(claimMapper, links, mock(ApplicationEventPublisher.class), authority,
            mock(ResearchTaskMapper.class), mock(ResearchReviewMapper.class), mock(Snowflake.class));
        var task = new ResearchTask(); task.setPkId(100L); task.setMaterialIds("1"); task.setAsOfTime(LocalDateTime.of(2026, 1, 2, 0, 0));
        var draft = new AiResearchDraft(); draft.setPkId(200L);
        draft.setFactCandidates("[{\"statement\":\"事实\",\"materialId\":1,\"quote\":\"权威原文\","
            + "\"publishedAt\":\"2099-01-01\",\"availableAt\":\"2099-01-01\",\"qualityStatus\":\"UNAUTHORIZED\","
            + "\"authorizationStatus\":\"DENIED\",\"conflictStatus\":\"MODEL_FAKE\"}]");
        try (var audit = mockStatic(AuditUsers.class)) {
            audit.when(AuditUsers::currentUserOrNull).thenReturn(7L);
            service.createFromValidatedDraft(task, draft, 300L);
        }
        @SuppressWarnings("unchecked") ArgumentCaptor<java.util.Collection<ResearchClaim>> captured = ArgumentCaptor.forClass(java.util.Collection.class);
        verify(claimMapper).insertBatch(captured.capture());
        var claim = captured.getValue().iterator().next();
        assertEquals(material.getContentHash(), claim.getMaterialVersion());
        assertEquals(material.getPublishedAt(), claim.getPublishedAt());
        assertEquals(material.getAvailableAt(), claim.getAvailableAt());
        assertEquals("CONFIRMED", claim.getAuthorizationStatus());
        assertEquals("AVAILABLE", claim.getQualityStatus());
        assertNull(claim.getConflictStatus());
        assertEquals("PENDING_VERIFICATION", claim.getVerificationStatus());
        assertNull(claim.getVerifierId());
    }

    @Test
    void absentQualityEvidenceDoesNotBecomeAvailable() {
        var snapshots = mock(DataRawSnapshotMapper.class);
        var sources = mock(DataSourceMapper.class);
        var quality = mock(DataQualityIssueMapper.class);
        when(quality.selectList(any())).thenReturn(List.of());
        var claim = new ResearchClaim();
        new FactMaterialAuthority(snapshots, sources, quality).populate(claim, material());
        assertNull(claim.getQualityStatus());
        assertNull(claim.getConflictStatus());
    }

    @Test
    void wrongFrozenVersionAndUnauthorizedSourceCannotGenerateClaim() {
        var snapshots = mock(DataRawSnapshotMapper.class);
        var sources = mock(DataSourceMapper.class);
        var quality = mock(DataQualityIssueMapper.class);
        when(snapshots.selectById(1L)).thenReturn(material());
        var authority = new FactMaterialAuthority(snapshots, sources, quality);
        var task = new ResearchTask(); task.setMaterialIds("1"); task.setAsOfTime(LocalDateTime.of(2026, 1, 2, 0, 0));
        assertThrows(RuntimeException.class, () -> authority.resolve(task, Map.of("materialId", 1L, "contentHash", "fake")));
        assertThrows(RuntimeException.class, () -> authority.resolve(task, Map.of("materialId", 1L)));
    }

    private DataRawSnapshot material() {
        var value = new DataRawSnapshot(); value.setPkId(1L); value.setSourceId(10L);
        value.setRawContent("权威原文"); value.setContentHash(cn.hutool.crypto.digest.DigestUtil.sha256Hex(value.getRawContent()));
        value.setPublishedAt(LocalDateTime.of(2026, 1, 1, 10, 0)); value.setAvailableAt(LocalDateTime.of(2026, 1, 1, 11, 0));
        value.setAuthorizationStatus("CONFIRMED");
        return value;
    }
}
