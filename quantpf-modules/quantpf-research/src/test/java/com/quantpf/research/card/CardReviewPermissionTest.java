package com.quantpf.research.card;

import cn.dev33.satoken.stp.StpUtil;
import cn.hutool.core.lang.Snowflake;
import com.baomidou.lock.LockTemplate;
import com.quantpf.domain.bo.ReviewCommandBo;
import com.quantpf.domain.enums.ReviewAction;
import com.quantpf.domain.persistence.mapper.ResearchCardMapper;
import com.quantpf.domain.persistence.mapper.ResearchReviewMapper;
import com.quantpf.research.handoff.ICandidateHandoffService;
import com.quantpf.research.notify.ResearchNotifyService;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CardReviewPermissionTest {

    @ParameterizedTest
    @CsvSource({
        "CONFIRM,confirm", "REJECT,reject", "DEFER,defer", "REQUEST_MORE,defer", "OVERRIDE,override", "EXPIRE,reject"
    })
    void eachActionChecksItsExactExistingPermission(String action, String suffix) {
        var service = service(mock(LockTemplate.class), mock(ResearchCardMapper.class));
        try (var stp = mockStatic(StpUtil.class)) {
            service.checkReviewPermission(" " + action.toLowerCase(Locale.ROOT) + " ");
            stp.verify(() -> StpUtil.checkPermission("quant:research:card:" + suffix));
            stp.verifyNoMoreInteractions();
        }
    }

    @Test
    void authorizationFailureStopsReviewBeforeLockOrDatabase() {
        var lock = mock(LockTemplate.class);
        var mapper = mock(ResearchCardMapper.class);
        var service = service(lock, mapper);
        var bo = new ReviewCommandBo();
        bo.setReviewAction(ReviewAction.OVERRIDE.name());
        var denied = new ServiceException("没有覆盖权限");
        try (var stp = mockStatic(StpUtil.class)) {
            stp.when(() -> StpUtil.checkPermission("quant:research:card:override")).thenThrow(denied);
            assertSame(denied, assertThrows(ServiceException.class, () -> service.review(1L, bo)));
            stp.verify(() -> StpUtil.checkPermission("quant:research:card:override"));
            stp.verifyNoMoreInteractions();
            verifyNoInteractions(lock, mapper);
        }
    }

    @Test
    void unknownActionCannotFallBackToAnyPermission() {
        var lock = mock(LockTemplate.class);
        var mapper = mock(ResearchCardMapper.class);
        var service = service(lock, mapper);
        try (var stp = mockStatic(StpUtil.class)) {
            assertThrows(ServiceException.class, () -> service.checkReviewPermission("DELETE"));
            assertThrows(ServiceException.class, () -> service.checkReviewPermission(null));
            stp.verifyNoInteractions();
            verifyNoInteractions(lock, mapper);
        }
    }

    private CardReviewService service(LockTemplate lock, ResearchCardMapper mapper) {
        return new CardReviewService(mapper, mock(ResearchReviewMapper.class), mock(ICandidateHandoffService.class),
            mock(ResearchNotifyService.class), lock, mock(Snowflake.class), mock(PlatformTransactionManager.class));
    }
}
