package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.payroll.PayrollInputStore.Row;
import com.glassehr.payroll.PayrollInputWriter.Outcome;
import com.glassehr.payroll.PayrollInputWriter.Result;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodStore;
import java.time.YearMonth;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class PayrollInputWriterTest {

    private static final String ENTER = "E01";
    private static final YearMonth NOV = YearMonth.of(2026, 11);
    private static final WorkPeriodKind PAY = WorkPeriodKind.PAYROLL_MONTH;
    private static final PayrollInputItem OT = PayrollInputItem.OVERTIME_MIN;
    private static final PayrollInputSource ATT = PayrollInputSource.ATTENDANCE;

    private PayrollInputStore store;
    private WorkPeriodGuard guard;
    private WorkPeriodStore periodStore;
    private PayrollInputWriter writer;
    private PayItemService payItems;
    private PayRunStore payRuns;

    private static Row row(long id, long minutes, String source, String ref, String reason) {
        return new Row(id, 1L, "202611", "OVERTIME_MIN", null, minutes, "MINUTE", source, ref, reason, "ACTIVE", "hr1",
                null, null, null, null);
    }

    @BeforeEach
    void setUp() {
        store = mock(PayrollInputStore.class);
        guard = mock(WorkPeriodGuard.class);
        periodStore = mock(WorkPeriodStore.class);
        payItems = mock(PayItemService.class);
        payRuns = mock(PayRunStore.class);
        writer = new PayrollInputWriter(store, guard, periodStore, payItems, payRuns);
        when(periodStore.lockStage(eq(ENTER), eq(PAY), any(), anyString())).thenReturn("INPUT");
        when(store.findActive(any(), anyLong(), any(), any(), any(), any())).thenReturn(Optional.empty());
    }

    @Test
    void 급여항목_금액은_귀속월에_쓰는_항목을_잠가_확인한_뒤_금액_행으로_넣는다() {
        when(store.insertAmount(ENTER, 1L, NOV, "MEAL", 100000, PayrollInputSource.MANUAL, "202611", "식대", "hr1"))
                .thenReturn(30L);
        Result r = writer.putPayItem(ENTER, 1L, NOV, "MEAL", 100000, PayrollInputSource.MANUAL, "202611", "식대", "hr1");
        assertThat(r).isEqualTo(new Result(Outcome.INSERTED, 30L));
        verify(payItems).lockForLedger(ENTER, "MEAL", NOV);
        verify(store).findActive(ENTER, 1L, NOV, PayrollInputSource.MANUAL, "202611", "MEAL");
    }

    @Test
    void 승인_후_취소_정산은_신청서_출처로_음수_줄을_넣고_양수나_근거_없음은_거부한다() {
        // #298: 마감된 달의 신청서 줄은 다음 열린 달에 반대 금액으로 정산한다(일반 put 은 음수를 MANUAL 에서만 받음).
        when(store.insertAmount(ENTER, 1L, NOV, "SCHOOL_AID", -300000, PayrollInputSource.REQUEST, "FORM:9:CANCEL",
                "정산", "hr1")).thenReturn(31L);
        when(payItems.lockForSettlement(ENTER, "SCHOOL_AID", NOV)).thenReturn(settlementItem("INPUT"));
        Result r = writer.settlePayItem(ENTER, 1L, NOV, "SCHOOL_AID", -300000, PayrollInputSource.REQUEST,
                "FORM:9:CANCEL", "정산", "hr1");
        assertThat(r).isEqualTo(new Result(Outcome.INSERTED, 31L));
        verify(guard).requireOpen(ENTER, PAY, NOV);
        verify(payItems).lockForSettlement(ENTER, "SCHOOL_AID", NOV);
        verify(payItems, never()).lockForLedger(any(), any(), any());
        assertThatThrownBy(() -> writer.settlePayItem(ENTER, 1L, NOV, "SCHOOL_AID", 1000, PayrollInputSource.REQUEST,
                "FORM:9:CANCEL", "정산", "hr1")).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> writer.settlePayItem(ENTER, 1L, NOV, "SCHOOL_AID", -1000, PayrollInputSource.REQUEST,
                "FORM:9:CANCEL", " ", "hr1")).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> writer.putPayItem(ENTER, 1L, NOV, "SCHOOL_AID", -1000, PayrollInputSource.REQUEST,
                "FORM:9", null, "hr1")).isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 급여항목_관리에_없는_코드는_원장에_넣지_않는다() {
        when(payItems.lockForLedger(ENTER, "NO_SUCH", NOV)).thenThrow(PayrollInputException.badRequest("없음"));
        assertThatThrownBy(() -> writer.putPayItem(ENTER, 1L, NOV, "NO_SUCH", 1000, PayrollInputSource.MANUAL,
                "202611", "x", "hr1")).isInstanceOf(PayrollInputException.class);
        verify(store, never()).insertAmount(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 처음_넣으면_출처와_근거를_담아_한_행을_넣는다() {
        when(store.insert(ENTER, 1L, NOV, OT, 120, ATT, "202611", "근태 월 마감 202611", "hr1")).thenReturn(10L);
        Result r = writer.put(ENTER, 1L, NOV, OT, 120, ATT, " 202611 ", "근태 월 마감 202611", "hr1");
        assertThat(r).isEqualTo(new Result(Outcome.INSERTED, 10L));
        verify(guard).requireOpen(ENTER, PAY, NOV);
    }

    @Test
    void 같은_출처를_같은_값으로_다시_넣으면_중복_적재하지_않는다() {
        when(store.findActive(ENTER, 1L, NOV, ATT, "202611", "OVERTIME_MIN"))
                .thenReturn(Optional.of(row(10L, 120, "ATTENDANCE", "202611", "근태 월 마감 202611")));
        Result r = writer.put(ENTER, 1L, NOV, OT, 120, ATT, "202611", "근태 월 마감 202611", "hr1");
        assertThat(r).isEqualTo(new Result(Outcome.UNCHANGED, 10L));
        verify(store, never()).insert(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
        verify(store, never()).cancel(any(), anyLong(), any(), any());
    }

    @Test
    void 같은_출처를_다른_값으로_다시_넣으면_앞_행을_취소하고_새_행을_넣는다() {
        when(store.findActive(ENTER, 1L, NOV, ATT, "202611", "OVERTIME_MIN"))
                .thenReturn(Optional.of(row(10L, 120, "ATTENDANCE", "202611", "근태 월 마감 202611")));
        when(store.insert(ENTER, 1L, NOV, OT, 180, ATT, "202611", "근태 월 마감 202611", "hr1")).thenReturn(11L);
        Result r = writer.put(ENTER, 1L, NOV, OT, 180, ATT, "202611", "근태 월 마감 202611", "hr1");
        assertThat(r).isEqualTo(new Result(Outcome.REPLACED, 11L));
        verify(store).cancel(ENTER, 10L, "hr1", PayrollInputWriter.REPLACED);
    }

    @Test
    void 값이_0이면_앞_행만_취소하고_없으면_아무것도_하지_않는다() {
        assertThat(writer.put(ENTER, 1L, NOV, OT, 0, ATT, "202611", null, "hr1"))
                .isEqualTo(new Result(Outcome.NOTHING, null));
        when(store.findActive(ENTER, 1L, NOV, ATT, "202611", "OVERTIME_MIN"))
                .thenReturn(Optional.of(row(10L, 120, "ATTENDANCE", "202611", null)));
        assertThat(writer.put(ENTER, 1L, NOV, OT, 0, ATT, "202611", null, "hr1"))
                .isEqualTo(new Result(Outcome.CANCELLED, 10L));
        verify(store).cancel(ENTER, 10L, "hr1", PayrollInputWriter.REPLACED);
        verify(store, never()).insert(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 마감된_귀속월에는_넣지도_바꾸지도_못하고_409() {
        doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "2026-11 급여 월이 마감되어 바꿀 수 없어요"))
                .when(guard).requireOpen(ENTER, PAY, NOV);
        when(store.findActive(ENTER, 1L, NOV, ATT, "202611", "OVERTIME_MIN"))
                .thenReturn(Optional.of(row(10L, 120, "ATTENDANCE", "202611", null)));
        assertThatThrownBy(() -> writer.put(ENTER, 1L, NOV, OT, 180, ATT, "202611", null, "hr1"))
                .isInstanceOfSatisfying(WorkPeriodException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).cancel(any(), anyLong(), any(), any());
        verify(store, never()).insert(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 마감된_귀속월_행은_취소도_409() {
        when(store.find(ENTER, 10L)).thenReturn(Optional.of(row(10L, 120, "MANUAL", "202611", "수기")));
        doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "마감")).when(guard).requireOpen(ENTER, PAY, NOV);
        assertThatThrownBy(() -> writer.cancel(ENTER, 10L, "잘못 넣음", "hr1"))
                .isInstanceOf(WorkPeriodException.class);
        verify(store, never()).cancel(any(), anyLong(), any(), any());
    }

    @Test
    void 취소는_사유가_필요하고_다른_법인_행이면_404() {
        assertThatThrownBy(() -> writer.cancel(ENTER, 10L, " ", "hr1"))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        when(store.find(ENTER, 99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> writer.cancel(ENTER, 99L, "잘못 넣음", "hr1"))
                .isInstanceOfSatisfying(PayrollInputException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 열린_월의_행을_취소하면_누가_왜_취소했는지_남긴다() {
        Row r = row(10L, 120, "MANUAL", "202611", "수기");
        when(store.find(ENTER, 10L)).thenReturn(Optional.of(r));
        when(store.cancel(ENTER, 10L, "hr1", "잘못 넣음")).thenReturn(1);
        writer.cancel(ENTER, 10L, " 잘못 넣음 ", "hr1");
        verify(guard).requireOpen(ENTER, PAY, NOV);
        verify(store).cancel(ENTER, 10L, "hr1", "잘못 넣음");
    }

    @Test
    void 수기_파일은_근거가_필요하고_음수는_수기에서만() {
        assertThatThrownBy(() -> writer.put(ENTER, 1L, NOV, OT, 60, PayrollInputSource.MANUAL, "202611", " ", "hr1"))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> writer.put(ENTER, 1L, NOV, OT, -60, ATT, "202611", "근태", "hr1"))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> writer.put(ENTER, 1L, NOV, OT, 60, ATT, " ", "근태", "hr1"))
                .isInstanceOf(PayrollInputException.class);
        verify(guard, never()).requireOpen(any(), any(), any());
    }

    @Test
    void 계산까지_한_월의_원장이_바뀌면_입력_단계로_되돌리고_이력을_남긴다() {
        when(periodStore.lockStage(eq(ENTER), eq(PAY), eq(NOV), anyString())).thenReturn("CALCULATED");
        when(store.insert(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any())).thenReturn(10L);
        writer.put(ENTER, 1L, NOV, OT, 60, ATT, "202611", "근태", "hr1");
        verify(periodStore).changeStage(ENTER, PAY, NOV, "REVERT", "CALCULATED", "INPUT",
                PayrollInputWriter.INVALIDATED, "hr1", null);
        // 정기 차수 단계도 함께 INPUT 으로(#416, 설계 3.3 D4)
        verify(payRuns).syncRegularStage(ENTER, NOV, "INPUT", "hr1");
    }

    private PayItemStore.Row settlementItem(String method) {
        return new PayItemStore.Row(1, "SCHOOL_AID", "학자금", "PAY", "TAXABLE", null, false, false,
                false, false, NOV.atDay(1), null, method, null, null, false);
    }

    @Test
    void 정산월_버전이_원장_금액을_쓰지_않으면_환수를_거부한다() {
        for (String method : new String[] {"FIXED", "WAGE"}) {
            when(payItems.lockForSettlement(ENTER, "SCHOOL_AID", NOV)).thenReturn(settlementItem(method));
            assertThatThrownBy(() -> writer.settlePayItem(ENTER, 1L, NOV, "SCHOOL_AID", -300000,
                    PayrollInputSource.REQUEST, "FORM:9:CANCEL", "정산", "hr1"))
                    .isInstanceOf(PayrollInputException.class).hasMessageContaining("INPUT");
        }
        org.mockito.Mockito.verifyNoInteractions(store);
    }
}
