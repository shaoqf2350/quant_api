package com.quantpf.research.chain;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.research.fact.FactMaterialAuthority;
import com.quantpf.research.support.AuditUsers;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ChainReviewTest {
    @BeforeAll
    static void metadata() {
        for (Class<?> type : List.of(ResearchThesis.class, ResearchClaim.class, ResearchCounterEvidence.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), type);
        }
    }

    @Test
    void checkedCountersAndVerifiedFactsAllowThesisActivationButStaleVersionDoesNot() {
        var theses = mock(ResearchThesisMapper.class); var claims = mock(ResearchClaimMapper.class);
        var counters = mock(ResearchCounterEvidenceMapper.class); var reviews = mock(ResearchReviewMapper.class);
        var authority = mock(FactMaterialAuthority.class);
        var thesis = new ResearchThesis(); thesis.setPkId(1L); thesis.setVersion(2); thesis.setStatus("DRAFT"); thesis.setAsOfTime(LocalDateTime.now());
        var claim = new ResearchClaim(); claim.setVerificationStatus("VERIFIED");
        var counter = new ResearchCounterEvidence(); counter.setResponseStatus("CHECKED");
        when(theses.selectOne(any())).thenReturn(thesis); when(theses.update(any(), any())).thenReturn(1);
        when(claims.selectList(any())).thenReturn(List.of(claim)); when(counters.selectList(any())).thenReturn(List.of(counter));
        var service = new ThesisService(theses, mock(Snowflake.class), claims, counters, reviews, authority);
        try (var stp = mockStatic(StpUtil.class); var users = mockStatic(AuditUsers.class)) {
            users.when(AuditUsers::currentUserOrNull).thenReturn(7L);
            assertThrows(RuntimeException.class, () -> service.activate(1L, 1, "旧版本"));
            verify(theses, never()).update(any(), any());
            service.activate(1L, 2, "人工核对事实与反方依据");
            verify(theses).update(any(), any()); verify(reviews).insert(any(ResearchReview.class));
            verify(authority).assertVerifiedMetadata(claim, thesis.getAsOfTime());
            counter.setResponseStatus("UNCHECKABLE");
            assertThrows(RuntimeException.class, () -> service.activate(1L, 2, "不能绕过反方"));
        }
    }

    @Test
    void counterResponseIsAuditedOnceAndEstablishedCounterInvalidatesResearch() {
        var counters = mock(ResearchCounterEvidenceMapper.class);
        var invalidation = mock(InvalidationPropagationService.class);
        var counter = new ResearchCounterEvidence(); counter.setPkId(1L); counter.setThesisId(2L); counter.setResponseStatus("UNCHECKED");
        when(counters.selectOne(any())).thenReturn(counter); when(counters.update(any(), any())).thenReturn(1);
        var service = new CounterEvidenceService(counters, mock(AgentDebateMessageMapper.class), mock(Snowflake.class), invalidation);
        try (var stp = mockStatic(StpUtil.class); var users = mockStatic(AuditUsers.class)) {
            users.when(AuditUsers::currentUserOrNull).thenReturn(7L);
            service.respond(1L, "UNCHECKED", "COUNTER_ESTABLISHED", "反方事实与原始依据吻合");
            verify(counters).update(any(), any()); verify(invalidation).invalidateCounter(eq(counter), contains("COUNTER_ESTABLISHED"));
            counter.setResponseStatus("COUNTER_ESTABLISHED");
            assertThrows(RuntimeException.class, () -> service.respond(1L, "UNCHECKED", "CHECKED", "不可覆盖既有响应"));
        }
    }
}
