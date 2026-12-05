package com.quantpf.research.chain;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.enums.HandoffStatus;
import com.quantpf.domain.event.FactRevisedEvent;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.research.notify.ResearchNotifyService;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class InvalidationStateTest {
    @BeforeAll
    static void metadata() {
        for (Class<?> type : List.of(ResearchCard.class, CandidateHandoff.class, ResearchThesis.class, ResearchPrediction.class)) {
            TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), "test"), type);
        }
    }

    @Test
    void approvedCardAndPreviouslyHandedOffRecordBecomeMachineInvalidatedPreservingReceipt() {
        var claims = mock(ResearchClaimMapper.class); var theses = mock(ResearchThesisMapper.class);
        var predictions = mock(ResearchPredictionMapper.class); var cards = mock(ResearchCardMapper.class);
        var handoffs = mock(CandidateHandoffMapper.class); var notify = mock(ResearchNotifyService.class);
        var claim = new ResearchClaim(); claim.setPkId(1L); claim.setThesisId(2L); when(claims.selectById(1L)).thenReturn(claim);
        var card = new ResearchCard(); card.setPkId(3L); card.setCardVersion(1); card.setResearchStatus("APPROVED"); card.setFactRefs("[1]");
        when(cards.selectList(any())).thenReturn(List.of(card));
        var handoff = new CandidateHandoff(); handoff.setPkId(4L); handoff.setCardId(3L); handoff.setStatus("HANDED_OFF");
        var receipt = LocalDateTime.of(2026, 1, 1, 10, 0); handoff.setReceiptAt(receipt); handoff.setEventPublished(1);
        when(handoffs.selectList(any())).thenReturn(List.of(handoff));
        var service = new InvalidationPropagationService(claims, theses, predictions, cards, handoffs, notify);
        service.onFactRevised(new FactRevisedEvent(1L, "CL-1", "原事实冲突"));
        @SuppressWarnings("unchecked") ArgumentCaptor<LambdaUpdateWrapper<ResearchCard>> cardUpdates = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(cards, atLeastOnce()).update(isNull(), cardUpdates.capture());
        var update = cardUpdates.getValue(); update.getSqlSet();
        assertTrue(update.getParamNameValuePairs().containsValue("INVALIDATED"));
        @SuppressWarnings("unchecked") ArgumentCaptor<LambdaUpdateWrapper<CandidateHandoff>> handoffUpdates = ArgumentCaptor.forClass(LambdaUpdateWrapper.class);
        verify(handoffs, atLeastOnce()).update(isNull(), handoffUpdates.capture());
        handoffUpdates.getValue().getSqlSet();
        assertTrue(handoffUpdates.getValue().getParamNameValuePairs().containsValue("HANDOFF_INVALIDATED"));
        assertFalse(handoffUpdates.getValue().getSqlSet().contains("receipt_at"));
        assertEquals(receipt, handoff.getReceiptAt()); assertEquals(1, handoff.getEventPublished());
        assertTrue(HandoffStatus.HANDED_OFF.canTransitionTo(HandoffStatus.HANDOFF_INVALIDATED));
    }

    @Test
    void stateWriteFailureIsNotSwallowed() {
        var claims = mock(ResearchClaimMapper.class); var theses = mock(ResearchThesisMapper.class);
        var claim = new ResearchClaim(); claim.setPkId(1L); claim.setThesisId(2L); when(claims.selectById(1L)).thenReturn(claim);
        when(theses.update(any(), any())).thenThrow(new IllegalStateException("database unavailable"));
        var service = new InvalidationPropagationService(claims, theses, mock(ResearchPredictionMapper.class), mock(ResearchCardMapper.class),
            mock(CandidateHandoffMapper.class), mock(ResearchNotifyService.class));
        assertThrows(IllegalStateException.class, () -> service.onFactRevised(new FactRevisedEvent(1L, "CL-1", "失效")));
    }
}
