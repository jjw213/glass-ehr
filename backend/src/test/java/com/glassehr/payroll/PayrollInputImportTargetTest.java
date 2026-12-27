package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.employee.RequestActor;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 급여 입력 원장 일괄 업로드(2026-12-27): 출처 FILE·출처 ID 귀속월, 금액·분·일 항목, 행별 오류. 금액은 가짜 값. */
class PayrollInputImportTargetTest {

    private static final String ENTER = "C001";
    private static final RequestActor ACTOR = new RequestActor("pay1", RequestActor.Role.HR, "127.0.0.1", ENTER);
    private static final YearMonth DEC = YearMonth.of(2026, 12);
    private static final String HEADER = "귀속월,사번,항목,값,사유";

    private PayEmpInfoStore empInfo;
    private PayItemStore items;
    private PayrollInputWriter writer;
    private PayrollInputStore store;
    private PayrollInputImportTarget target;
    private final DataImportService svc = new DataImportService(mock(ImportBatchStore.class));

    @BeforeEach
    void setUp() {
        empInfo = mock(PayEmpInfoStore.class);
        items = mock(PayItemStore.class);
        writer = mock(PayrollInputWriter.class);
        store = mock(PayrollInputStore.class);
        target = new PayrollInputImportTarget(empInfo, items, writer, store);
        when(empInfo.empIdByNo(ENTER, "2026001")).thenReturn(Optional.of(1L));
        when(empInfo.empIdByNo(ENTER, "2026002")).thenReturn(Optional.of(2L));
        when(empInfo.empIdByNo(ENTER, "NOPE")).thenReturn(Optional.empty());
        LocalDate jan = LocalDate.of(2026, 1, 1);
        when(items.list(ENTER)).thenReturn(List.of(
                new PayItemStore.Row(1L, "BONUS", "성과급", "PAY", "TAXABLE", null, true, false, false, true, jan, null,
                        "INPUT", null, null, false),
                new PayItemStore.Row(2L, "BASE_PAY", "기본급", "PAY", "TAXABLE", null, true, true, true, true, jan, null,
                        "WAGE", null, null, true),
                new PayItemStore.Row(3L, "OLD_BONUS", "옛 상여", "PAY", "TAXABLE", null, true, false, false, false, jan, null,
                        "INPUT", null, null, false)));
        when(store.findActive(anyString(), anyLong(), any(), any(), anyString(), anyString())).thenReturn(Optional.empty());
        when(writer.putPayItem(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any()))
                .thenReturn(new PayrollInputWriter.Result(PayrollInputWriter.Outcome.INSERTED, 10L));
        when(writer.put(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any()))
                .thenReturn(new PayrollInputWriter.Result(PayrollInputWriter.Outcome.INSERTED, 11L));
        when(writer.putDays(any(), anyLong(), any(), any(), anyLong(), anyLong(), any(), any(), any(), any()))
                .thenReturn(new PayrollInputWriter.Result(PayrollInputWriter.Outcome.INSERTED, 12L));
    }

