package com.quantpf.research.handoff;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.research.fact.FactMaterialAuthority;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class CandidateHandoffStateTest {
    @BeforeAll
    static void metadata() {
        for (Class<?> type : List.of(ResearchCard.class, CandidateHandoff.class, ResearchCounterEvidence.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), type);
        }
    }

    @Test
    void validResearchCreatesPendingHandoffWithoutInventingReceiptAndIsIdempotent() {
        var handoffs = mock(CandidateHandoffMapper.class); var cards = mock(ResearchCardMapper.class);
        var assessments = mock(CandidateAssessmentMapper.class); var claims = mock(ResearchClaimMapper.class);
        var theses = mock(ResearchThesisMapper.class); var counters = mock(ResearchCounterEvidenceMapper.class);
        var events = mock(ApplicationEventPublisher.class); var authority = mock(FactMaterialAuthority.class);
        var card = card(); when(cards.selectOne(any())).thenReturn(card);
        var thesis = new ResearchThesis(); thesis.setPkId(3L); thesis.setStatus("ACTIVE"); thesis.setAsOfTime(LocalDateTime.now());
        when(theses.selectById(3L)).thenReturn(thesis);
        var claim = new ResearchClaim(); claim.setPkId(4L); claim.setThesisId(3L); claim.setVerificationStatus("VERIFIED");
        when(claims.selectBatchIds(any())).thenReturn(List.of(claim));
        var counter = new ResearchCounterEvidence(); counter.setResponseStatus("CHECKED");
        when(counters.selectList(any())).thenReturn(List.of(counter));
        var service = new CandidateHandoffServiceImpl(handoffs, cards, assessments, claims, events, mock(Snowflake.class), theses, counters, authority);
        var saved = service.createHandoff(1L, 2, 5L, "test");
        assertEquals("HANDOFF_PENDING", saved.getStatus()); assertNull(saved.getReceiptAt()); assertEquals(1, saved.getEventPublished());
        verify(events).publishEvent(any(Object.class)); verify(handoffs).insert(any(CandidateHandoff.class));
        when(handoffs.selectOne(any())).thenReturn(saved);
        assertSame(saved, service.createHandoff(1L, 2, 5L, "test"));
        verify(handoffs, times(1)).insert(any(CandidateHandoff.class)); verify(events, times(1)).publishEvent(any(Object.class));
    }

    @Test
    void staleCardVersionIsRejectedAndInvalidatedCardNeverPublishes() {
        var handoffs = mock(CandidateHandoffMapper.class); var cards = mock(ResearchCardMapper.class);
        var events = mock(ApplicationEventPublisher.class);
        var card = card(); card.setResearchStatus("INVALIDATED"); when(cards.selectOne(any())).thenReturn(card);
        var service = new CandidateHandoffServiceImpl(handoffs, cards, mock(CandidateAssessmentMapper.class), mock(ResearchClaimMapper.class),
            events, mock(Snowflake.class), mock(ResearchThesisMapper.class), mock(ResearchCounterEvidenceMapper.class), mock(FactMaterialAuthority.class));
        assertThrows(RuntimeException.class, () -> service.createHandoff(1L, 1, 5L, "test"));
        var saved = service.createHandoff(1L, 2, 5L, "test");
        assertEquals("HANDOFF_INVALIDATED", saved.getStatus()); assertNull(saved.getReceiptAt());
        verifyNoInteractions(events);
    }

    private ResearchCard card() {
        var card = new ResearchCard(); card.setPkId(1L); card.setCardCode("RC-1"); card.setCardVersion(2);
        card.setAssessmentId(5L); card.setThesisId(3L); card.setFactRefs("[4]"); card.setResearchStatus("APPROVED");
        card.setValidUntil(LocalDateTime.now().plusDays(1)); return card;
    }
}
