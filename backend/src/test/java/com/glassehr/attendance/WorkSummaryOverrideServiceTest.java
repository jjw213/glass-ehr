package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.WorkSummaryOverrideService.Cell;
import com.glassehr.attendance.WorkSummaryOverrideStore.Entry;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.employee.RequestActor.Role;
import com.glassehr.workperiod.WorkPeriodException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 근무 집계 담당자 수정(#315). 사람·날짜는 모두 가짜 값(2099년). */
class WorkSummaryOverrideServiceTest {

    private static final String C = "C001";
    private static final LocalDate D = LocalDate.of(2099, 3, 2);
    private static final YearMonth MAR = YearMonth.of(2099, 3);

    private final WorkSummaryOverrideStore store = mock(WorkSummaryOverrideStore.class);
    private final DailyWorkSummaryMapper summaries = mock(DailyWorkSummaryMapper.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    private final WorkSummaryOverrideService service =
            new WorkSummaryOverrideService(store, summaries, employees, periods);

    /** 실근로 540 = 소정 480 + 연장 60. */
    private static DailyWorkSummaryRow row(int overtime) {
        return new DailyWorkSummaryRow(1L, D, "WORKDAY", 1L, 480, null, null, null, null, 60, 480 + overtime,
                480 + overtime, 480, 0, overtime, 0, 0, 0, null, null, null, null, null, "T", null, null);
    }

    private static Entry entry(WorkSummaryOverrideItem item, Integer value, Integer calc) {
        return new Entry(1L, 1L, D, item, value, calc, false, "신청 누락", "MANUAL", "hr1",
                LocalDateTime.of(2099, 3, 3, 9, 0));
    }

    @BeforeEach
    void setUp() {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(1L);
        when(e.getEmpNo()).thenReturn("E0001");
        when(employees.findByEnterCdAndEmpId(C, 1L)).thenReturn(Optional.of(e));
        when(employees.findByEnterCdAndEmpNo(C, "E0001")).thenReturn(Optional.of(e));
        when(employees.findByEnterCdAndEmpNo(C, "X9999")).thenReturn(Optional.empty());
        when(summaries.findRange(C, 1L, D, D)).thenReturn(List.of(row(60)));
    }

    @Test
    void 수정_값이_계산값보다_우선하고_인정시간은_고친_분류로_다시_더한다() {
        when(store.active(eq(C), any(), eq(D), eq(D)))
                .thenReturn(List.of(entry(WorkSummaryOverrideItem.OVERTIME, 90, 60)));
        DailyWorkSummaryRow eff = service.effective(C, List.of(row(60))).get(0);
        assertThat(eff.overtimeMinutes()).isEqualTo(90);
        assertThat(eff.workedMinutes()).isEqualTo(540); // 수정하지 않은 항목은 계산값
        assertThat(eff.recognizedMinutes()).isEqualTo(570);
    }

    @Test
    void 수정이_없으면_계산값을_그대로_쓴다() {
        List<DailyWorkSummaryRow> rows = List.of(row(60));
        assertThat(service.effective(C, rows)).isSameAs(rows);
    }

    @Test
    void 다시_계산해도_수정_값은_남고_계산값이_달라졌으면_계산값_변경됨을_표시한다() {
        Map<WorkSummaryOverrideItem, Entry> m = Map.of(WorkSummaryOverrideItem.OVERTIME,
                entry(WorkSummaryOverrideItem.OVERTIME, 90, 60));
        Cell same = WorkSummaryOverrideService.cells(row(60), m).get(WorkSummaryOverrideItem.OVERTIME.ordinal());
        assertThat(same.valueMinutes()).isEqualTo(90);
        assertThat(same.calcChanged()).isFalse();
        // 다시 계산으로 연장 계산값이 60 → 120 으로 바뀌어도 수정 값 90 이 유효 값이다.
        Cell changed = WorkSummaryOverrideService.cells(row(120), m).get(WorkSummaryOverrideItem.OVERTIME.ordinal());
        assertThat(changed.calcMinutes()).isEqualTo(120);
        assertThat(changed.effectiveMinutes()).isEqualTo(90);
        assertThat(changed.calcChanged()).isTrue();
        assertThat(WorkSummaryOverrideService.apply(row(120), m).overtimeMinutes()).isEqualTo(90);
    }

    @Test
    void 수기_수정은_계산값과_사유를_함께_기록한다() {
        Cell c = service.set(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, 90, " 신청 누락 ", "MANUAL", "hr1");
        verify(periods).requireOpen(C, WorkPeriodKind.ATTENDANCE_MONTH, MAR);
        verify(store).insert(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, 90, 60, false, "신청 누락", "MANUAL", "hr1");
        assertThat(c.effectiveMinutes()).isEqualTo(90);
    }

    @Test
    void 사유_없거나_값이_범위_밖이거나_집계가_없으면_400() {
        assertThatThrownBy(() -> service.set(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, 90, " ", "MANUAL", "hr1"))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> service.set(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, 1441, "x", "MANUAL", "hr1"))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        assertThatThrownBy(() -> service.set(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, -1, "x", "MANUAL", "hr1"))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        LocalDate other = D.plusDays(1);
        when(summaries.findRange(C, 1L, other, other)).thenReturn(List.of());
        assertThatThrownBy(() -> service.set(C, 1L, other, WorkSummaryOverrideItem.OVERTIME, 1, "x", "MANUAL", "h"))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
        verify(store, never()).insert(any(), anyLong(), any(), any(), any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void 다른_법인_사원은_404() {
        assertThatThrownBy(() -> service.set(C, 2L, D, WorkSummaryOverrideItem.OVERTIME, 90, "x", "MANUAL", "hr1"))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
        assertThatThrownBy(() -> service.history(C, 2L, D))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void 마감된_근태_월은_수정도_취소도_거부한다() {
        doThrow(new WorkPeriodException(HttpStatus.CONFLICT, "마감"))
                .when(periods).requireOpen(C, WorkPeriodKind.ATTENDANCE_MONTH, MAR);
        assertThatThrownBy(() -> service.set(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, 90, "x", "MANUAL", "hr1"))
                .isInstanceOf(WorkPeriodException.class);
        assertThatThrownBy(() -> service.cancel(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, "x", "hr1"))
                .isInstanceOf(WorkPeriodException.class);
        verify(store, never()).insert(any(), anyLong(), any(), any(), any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void 수정_취소는_사유와_함께_기록하고_되돌릴_값이_없으면_409() {
        when(store.active(C, List.of(1L), D, D)).thenReturn(List.of(entry(WorkSummaryOverrideItem.OVERTIME, 90, 60)));
        Cell c = service.cancel(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, "원복", "hr1");
        verify(store).insert(eq(C), eq(1L), eq(D), eq(WorkSummaryOverrideItem.OVERTIME), isNull(), eq(60), eq(true),
                eq("원복"), eq("MANUAL"), eq("hr1"));
        assertThat(c.valueMinutes()).isNull();
        assertThat(c.effectiveMinutes()).isEqualTo(60);
        assertThatThrownBy(() -> service.cancel(C, 1L, D, WorkSummaryOverrideItem.NIGHT, "원복", "hr1"))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.CONFLICT);
        assertThatThrownBy(() -> service.cancel(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, "", "hr1"))
                .isInstanceOf(AttendanceException.class).extracting("status").isEqualTo(HttpStatus.BAD_REQUEST);
    }

    // ---------------------------------------------------------------- 엑셀 가져오기

    private final ImportBatchStore batches = mock(ImportBatchStore.class);
    private final DataImportService imports = new DataImportService(batches);
    private final WorkSummaryOverrideImportTarget target = new WorkSummaryOverrideImportTarget(service, employees);
    private static final RequestActor HR = new RequestActor("hr1", Role.HR, "127.0.0.1", C);

    private static byte[] csv(String... rows) {
        return ("사번,근무일,항목,값(분),사유\n" + String.join("\n", rows) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 엑셀_미리보기는_법인_밖_사번_마감_월_형식_오류_중복을_행별로_거부한다() {
        LocalDate apr = LocalDate.of(2099, 4, 1);
        when(periods.isLocked(C, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2099, 4))).thenReturn(true);
        DataImportService.Preview p = imports.preview(target, C, csv(
                "E0001,2099-03-02,연장,90,신청 누락",
                "X9999,2099-03-02,연장,90,다른 법인",
                "E0001," + apr + ",야간,10,마감 월",
                "E0001,2099-03-02,모름,abc,",
                "E0001,2099-03-02,OVERTIME,30,중복"));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.errorRows()).isEqualTo(4);
        assertThat(p.rows().get(0).errors()).isEmpty();
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("없는 사번"));
        assertThat(p.rows().get(2).errors()).anyMatch(s -> s.contains("마감"));
        assertThat(p.rows().get(3).errors()).anyMatch(s -> s.contains("모르는 항목"));
        assertThat(p.rows().get(3).errors()).anyMatch(s -> s.contains("사유"));
        assertThat(p.rows().get(4).errors()).anyMatch(s -> s.contains("두 번"));
        assertThatThrownBy(() -> imports.confirm(target, C, csv("X9999,2099-03-02,연장,90,x"), "a.csv", HR))
                .isInstanceOf(DataImportService.NotConfirmableException.class);
        verify(store, never()).insert(any(), anyLong(), any(), any(), any(), any(), anyBoolean(), any(), any(), any());
    }

    @Test
    void 엑셀_확정은_출처_EXCEL_수정_기록을_남긴다() {
        DataImportService.Confirmed r = imports.confirm(target, C, csv("E0001,2099-03-02,연장,90,신청 누락"),
                "a.csv", HR);
        assertThat(r.created()).isEqualTo(1);
        verify(store).insert(C, 1L, D, WorkSummaryOverrideItem.OVERTIME, 90, 60, false, "신청 누락", "EXCEL", "hr1");
    }
}