    private static byte[] csv(String... rows) {
        return ("\uFEFF" + HEADER + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 금액_분_일_항목을_파일_출처로_귀속월_ID_를_붙여_넣는다() {
        byte[] f = csv("2026-12,2026001,BONUS,500000,12월 성과급", "2026-12,2026002,overtime_min,90,",
                "2026-12,2026002,ANNUAL_LEAVE_UNUSED_DAY,1.5,");
        Preview p = svc.preview(target, ENTER, f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        assertThat(p.rows().toString()).doesNotContain("500000");
        svc.confirm(target, ENTER, f, "input.csv", ACTOR);
        verify(writer).putPayItem(ENTER, 1L, DEC, "BONUS", 500_000L, PayrollInputSource.FILE, "202612", "12월 성과급", "pay1");
        verify(writer).put(ENTER, 2L, DEC, PayrollInputItem.OVERTIME_MIN, 90L, PayrollInputSource.FILE, "202612",
                PayrollInputImportTarget.DEFAULT_REASON, "pay1");
        verify(writer).putDays(ENTER, 2L, DEC, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY, 3L, 2L, PayrollInputSource.FILE,
                "202612", PayrollInputImportTarget.DEFAULT_REASON, "pay1");
    }

    @Test
    void 행별_오류() {
        Preview p = svc.preview(target, ENTER, csv(
                "2026/12,2026001,BONUS,1,",          // 귀속월 형식
                "2026-12,NOPE,BONUS,1,",             // 없는 사번
                "2026-12,2026001,BASE_PAY,1,",       // 원장 금액 항목 아님
                "2026-12,2026001,OLD_BONUS,1,",      // 사용 중지
                "2026-12,2026001,HEALTH_SETTLE,1,",  // 정산 금액은 화면에서
                "2026-12,2026001,NIGHT_MIN,-30,",    // 음수
                "2026-12,2026001,NIGHT_MIN,1.5,",    // 분은 정수
                "2026-12,2026002,ANNUAL_LEAVE_UNUSED_DAY,0.3,", // 0.5 단위
                "2026-12,2026002,BONUS,1,",
                "2026-12,2026002,BONUS,2,"));        // 파일 안 중복
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(9);
        assertThat(p.rows().toString()).contains("YYYY-MM", "없는 사번", "원장 금액 급여항목이 아니에요", "정산 금액", "음수",
                "정수", "0.5 단위", "두 번");
        verify(writer, never()).putPayItem(any(), anyLong(), any(), any(), anyLong(), any(), any(), any(), any());
    }

    @Test
    void 이미_올린_값이_있으면_바꾼다고_0이면_지운다고_알리고_되돌리기는_활성_행만_취소한다() {
        var existing = new PayrollInputStore.Row(9L, 1L, "202612", "BONUS", 1L, null, null, "FILE", "202612", "x",
                "ACTIVE", "pay1", null, null, null, null);
        when(store.findActive(ENTER, 1L, DEC, PayrollInputSource.FILE, "202612", "BONUS")).thenReturn(Optional.of(existing));
        when(store.findActive(ENTER, 2L, DEC, PayrollInputSource.FILE, "202612", "BONUS")).thenReturn(Optional.of(existing));
        Preview p = svc.preview(target, ENTER, csv("2026-12,2026001,BONUS,7,", "2026-12,2026002,BONUS,0,"));
        assertThat(p.rows().toString()).contains("새 값으로 바꿔요", "지워요");

        when(store.find(ENTER, 9L)).thenReturn(Optional.of(existing));
        target.undo(ENTER, 9L, "x", ACTOR);
        verify(writer).cancel(ENTER, 9L, PayrollInputImportTarget.UNDO_REASON, "pay1");
        target.undo(ENTER, 0L, "지운 행", ACTOR);
        verify(writer, org.mockito.Mockito.times(1)).cancel(eq(ENTER), anyLong(), any(), any());
    }

    @Test
    void 같은_값을_다시_올린_묶음을_되돌려도_기존_행은_유지한다() {
        var item = new PayrollInputImportTarget.Item(DEC, 1L, "2026001", "BONUS", null, 7L, 1L, "상여");
        when(writer.putPayItem(ENTER, 1L, DEC, "BONUS", 7L, PayrollInputSource.FILE, "202612", "상여", "pay1"))
                .thenReturn(new PayrollInputWriter.Result(PayrollInputWriter.Outcome.INSERTED, 10L),
                        new PayrollInputWriter.Result(PayrollInputWriter.Outcome.UNCHANGED, 10L));
        assertThat(target.apply(ENTER, item, ACTOR).refId()).isEqualTo(10L);
        var repeated = target.apply(ENTER, item, ACTOR);
        assertThat(repeated.refId()).isZero();
        target.undo(ENTER, repeated.refId(), repeated.label(), ACTOR);
        verify(store, never()).find(eq(ENTER), anyLong());
        verify(writer, never()).cancel(any(), anyLong(), any(), any());
    }
}
