package com.glassehr.workperiod;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.http.HttpStatus;

/** 단계 진행 직전 모듈 작업(#39 근태 월 마감 확정)이 이력보다 먼저 돌고, 실패하면 단계가 바뀌지 않는다. */
class PeriodAdvanceListenerTest {

    private static final String ENTER = "E01";
    private static final YearMonth MONTH = YearMonth.of(2026, 11);
    private static final WorkPeriodKind ATT = WorkPeriodKind.ATTENDANCE_MONTH;

    private WorkPeriodStore store;
    private PeriodAdvanceListener listener;
    private WorkPeriodService service;

    @BeforeEach
    void setUp() {
        store = mock(WorkPeriodStore.class);
        listener = mock(PeriodAdvanceListener.class);
        service = new WorkPeriodService(store, List.of(listener));
        when(store.lockStage(any(), any(), any(), anyString())).thenReturn("REVIEW");
    }

    @Test
    void 진행_전에_리스너를_부르고_그_뒤에_단계를_바꾼다() {
        service.advance(ENTER, ATT, MONTH, "REVIEW", "hr1", 9L);
        InOrder order = inOrder(listener, store);
        order.verify(listener).beforeAdvance(ENTER, ATT, MONTH, "REVIEW", "CLOSED", "hr1", 9L);
        order.verify(store).changeStage(ENTER, ATT, MONTH, "ADVANCE", "REVIEW", "CLOSED", null, "hr1", 9L);
    }

    @Test
    void 리스너가_거부하면_단계를_바꾸지_않는다() {
        org.mockito.Mockito.doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "점검 항목"))
                .when(listener).beforeAdvance(any(), any(), any(), any(), any(), any(), any());
        assertThatThrownBy(() -> service.advance(ENTER, ATT, MONTH, "REVIEW", "hr1", 9L))
                .isInstanceOf(WorkPeriodException.class);
        verify(store, never()).changeStage(any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void 현재_단계가_다르면_리스너를_부르지_않는다() {
        assertThatThrownBy(() -> service.advance(ENTER, ATT, MONTH, "OPEN", "hr1", 9L))
                .isInstanceOf(WorkPeriodException.class);
        verify(listener, never()).beforeAdvance(any(), any(), any(), any(), any(), any(), any());
    }
}
