package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 근무 집계 화면(#314) 조회·일괄 재계산. 사람·부서·날짜는 모두 가짜 값(2099년). */
class DailySummaryBoardServiceTest {

    private static final String C = "C001";
    private static final LocalDate MAR1 = LocalDate.of(2099, 3, 1);
    private static final LocalDate MAR31 = LocalDate.of(2099, 3, 31);
    private static final LocalDate APR30 = LocalDate.of(2099, 4, 30);

    private final DailyWorkSummaryMapper mapper = mock(DailyWorkSummaryMapper.class);
    private final WorkHoursService workHours = mock(WorkHoursService.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final OrgDeptService org = mock(OrgDeptService.class);
    private final WorkPeriodGuard periods = mock(WorkPeriodGuard.class);
    private final WorkSummaryOverrideStore overrideStore = mock(WorkSummaryOverrideStore.class);
    private final DailySummaryBoardService service = new DailySummaryBoardService(mapper, workHours, employees, org,
            periods, new WorkSummaryOverrideService(overrideStore, mapper, employees, periods));

    private Employee a;
    private Employee b;
    private Employee retired;

    private static Employee emp(long id, String no, String name, long dept, LocalDate hire, LocalDate retire) {
        Employee e = mock(Employee.class);
        lenient().when(e.getEmpId()).thenReturn(id);
        lenient().when(e.getEmpNo()).thenReturn(no);
        lenient().when(e.getName()).thenReturn(name);
        lenient().when(e.getCurrentDeptId()).thenReturn(dept);
        lenient().when(e.getHireDate()).thenReturn(hire);
        lenient().when(e.getRetireDate()).thenReturn(retire);
        return e;
    }

    private static DeptNode dept(long id, String name, Long parent, List<DeptNode> children) {
        return new DeptNode(id, "D" + id, name, parent, null, 0, MAR1, null, children);
    }

    @BeforeEach
    void setUp() {
        a = emp(1, "E0001", "가짜사원A", 10, LocalDate.of(2090, 1, 1), null);
        b = emp(2, "E0002", "가짜사원B", 11, LocalDate.of(2099, 3, 16), null);
        retired = emp(3, "E0003", "가짜사원C", 12, LocalDate.of(2090, 1, 1), LocalDate.of(2099, 2, 28));
        when(employees.findByEnterCdOrderByEmpNoAsc(C)).thenReturn(List.of(a, b, retired));
        when(org.today()).thenReturn(APR30);
        DeptNode child = dept(11, "가짜개발1팀", 10L, List.of());
        when(org.tree(eq(C), any())).thenReturn(new OrgTree(MAR31,
                List.of(dept(10, "가짜개발본부", null, List.of(child)), dept(12, "가짜영업팀", null, List.of()))));
    }

    private static DailyWorkSummaryRow row(long empId, LocalDate d, int worked, int overtime, int holiday,
            int holidayExcess) {
        return new DailyWorkSummaryRow(empId, d, "WORKDAY", 1L, 480, null, 0, null, null, 60, worked, worked,
                Math.min(worked, 480), 0, overtime, 30, holiday, holidayExcess, null, null, null, null, null, "hr1",
                LocalDateTime.of(2099, 4, 1, 9, 0));
    }

    @Test
    void 기간에_재직한_사원의_날짜별_집계와_합계를_돌려준다() {
        when(mapper.findRangeForEmps(eq(C), any(), eq(MAR1), eq(MAR31))).thenReturn(List.of(
                row(1, MAR1.plusDays(1), 540, 60, 0, 0), row(1, MAR1, 480, 0, 480, 60)));
        DailySummaryBoardService.Board board = service.board(C, MAR1, MAR31, null, true, null);
        assertThat(board.employees()).extracting(DailySummaryBoardService.EmpBoard::empNo)
                .containsExactly("E0001", "E0002"); // 2월 말 퇴직자는 빠진다
        DailySummaryBoardService.EmpBoard first = board.employees().get(0);
        assertThat(first.days()).extracting(DailySummaryBoardService.Day::date).containsExactly(MAR1, MAR1.plusDays(1));
        assertThat(first.days().get(0).holidayMinutes()).isEqualTo(540); // 휴일 8시간 이내 + 초과
        assertThat(first.totals()).isEqualTo(new DailySummaryBoardService.Totals(960, 1020, 60, 60, 540, 2));
        assertThat(first.deptName()).isEqualTo("가짜개발본부");
        assertThat(board.depts()).hasSize(3);
    }

    @Test
    void 재직_기간_밖의_저장된_집계는_화면과_CSV에서_제외한다() {
        Employee midMonthRetired = emp(4, "E0004", "가짜사원D", 10,
                LocalDate.of(2090, 1, 1), LocalDate.of(2099, 3, 15));
        when(employees.findByEnterCdOrderByEmpNoAsc(C)).thenReturn(List.of(midMonthRetired));
        when(mapper.findRangeForEmps(eq(C), any(), eq(MAR1), eq(MAR31))).thenReturn(List.of(
                row(4, LocalDate.of(2099, 3, 15), 480, 0, 0, 0),
                row(4, LocalDate.of(2099, 3, 16), 480, 0, 0, 0)));

        DailySummaryBoardService.EmpBoard employee = service.board(C, MAR1, MAR31, null, true, null)
                .employees().get(0);
        assertThat(employee.days()).extracting(DailySummaryBoardService.Day::date)
                .containsExactly(LocalDate.of(2099, 3, 15));
        assertThat(employee.totals()).isEqualTo(new DailySummaryBoardService.Totals(480, 480, 0, 30, 0, 1));

        DailySummaryBoardService.Export export = service.export(C, MAR1, MAR31, null, true, null);
        assertThat(export.csv()).contains("2099-03-15").doesNotContain("2099-03-16");
    }

    @Test
    void 부서는_하위_포함을_고를_수_있고_사번_이름으로_찾는다() {
        assertThat(service.board(C, MAR1, MAR31, 10L, true, null).employees())
                .extracting(DailySummaryBoardService.EmpBoard::empId).containsExactly(1L, 2L);
        assertThat(service.board(C, MAR1, MAR31, 10L, false, null).employees())
                .extracting(DailySummaryBoardService.EmpBoard::empId).containsExactly(1L);
        assertThat(service.board(C, MAR1, MAR31, null, true, "사원b").employees())
                .extracting(DailySummaryBoardService.EmpBoard::empId).containsExactly(2L);
        assertThat(service.board(C, MAR1, MAR31, null, true, "E0001").employees())
                .extracting(DailySummaryBoardService.EmpBoard::empId).containsExactly(1L);
    }

    @Test
    void 과거_기간도_현재_소속과_현재_조직도를_같은_기준으로_조회한다() {
        Employee transferred = emp(4, "E0004", "가짜사원D", 13,
                LocalDate.of(2090, 1, 1), null);
        when(employees.findByEnterCdOrderByEmpNoAsc(C)).thenReturn(List.of(transferred));
        when(org.tree(C, MAR31)).thenReturn(new OrgTree(MAR31,
                List.of(dept(10, "가짜개발본부", null, List.of()))));
        when(org.tree(C, APR30)).thenReturn(new OrgTree(APR30,
                List.of(dept(10, "가짜개발본부", null, List.of()),
                        dept(13, "가짜신설팀", null, List.of()))));

        DailySummaryBoardService.Board board = service.board(C, MAR1, MAR31, 13L, false, null);

        assertThat(board.depts()).extracting(DailySummaryBoardService.DeptOption::deptId)
                .containsExactly(10L, 13L);
        assertThat(board.employees()).extracting(DailySummaryBoardService.EmpBoard::deptName)
                .containsExactly("가짜신설팀");
    }

    @Test
    void 다른_법인이나_없는_부서는_404() {
        assertThatThrownBy(() -> service.board(C, MAR1, MAR31, 999L, true, null))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 기간_검사() {
        assertThatThrownBy(() -> service.board(C, MAR31, MAR1, null, true, null))
                .isInstanceOf(AttendanceException.class);
        assertThatThrownBy(() -> service.recalculateBulk(C, null, MAR1, MAR1.plusDays(93), "hr1"))
                .isInstanceOf(AttendanceException.class);
    }

    @Test
    void 전체는_재직_사원마다_재직_기간으로_잘라_다시_계산한다() {
        DailySummaryBoardService.BulkResult r = service.recalculateBulk(C, null, MAR1, MAR31, "hr1");
        verify(workHours).recalculate(C, 1L, MAR1, MAR31, "hr1");
        verify(workHours).recalculate(C, 2L, LocalDate.of(2099, 3, 16), MAR31, "hr1");
        verify(workHours, never()).recalculate(eq(C), eq(3L), any(), any(), anyString());
        assertThat(r.targets()).isEqualTo(2);
        assertThat(r.processed()).isEqualTo(2);
        assertThat(r.failed()).isZero();
        assertThat(r.skippedMonths()).isEmpty();
    }

    @Test
    void 마감된_달은_건너뛰고_응답에_적는다() {
        when(periods.isLocked(C, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2099, 3))).thenReturn(true);
        DailySummaryBoardService.BulkResult r = service.recalculateBulk(C, null, MAR1, APR30, "hr1");
        verify(workHours).recalculate(C, 1L, LocalDate.of(2099, 4, 1), APR30, "hr1");
        verify(workHours, never()).recalculate(anyString(), anyLong(), eq(MAR1), any(), anyString());
        assertThat(r.skippedMonths()).containsExactly(YearMonth.of(2099, 3));
        assertThat(r.processed()).isEqualTo(2);
    }

    @Test
    void 기간_전체가_마감이면_모두_건너뜀() {
        when(periods.isLocked(C, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2099, 3))).thenReturn(true);
        DailySummaryBoardService.BulkResult r = service.recalculateBulk(C, null, MAR1, MAR31, "hr1");
        verify(workHours, never()).recalculate(anyString(), anyLong(), any(), any(), anyString());
        assertThat(r.processed()).isZero();
        assertThat(r.skipped()).isEqualTo(2);
        assertThat(r.skips()).extracting(DailySummaryBoardService.EmpRef::reason).containsOnly("마감된 달이에요");
    }

    @Test
    void 마감_달이_가운데_있으면_앞뒤를_따로_계산한다() {
        List<LocalDate[]> ranges = DailySummaryBoardService.openRanges(LocalDate.of(2099, 2, 15),
                LocalDate.of(2099, 4, 10), Set.of(YearMonth.of(2099, 3)));
        assertThat(ranges).hasSize(2);
        assertThat(ranges.get(0)).containsExactly(LocalDate.of(2099, 2, 15), LocalDate.of(2099, 2, 28));
        assertThat(ranges.get(1)).containsExactly(LocalDate.of(2099, 4, 1), LocalDate.of(2099, 4, 10));
    }

    @Test
    void 선택한_사원만_계산하고_실패한_사원은_실패로_센다() {
        when(employees.findByEnterCdAndEmpIdIn(eq(C), any())).thenReturn(List.of(a, b, retired));
        doThrow(AttendanceException.conflict("기준값이 없어요")).when(workHours)
                .recalculate(C, 2L, LocalDate.of(2099, 3, 16), MAR31, "hr1");
        DailySummaryBoardService.BulkResult r = service.recalculateBulk(C, List.of(1L, 2L, 3L), MAR1, MAR31, "hr1");
        verify(workHours).recalculate(C, 1L, MAR1, MAR31, "hr1");
        assertThat(r.targets()).isEqualTo(3);
        assertThat(r.processed()).isEqualTo(1);
        assertThat(r.failed()).isEqualTo(1);
        assertThat(r.failures()).extracting(DailySummaryBoardService.EmpRef::reason).containsExactly("기준값이 없어요");
        assertThat(r.skipped()).isEqualTo(1);
        assertThat(r.skips()).extracting(DailySummaryBoardService.EmpRef::reason)
                .containsExactly("이 기간에 재직하지 않았어요");
    }

    @Test
    void 다른_법인_사원을_고르면_404이고_아무도_계산하지_않는다() {
        when(employees.findByEnterCdAndEmpIdIn(eq(C), any())).thenReturn(List.of(a));
        assertThatThrownBy(() -> service.recalculateBulk(C, List.of(1L, 77L), MAR1, MAR31, "hr1"))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(workHours, never()).recalculate(anyString(), anyLong(), any(), any(), anyString());
    }

    @Test
    void 선택_사원이_비면_400() {
        assertThatThrownBy(() -> service.recalculateBulk(C, List.of(), MAR1, MAR31, "hr1"))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 엑셀_파일은_사원_날짜마다_한_줄() {
        when(mapper.findRangeForEmps(eq(C), any(), eq(MAR1), eq(MAR31))).thenReturn(List.of(
                row(1, MAR1, 480, 0, 0, 0)));
        DailySummaryBoardService.Export x = service.export(C, MAR1, MAR31, null, true, null);
        assertThat(x.csv()).startsWith("﻿사번,성명,부서,일자");
        assertThat(x.csv()).contains("E0001,가짜사원A,가짜개발본부,2099-03-01,WORKDAY,480,480,0,30,0,,2099-04-01 09:00");
        assertThat(x.empIds()).containsExactly(1L, 2L);
    }
}
