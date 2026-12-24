package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.ExternalAttendanceReconService.Cause;
import com.glassehr.attendance.ExternalAttendanceReconService.Diff;
import com.glassehr.attendance.ExternalAttendanceReconService.External;
import com.glassehr.attendance.ExternalAttendanceReconService.Glass;
import com.glassehr.attendance.ExternalAttendanceReconService.Item;
import com.glassehr.attendance.ExternalAttendanceReconService.Recon;
import com.glassehr.attendance.ExternalAttendanceStore.EmpDate;
import com.glassehr.attendance.ExternalAttendanceStore.ReconRow;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 외부 근태 가져오기 3(#358) 근무 집계 대조표. 사원·값은 모두 가짜다. */
class ExternalAttendanceReconServiceTest {

    private static final String ENTER = "TEST";
    private static final long BATCH = 7L;
    private static final LocalDate D1 = LocalDate.of(2026, 11, 2);
    private static final LocalDate D2 = LocalDate.of(2026, 11, 3);
    private static final LocalDate D3 = LocalDate.of(2026, 11, 4);

    private ExternalAttendanceStore store;
    private DailyWorkSummaryMapper summaries;
    private ExternalAttendanceReconService service;

    @BeforeEach
    void setUp() {
        store = mock(ExternalAttendanceStore.class);
        summaries = mock(DailyWorkSummaryMapper.class);
        WorkSummaryOverrideService overrides = mock(WorkSummaryOverrideService.class);
        WorkPolicyService policies = mock(WorkPolicyService.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        when(store.batchStatus(ENTER, BATCH)).thenReturn(Optional.of("APPLIED"));
        when(store.laterBatches(ENTER, BATCH)).thenReturn(Map.of());
        when(overrides.active(anyString(), anyList())).thenReturn(Map.of());
        when(policies.resolved(ENTER)).thenReturn(WorkPolicyService.Resolved.NONE);
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(1L);
        when(e.getEmpNo()).thenReturn("T0001");
        when(e.getName()).thenReturn("가짜사원");
        when(employees.findByEnterCdAndEmpIdIn(eq(ENTER), any())).thenReturn(List.of(e));
        service = new ExternalAttendanceReconService(store, summaries, overrides, policies, employees);
    }

    @Test
    void 일부_날만_다른_파일이면_그_날_그_항목만_보여준다() {
        when(store.reconRows(ENTER, BATCH)).thenReturn(List.of(
                new ReconRow(1, 1L, D1, "WORK", 480, 480, 60, 0, 0),
                new ReconRow(2, 1L, D2, "WORK", 480, 480, 120, 30, 0), // 연장·야간만 다름
                new ReconRow(3, 1L, D3, "WORK", 480, 480, null, null, null))); // 빈 칸은 비교 안 함
        when(summaries.findRangeForEmps(eq(ENTER), any(), eq(D1), eq(D3))).thenReturn(List.of(
                row(D1, "WORKDAY", 480, 60, 480, 60, 0, 0, null),
                row(D2, "WORKDAY", 480, 60, 480, 60, 0, 0, null),
                row(D3, "WORKDAY", 480, 60, 480, 90, 0, 0, null)));

        Recon r = service.recon(ENTER, BATCH);

        assertThat(r.comparedDays()).isEqualTo(3);
        assertThat(r.diffs()).extracting(Diff::date, Diff::item, Diff::externalMinutes, Diff::glassMinutes,
                Diff::diffMinutes).containsExactly(
                        org.assertj.core.groups.Tuple.tuple(D2, Item.OVERTIME, 120, 60, 60),
                        org.assertj.core.groups.Tuple.tuple(D2, Item.NIGHT, 30, 0, 30));
        assertThat(r.diffs().get(0).empNo()).isEqualTo("T0001");
        assertThat(r.totals()).hasSize(1);
        assertThat(r.totals().get(0).diffDays()).isEqualTo(1);
        assertThat(r.totals().get(0).items()).extracting(ExternalAttendanceReconService.ItemSum::item,
                ExternalAttendanceReconService.ItemSum::diffMinutes).containsExactly(
                        org.assertj.core.groups.Tuple.tuple(Item.OVERTIME, 60),
                        org.assertj.core.groups.Tuple.tuple(Item.NIGHT, 30));
    }

    @Test
    void 모두_같으면_빈_대조표() {
        when(store.reconRows(ENTER, BATCH)).thenReturn(List.of(new ReconRow(1, 1L, D1, "WORK", 480, 480, 0, 0, 0)));
        when(summaries.findRangeForEmps(eq(ENTER), any(), eq(D1), eq(D1)))
                .thenReturn(List.of(row(D1, "WORKDAY", 480, 60, 480, 0, 0, 0, null)));

        Recon r = service.recon(ENTER, BATCH);

        assertThat(r.diffs()).isEmpty();
        assertThat(r.totals()).isEmpty();
    }

    @Test
    void 집계가_없는_날과_나중_묶음이_덮은_날() {
        when(store.reconRows(ENTER, BATCH)).thenReturn(List.of(
                new ReconRow(1, 1L, D1, "WORK", null, 480, null, null, null),
                new ReconRow(2, 1L, D2, "WORK", null, 480, null, null, null)));
        when(store.laterBatches(ENTER, BATCH)).thenReturn(Map.of(new EmpDate(1L, D2), 9L));
        when(summaries.findRangeForEmps(eq(ENTER), any(), eq(D1), eq(D2)))
                .thenReturn(List.of(row(D2, "WORKDAY", 480, 60, 420, 0, 0, 0, null)));

        Recon r = service.recon(ENTER, BATCH);

        assertThat(r.diffs()).extracting(Diff::date, Diff::glassMinutes, Diff::cause).containsExactly(
                org.assertj.core.groups.Tuple.tuple(D1, null, Cause.NO_SUMMARY),
                org.assertj.core.groups.Tuple.tuple(D2, 420, Cause.SUPERSEDED));
    }

    @Test
    void 되돌린_묶음과_다른_법인_묶음은_막는다() {
        when(store.batchStatus(ENTER, 8L)).thenReturn(Optional.of("UNDONE"));
        when(store.batchStatus(ENTER, 9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.recon(ENTER, 8L)).isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.recon(ENTER, 9L)).isInstanceOf(AttendanceException.class);
    }

    @Test
    void CSV는_다른_칸만_담고_수식을_막는다() {
        when(store.reconRows(ENTER, BATCH)).thenReturn(List.of(new ReconRow(1, 1L, D1, "WORK", null, 470, 0, null, null)));
        when(summaries.findRangeForEmps(eq(ENTER), any(), eq(D1), eq(D1)))
                .thenReturn(List.of(row(D1, "WORKDAY", 480, 60, 480, 0, 0, 0, null)));

        ExternalAttendanceReconService.Export x = service.export(ENTER, BATCH);

        assertThat(x.fileName()).isEqualTo("external-attendance-recon-7.csv");
        assertThat(x.empIds()).containsExactly(1L);
        String[] lines = x.csv().split("\r\n");
        assertThat(lines).hasSize(2);
        assertThat(lines[0]).startsWith("﻿사번,이름,날짜,항목");
        assertThat(lines[1]).isEqualTo("T0001,가짜사원,2026-11-02,기본,470,480,'-10,휴게 시간 차이");
    }

    // ---------------------------------------------------------------- 원인 분류

    @Test
    void 원인_인정_단위_차이() {
        // 근무정책 15분 단위 내림: 외부 67분, Glass HR 60분.
        External x = ext("WORK", 480, 480, 67, 0, 0);
        Glass g = new Glass(row(D1, "WORKDAY", 480, 60, 480, 60, 0, 0, null), 15, null);
        assertThat(ExternalAttendanceReconService.cause(x, g, Item.OVERTIME)).isEqualTo(Cause.ROUNDING);
        // 1분 단위면 인정 단위 탓이 아니다.
        Glass g1 = new Glass(g.row(), 1, null);
        assertThat(ExternalAttendanceReconService.cause(x, g1, Item.OVERTIME)).isNotEqualTo(Cause.ROUNDING);
        // 차이가 단위 이상이면 인정 단위로 보지 않는다.
        External far = ext("WORK", 480, 480, 90, 0, 0);
        assertThat(ExternalAttendanceReconService.cause(far, g, Item.OVERTIME)).isNotEqualTo(Cause.ROUNDING);
    }

    @Test
    void 원인_휴일_여부_차이() {
        // 외부는 휴일근무, Glass HR 은 근무일로 계산.
        External x = ext("HOLIDAY_WORK", 0, 0, 0, 0, 480);
        Glass g = new Glass(row(D1, "WORKDAY", 480, 60, 480, 0, 0, 0, null), 1, null);
        assertThat(ExternalAttendanceReconService.cause(x, g, Item.HOLIDAY)).isEqualTo(Cause.HOLIDAY_KIND);
        assertThat(ExternalAttendanceReconService.cause(x, g, Item.BASIC)).isEqualTo(Cause.HOLIDAY_KIND);
        // 반대로 외부는 평일 출근, Glass HR 은 휴일(휴일 달력).
        External w = ext("WORK", 480, 480, 0, 0, 0);
        Glass h = new Glass(row(D1, "HOLIDAY", 0, 60, 0, 0, 0, 480, null), 1, null);
        assertThat(ExternalAttendanceReconService.cause(w, h, Item.BASIC)).isEqualTo(Cause.HOLIDAY_KIND);
    }

    @Test
    void 휴무일은_휴일이_아니다() {
        // Glass HR 휴무일(OFFDAY) 근로는 평일 근로 — 외부 WORK 와 분류가 같으니 다른 원인(연장 미승인)을 본다.
        External w = ext("WORK", 0, 480, 120, 0, 0);
        Glass off = new Glass(row(D1, "OFFDAY", 0, 60, 480, 0, 0, 0, "OVERTIME_NOT_APPROVED"), 1, null);
        assertThat(ExternalAttendanceReconService.cause(w, off, Item.OVERTIME)).isEqualTo(Cause.OVERTIME_NOT_APPROVED);
        // 인정 단위 차이도 휴일 여부로 덮지 않는다.
        External r = ext("WORK", 0, 480, 67, 0, 0);
        Glass offUnit = new Glass(row(D1, "OFFDAY", 0, 60, 480, 60, 0, 0, null), 15, null);
        assertThat(ExternalAttendanceReconService.cause(r, offUnit, Item.OVERTIME)).isEqualTo(Cause.ROUNDING);
        // 외부 휴일근무인데 Glass HR 은 휴무일 → 휴일 여부 차이.
        External hw = ext("HOLIDAY_WORK", 0, 0, 0, 0, 480);
        assertThat(ExternalAttendanceReconService.cause(hw, off, Item.HOLIDAY)).isEqualTo(Cause.HOLIDAY_KIND);
        // 외부 휴무(OFF)는 Glass HR 휴무일과 같고, 근무일·휴일과는 다르다.
        External o = ext("OFF", 0, 0, 0, 0, 0);
        Glass offEmpty = new Glass(row(D1, "OFFDAY", 0, 0, 0, 0, 30, 0, null), 1, null);
        assertThat(ExternalAttendanceReconService.cause(o, offEmpty, Item.BASIC)).isNotEqualTo(Cause.HOLIDAY_KIND);
        Glass work = new Glass(row(D1, "WORKDAY", 480, 60, 480, 0, 0, 0, null), 1, null);
        assertThat(ExternalAttendanceReconService.cause(o, work, Item.BASIC)).isEqualTo(Cause.HOLIDAY_KIND);
        Glass hol = new Glass(row(D1, "HOLIDAY", 0, 60, 0, 0, 0, 480, null), 1, null);
        assertThat(ExternalAttendanceReconService.cause(o, hol, Item.HOLIDAY)).isEqualTo(Cause.HOLIDAY_KIND);
    }

    @Test
    void 원인_연장_미승인() {
        External x = ext("WORK", 480, 480, 120, 0, 0);
        Glass g = new Glass(row(D1, "WORKDAY", 480, 60, 480, 0, 0, 0, "LATE,OVERTIME_NOT_APPROVED"), 1, null);
        assertThat(ExternalAttendanceReconService.cause(x, g, Item.OVERTIME)).isEqualTo(Cause.OVERTIME_NOT_APPROVED);
        // 미승인 표시가 없으면 다른 원인.
        Glass ok = new Glass(row(D1, "WORKDAY", 480, 60, 480, 0, 0, 0, "LATE"), 1, null);
        assertThat(ExternalAttendanceReconService.cause(x, ok, Item.OVERTIME)).isNotEqualTo(Cause.OVERTIME_NOT_APPROVED);
    }

    @Test
    void 원인_휴게_주경계_확인필요() {
        Glass g = new Glass(row(D1, "WORKDAY", 480, 60, 480, 0, 0, 0, null), 1, null);
        // 근로시간 합이 휴게 60분만큼 더 많다.
        assertThat(ExternalAttendanceReconService.cause(ext("WORK", 480, 540, 0, 0, 0), g, Item.BASIC))
                .isEqualTo(Cause.BREAK);
        // 합은 같고 기본·연장 몫만 다르다(1주 40시간 초과).
        assertThat(ExternalAttendanceReconService.cause(ext("WORK", 480, 420, 60, 0, 0), g, Item.OVERTIME))
                .isEqualTo(Cause.WEEK_BOUNDARY);
        // 어디에도 맞지 않으면 확인 필요.
        assertThat(ExternalAttendanceReconService.cause(ext("WORK", 480, 480, 0, 45, 0), g, Item.NIGHT))
                .isEqualTo(Cause.UNKNOWN);
    }

    @Test
    void 같은_날_여러_행은_항목별로_더한다() {
        List<External> m = ExternalAttendanceReconService.merge(List.of(
                new ReconRow(1, 1L, D1, "WORK", 240, 240, null, null, null),
                new ReconRow(2, 1L, D1, "HOLIDAY_WORK", 240, 240, 30, null, null)));
        assertThat(m).hasSize(1);
        assertThat(m.get(0).holidayWork()).isTrue();
        assertThat(m.get(0).offDay()).isFalse();
        assertThat(m.get(0).values()).containsEntry(Item.BASIC, 480).containsEntry(Item.OVERTIME, 30)
                .doesNotContainKey(Item.NIGHT);
    }

    private static External ext(String workType, Integer contract, Integer basic, Integer overtime, Integer night,
            Integer holiday) {
        return ExternalAttendanceReconService.merge(List.of(
                new ReconRow(1, 1L, D1, workType, contract, basic, overtime, night, holiday))).get(0);
    }

    /** 가짜 일별 집계. overtime 은 연장(overtime_minutes), holiday 는 휴일 8시간 이내. */
    private static DailyWorkSummaryRow row(LocalDate d, String dayKind, int contract, int breakMin, int regular,
            int overtime, int night, int holiday, String issues) {
        int worked = regular + overtime + holiday;
        return new DailyWorkSummaryRow(1L, d, dayKind, null, contract, null, null, null, null, breakMin, worked,
                worked, regular, 0, overtime, night, holiday, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, issues, "test", null, "PUNCH");
    }
}
