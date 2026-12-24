package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.code.WorkRecognition;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.dataimport.ImportCsv;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 외부 근태 가져오기 1(#356)의 정상·오류 사례. 사번·시각은 모두 명백한 가짜 값이다.
 * 열 순서: 외부사번,날짜,근무구분,출근시각,퇴근시각,휴가종류,휴가단위,휴가시간(분),소정,기본,연장,야간,휴일
 */
class ExternalAttendanceImportTargetTest {

    private static final RequestActor ACTOR = new RequestActor("hr1", RequestActor.Role.HR, "127.0.0.1", "C001");
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    private ExternalAttendanceStore store;
    private EmployeeRepository employees;
    private WorkPeriodGuard periods;
    private EnterSettingService settings;
    private DailySummaryBoardService board;
    private ExternalAttendanceRecords records;
    private ExternalAttendanceImportTarget target;
    private DataImportService svc;
    private String header;

    @BeforeEach
    void setUp() {
        store = mock(ExternalAttendanceStore.class);
        employees = mock(EmployeeRepository.class);
        periods = mock(WorkPeriodGuard.class);
        settings = mock(EnterSettingService.class);
        board = mock(DailySummaryBoardService.class);
        when(store.mappedEmp(anyString(), anyString())).thenReturn(Optional.empty());
        when(store.codeMaps(anyString())).thenReturn(List.of(
                new ExternalAttendanceStore.CodeMap("WORK_TYPE", "N1", "WORK", "hr1", LocalDateTime.now()),
                new ExternalAttendanceStore.CodeMap("WORK_TYPE", "H1", "HOLIDAY_WORK", "hr1", LocalDateTime.now())));
        when(employees.findByEnterCdAndEmpNo(anyString(), anyString())).thenReturn(Optional.empty());
        Employee e1 = emp(1L, "X0001", LocalDate.of(2020, 1, 1), null);
        Employee e2 = emp(2L, "X0002", LocalDate.of(2026, 11, 10), null);
        when(employees.findByEnterCdAndEmpNo("C001", "X0001")).thenReturn(Optional.of(e1));
        when(employees.findByEnterCdAndEmpId("C001", 2L)).thenReturn(Optional.of(e2));
        // 외부 사번 EXT-2 는 매핑으로 X0002 를 찾는다.
        when(store.mappedEmp("C001", "EXT-2")).thenReturn(Optional.of(2L));
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT), any())).thenReturn(0);
        when(board.recalculateBulk(anyString(), any(), any(), any(), anyString())).thenReturn(
                new DailySummaryBoardService.BulkResult(2, 2, 0, 0, List.of(), List.of(), List.of()));
        records = mock(ExternalAttendanceRecords.class);
        target = new ExternalAttendanceImportTarget(store, employees, periods, settings, board, records,
                Clock.fixed(TODAY.atStartOfDay(ZoneId.of("Asia/Seoul")).toInstant(), ZoneId.of("Asia/Seoul")));
        svc = new DataImportService(mock(ImportBatchStore.class));
        header = new String(ImportCsv.template(target.columns()), StandardCharsets.UTF_8).replace("﻿", "")
                .lines().findFirst().orElseThrow();
    }

    private static Employee emp(long id, String no, LocalDate hire, LocalDate retire) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(no);
        when(e.getHireDate()).thenReturn(hire);
        when(e.getRetireDate()).thenReturn(retire);
        return e;
    }

    private static String row(String ext, String date, String type, String in, String out) {
        return String.join(",", ext, date, type, in, out, "", "", "", "", "", "", "", "", "", "", "", "", "", "");
    }

    /** #357 열 포함: 휴가종류·휴가단위·휴가시간(분) … 휴게시작·휴게끝·연장승인·근태구분·근태단위·근태시간(분). */
    private static String row2(String ext, String date, String type, String in, String out, String leave,
            String unit, String leaveMin, String ot, String attType) {
        return String.join(",", ext, date, type, in, out, leave, unit, leaveMin, "", "", "", "", "", "", "", ot,
                attType, "", "");
    }

    private void stubLeave(String code, LeaveRequest.ProcessType p, boolean paid) {
        when(store.commonCodeExists("C001", "LEAVE_TYPE", code)).thenReturn(true);
        for (LeaveRequest.Unit u : LeaveRequest.Unit.values()) {
            when(records.leaveSpec("C001", code, u)).thenReturn(
                    new ExternalAttendanceRecords.LeaveSpec(code, code, p, paid, p == LeaveRequest.ProcessType.ANNUAL));
        }
    }

    @Test
    void 출근_간주_연차_반차_보상휴가_결근_출장_휴일근무가_섞인_파일을_기록한다() {
        stubLeave("ANNUAL", LeaveRequest.ProcessType.ANNUAL, true);
        stubLeave("COMP_LEAVE", LeaveRequest.ProcessType.COMPANY, true);
        stubLeave("UNPAID_LEAVE", LeaveRequest.ProcessType.UNPAID, false);
        when(records.plan(eq("C001"), eq(1L), any(), any(), any())).thenReturn(new ExternalAttendanceRecords.Planned(
                WorkHoursCalculator.LeaveKind.FULL_DAY, 480, AnnualLeaveFiscalYear.LeaveDays.of(1)));
        when(records.pools(eq("C001"), eq(1L), any())).thenAnswer(inv -> null); // 잔여 검사는 따로 본다
        when(store.attendanceTypeUnits("C001", "BUSINESS_TRIP"))
                .thenReturn(Optional.of(new ExternalAttendanceStore.TypeUnits(true, true, false)));
        when(records.scheduledEnd("C001", 1L, LocalDate.of(2026, 11, 2))).thenReturn(LocalDateTime.of(2026, 11, 2, 18, 0));
        byte[] f = file(
                row2("X0001", "2026-11-02", "출근", "09:00", "20:00", "", "", "", "Y", ""),        // 연장 승인 18~20시
                row2("X0001", "2026-11-03", "간주", "07:00", "23:00", "", "", "", "", ""),       // 시각은 쓰지 않음
                row2("X0001", "2026-11-04", "휴가", "", "", "ANNUAL", "종일", "", "", ""),
                row2("X0001", "2026-11-05", "출근", "14:00", "18:00", "ANNUAL", "오전반차", "", "", ""),
                row2("X0001", "2026-11-06", "휴가", "", "", "COMP_LEAVE", "종일", "", "", ""),     // 보상휴가(제57조)
                row2("X0001", "2026-11-09", "결근", "", "", "", "", "", "", ""),
                row2("X0001", "2026-11-10", "출근", "09:00", "18:00", "", "", "", "", "BUSINESS_TRIP"),
                row2("X0001", "2026-11-14", "휴일근무", "10:00", "15:00", "", "", "", "Y", ""),
                row2("X0001", "2026-11-11", "휴가", "", "", "UNPAID_LEAVE", "종일", "", "", ""));
        Preview p = svc.preview(target, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();

        svc.confirm(target, "C001", f, "ext.csv", ACTOR);
        // 간주 날은 출퇴근을 저장하지 않고 가져온 날 속성에 간주로 남긴다.
        verify(store, never()).insertImported(anyString(), eq(1L), any(), any(), eq(LocalDate.of(2026, 11, 3)),
                anyString(), any());
        verify(store).insertImportDay(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 3)), anyLong(), eq(true), any(),
                any(), eq(false), eq("hr1"), any());
        // 휴가: 연차 종일·오전반차, 보상휴가, 무급휴가 — 결재 없이 승인, 잔여 차감(기본 설정 0).
        verify(records).createLeave(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 4)), argThat(s -> s.paid()),
                eq(LeaveRequest.Unit.DAY), any(), anyLong(), eq(true), eq(false), eq("hr1"), any());
        verify(records).createLeave(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 5)), any(),
                eq(LeaveRequest.Unit.HALF_AM), any(), anyLong(), eq(true), eq(false), eq("hr1"), any());
        verify(records).createLeave(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 6)),
                argThat(s -> s.code().equals("COMP_LEAVE")), eq(LeaveRequest.Unit.DAY), any(), anyLong(), eq(true),
                eq(false), eq("hr1"), any());
        verify(records).createLeave(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 11)), argThat(s -> !s.paid()),
                eq(LeaveRequest.Unit.DAY), any(), anyLong(), eq(true), eq(false), eq("hr1"), any());
        // 반차 날은 나머지 반일 출퇴근을 함께 저장한다.
        verify(store).insertImported(eq("C001"), eq(1L), eq(AttendancePunch.Type.IN),
                eq(LocalDateTime.of(2026, 11, 5, 14, 0)), eq(LocalDate.of(2026, 11, 5)), eq("hr1"), any());
        verify(store).insertAbsence(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 9)), anyLong(), eq("hr1"), any());
        verify(store).insertTypeUse(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 10)), eq("BUSINESS_TRIP"),
                eq("DAY"), eq(null), anyLong(), eq("hr1"), any());
        // 연장: 근무일정 종업(18시)부터 퇴근까지, 휴일근무는 출근~퇴근 전체.
        verify(store).insertOvertime(eq("C001"), eq(1L), eq("OVERTIME"), eq(LocalDate.of(2026, 11, 2)),
                eq(LocalDateTime.of(2026, 11, 2, 18, 0)), eq(LocalDateTime.of(2026, 11, 2, 20, 0)), anyLong(), any());
        verify(store).insertOvertime(eq("C001"), eq(1L), eq("HOLIDAY"), eq(LocalDate.of(2026, 11, 14)),
                eq(LocalDateTime.of(2026, 11, 14, 10, 0)), eq(LocalDateTime.of(2026, 11, 14, 15, 0)), anyLong(), any());
        // 다시 가져오기 대비: 같은 날의 이전 가져온 휴가·결근·연장은 먼저 되돌린다.
        verify(records).cancelLeavesOn(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 4)), any());
        verify(store).clearImportedDay("C001", 1L, LocalDate.of(2026, 11, 9));
    }

    @Test
    void 자정_넘긴_근무일정의_연장_승인은_다음_날_시작이어도_그_근로일로_저장한다() {
        // 근무일정 22:00~익일 06:00, 출근 22:00·퇴근 익일 08:00 → 승인 구간 익일 06:00~08:00, 근로일은 11-02(#399 리뷰).
        LocalDate d = LocalDate.of(2026, 11, 2);
        when(records.scheduledEnd("C001", 1L, d)).thenReturn(LocalDateTime.of(2026, 11, 3, 6, 0));
        byte[] f = file(row2("X0001", "2026-11-02", "출근", "22:00", "익일 08:00", "", "", "", "Y", ""));
        svc.confirm(target, "C001", f, "ext.csv", ACTOR);
        verify(store).insertOvertime(eq("C001"), eq(1L), eq("OVERTIME"), eq(d), eq(LocalDateTime.of(2026, 11, 3, 6, 0)),
                eq(LocalDateTime.of(2026, 11, 3, 8, 0)), anyLong(), any());
    }

    @Test
    void 연장_승인_설정이_가져오지_않음이면_신청을_만들지_않고_미승인_표시_안함이면_날에_표시한다() {
        byte[] f = file(row2("X0001", "2026-11-14", "휴일근무", "10:00", "15:00", "", "", "", "Y", ""));
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_OVERTIME_APPROVAL), any())).thenReturn(1);
        svc.confirm(target, "C001", f, "ext.csv", ACTOR);
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_OVERTIME_APPROVAL), any())).thenReturn(2);
        svc.confirm(target, "C001", f, "ext.csv", ACTOR);
        verify(store, never()).insertOvertime(anyString(), anyLong(), anyString(), any(), any(), any(), anyLong(),
                any());
        verify(store).insertImportDay(eq("C001"), eq(1L), any(), anyLong(), eq(false), any(), any(), eq(true),
                anyString(), any());
    }

    @Test
    void 미리보기는_잔여_부족_단위_시간_불일치_간주_근무일정_없음_종일휴가와_출퇴근을_검사한다() {
        stubLeave("ANNUAL", LeaveRequest.ProcessType.ANNUAL, true);
        when(records.plan(eq("C001"), eq(1L), any(), any(), any())).thenReturn(new ExternalAttendanceRecords.Planned(
                WorkHoursCalculator.LeaveKind.FULL_DAY, 480, AnnualLeaveFiscalYear.LeaveDays.of(1)));
        when(records.pools(eq("C001"), eq(1L), any())).thenAnswer(inv -> new java.util.ArrayList<>()); // 잔여 0일
        when(records.deemedProblem("C001", 1L, LocalDate.of(2026, 11, 3), false)).thenReturn("간주인데 이 날 배정된 근무유형이 없어요");
        byte[] f = file(
                row2("X0001", "2026-11-02", "휴가", "", "", "ANNUAL", "종일", "", "", ""),            // 0 잔여 부족
                row2("X0001", "2026-11-03", "간주", "", "", "", "", "", "", ""),                     // 1 근무일정 없음
                row2("X0001", "2026-11-04", "출근", "09:00", "18:00", "ANNUAL", "종일", "", "", ""),  // 2 종일 + 출퇴근
                row2("X0001", "2026-11-05", "출근", "09:00", "18:00", "ANNUAL", "시간", "", "", ""),  // 3 시간인데 분 없음
                row2("X0001", "2026-11-06", "출근", "14:00", "18:00", "ANNUAL", "오전반차", "120", "", "")); // 4 반차 + 분
        List<DataImportService.RowResult> r = svc.preview(target, "C001", f).rows();
        assertThat(r.get(0).errors()).anyMatch(s -> s.contains("잔여일수가 부족"));
        assertThat(r.get(1).errors()).anyMatch(s -> s.contains("근무유형이 없어요"));
        assertThat(r.get(2).errors()).anyMatch(s -> s.contains("종일 휴가와 출퇴근"));
        assertThat(r.get(3).errors()).anyMatch(s -> s.contains("휴가시간(분)을 써"));
        assertThat(r.get(4).errors()).anyMatch(s -> s.contains("시간일 때만"));

        // 법인 설정 '경고 후 확정 허용': 잔여 부족은 경고로 바뀐다.
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_SHORTAGE), any())).thenReturn(1);
        DataImportService.RowResult warned = svc.preview(target, "C001", file(row2("X0001", "2026-11-02", "휴가", "",
                "", "ANNUAL", "종일", "", "", ""))).rows().get(0);
        assertThat(warned.errors()).isEmpty();
        assertThat(warned.warnings()).anyMatch(s -> s.contains("잔여일수가 부족"));
        // 차감 없이 기록만: 잔여를 보지 않는다.
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_SHORTAGE), any())).thenReturn(0);
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_DEDUCT), any())).thenReturn(1);
        assertThat(svc.preview(target, "C001", file(row2("X0001", "2026-11-02", "휴가", "", "", "ANNUAL", "종일", "",
                "", ""))).confirmable()).isTrue();
    }

    @Test
    void 잔여_검사는_다시_가져오면_되돌릴_가져온_휴가의_차감분을_돌려놓고_본다() {
        // #399 리뷰: 잔여 1일을 이전에 가져온 종일 연차가 소진했어도 같은 행은 다시 올릴 수 있다.
        stubLeave("ANNUAL", LeaveRequest.ProcessType.ANNUAL, true);
        when(records.plan(eq("C001"), eq(1L), any(), any(), any())).thenReturn(new ExternalAttendanceRecords.Planned(
                WorkHoursCalculator.LeaveKind.FULL_DAY, 480, AnnualLeaveFiscalYear.LeaveDays.of(1)));
        AnnualLeaveAllocator.Pool used = new AnnualLeaveAllocator.Pool("HIRE", "ANNUAL", LocalDate.of(2026, 1, 1),
                LocalDate.of(2026, 12, 31), AnnualLeaveFiscalYear.LeaveDays.of(1), AnnualLeaveFiscalYear.LeaveDays.of(1));
        when(records.pools(eq("C001"), eq(1L), any())).thenAnswer(inv -> new java.util.ArrayList<>(List.of(used)));
        byte[] f = file(row2("X0001", "2026-11-02", "휴가", "", "", "ANNUAL", "종일", "", "", ""));
        assertThat(svc.preview(target, "C001", f).rows().get(0).errors()).anyMatch(s -> s.contains("잔여일수가 부족"));

        org.mockito.Mockito.doAnswer(inv -> {
            List<AnnualLeaveAllocator.Pool> p = inv.getArgument(4);
            p.get(0).remaining = p.get(0).remaining.plus(AnnualLeaveFiscalYear.LeaveDays.of(1));
            return null;
        }).when(records).restoreLeavesOn(eq("C001"), eq(1L), eq(LocalDate.of(2026, 11, 2)), any(), any());
        used.remaining = AnnualLeaveFiscalYear.LeaveDays.ZERO;
        DataImportService.RowResult again = svc.preview(target, "C001", f).rows().get(0);
        assertThat(again.errors()).isEmpty();
        assertThat(again.warnings()).isEmpty();
    }

    private byte[] file(String... rows) {
        return ("﻿" + header + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 출근_휴일근무_자정넘김을_가져오고_근무집계를_다시_계산한다() {
        byte[] f = file(
                row("X0001", "2026-11-02", "출근", "09:00", "18:00"),
                row("X0001", "2026-11-07", "휴일근무", "10:00", "15:30"),
                row("EXT-2", "2026-11-12", "N1", "22:00", "익일 06:00"),
                row("EXT-2", "2026-11-13", "H1", "20:00", "26:30"));
        Preview p = svc.preview(target, "C001", f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();

        Confirmed c = svc.confirm(target, "C001", f, "ext.csv", ACTOR);
        assertThat(c.labels()).hasSize(4);
        // 같은 사원·날짜는 이전 가져오기 기록만 지우고 새로 넣는다.
        verify(store).deleteImported("C001", 1L, LocalDate.of(2026, 11, 2));
        verify(store).insertImported(eq("C001"), eq(2L), eq(AttendancePunch.Type.OUT),
                eq(LocalDateTime.of(2026, 11, 13, 6, 0)), eq(LocalDate.of(2026, 11, 12)), eq("hr1"), any());
        verify(store).insertImported(eq("C001"), eq(2L), eq(AttendancePunch.Type.OUT),
                eq(LocalDateTime.of(2026, 11, 14, 2, 30)), eq(LocalDate.of(2026, 11, 13)), eq("hr1"), any());
        verify(store).insertImported(eq("C001"), eq(1L), eq(AttendancePunch.Type.IN),
                eq(LocalDateTime.of(2026, 11, 7, 10, 0)), eq(LocalDate.of(2026, 11, 7)), eq("hr1"), any());
        verify(store).linkBatch(eq("C001"), anyLong());
        verify(store).insertRows(eq("C001"), anyLong(), argThat(rows -> rows.size() == 4
                && rows.get(1).workType().equals("HOLIDAY_WORK")));
        verify(board).recalculateBulk(eq("C001"), argThat(ids -> ids.containsAll(List.of(1L, 2L)) && ids.size() == 2),
                eq(LocalDate.of(2026, 11, 2)), eq(LocalDate.of(2026, 11, 13)), eq("hr1"));
    }

    @Test
    void 다른_법인_사번_마감월_매핑없는_코드_등은_거부한다() {
        when(periods.isLocked("C001", WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2026, 10))).thenReturn(true);
        Preview p = svc.preview(target, "C001", file(
                row("Y0001", "2026-11-02", "출근", "09:00", "18:00"),        // 0 다른 법인(또는 없는) 사번
                row("X0001", "2026-10-30", "출근", "09:00", "18:00"),        // 1 마감된 달
                row("X0001", "2026-11-03", "야간조", "09:00", "18:00"),       // 2 매핑 없는 근무구분
                row("X0001", "2026-11-04", "휴가", "", ""),                  // 3 휴가인데 휴가종류 없음(#357)
                row("X0001", "2026-11-05", "출근", "22:00", "06:00"),        // 4 퇴근 < 출근(자정 넘김 표시 없음)
                row("X0001", "2026-11-06", "출근", "9시", "18:00"),          // 5 시각 형식
                row("X0001", "2026-11-09", "출근", "09:00", "18:00"),        // 6
                row("X0001", "2026-11-09", "출근", "09:00", "18:00"),        // 7 파일 안 중복
                row("EXT-2", "2026-11-02", "출근", "09:00", "18:00"),        // 8 입사 전
                row("X0001", "2026-11-10", "출근", "익일 01:00", "")));      // 9 출근시각 자정 넘김 불가
        assertThat(p.confirmable()).isFalse();
        List<DataImportService.RowResult> r = p.rows();
        assertThat(r.get(0).errors()).anyMatch(s -> s.contains("없는 사번"));
        assertThat(r.get(1).errors()).anyMatch(s -> s.contains("마감"));
        assertThat(r.get(2).errors()).anyMatch(s -> s.contains("매핑 없는 근무구분"));
        assertThat(r.get(3).errors()).anyMatch(s -> s.contains("휴가종류를 써"));
        assertThat(r.get(4).errors()).anyMatch(s -> s.contains("앞이에요"));
        assertThat(r.get(5).errors()).anyMatch(s -> s.contains("형식"));
        assertThat(r.get(6).errors()).isEmpty();
        assertThat(r.get(7).errors()).anyMatch(s -> s.contains("두 번"));
        assertThat(r.get(8).errors()).anyMatch(s -> s.contains("재직 기간"));
        assertThat(r.get(9).errors()).anyMatch(s -> s.contains("자정 넘김"));

        assertThatThrownBy(() -> svc.confirm(target, "C001", file(row("Y0001", "2026-11-02", "출근", "09:00", "")),
                "ext.csv", ACTOR)).isInstanceOf(DataImportService.NotConfirmableException.class);
        verify(store, never()).insertImported(anyString(), anyLong(), any(), any(), any(), anyString(), any());
    }

    @Test
    void 다시_가져오면_지워질_기존_자정넘김_퇴근의_달이_마감되었으면_거부한다() {
        // 기존 IMPORT: 1/31 22:00 ~ 2/1 06:00. 2월은 마감, 1월은 열림. 1/31 22:00~23:00 으로 다시 가져오면 2/1 퇴근을 지우게 된다.
        when(periods.isLocked("C001", WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2026, 2))).thenReturn(true);
        when(store.importedMonths("C001", 1L, LocalDate.of(2026, 1, 31)))
                .thenReturn(List.of(YearMonth.of(2026, 1), YearMonth.of(2026, 2)));
        Preview p = svc.preview(target, "C001", file(
                row("X0001", "2026-01-31", "출근", "22:00", "23:00"),
                row("X0001", "2026-01-30", "출근", "09:00", "18:00")));
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("2026-02") && s.contains("기존 가져오기"));
        assertThat(p.rows().get(1).errors()).isEmpty();
    }

    @Test
    void 휴가_칸과_대조용_분_형식을_검사한다() {
        Preview p = svc.preview(target, "C001", file(
                String.join(",", "X0001", "2026-11-02", "출근", "09:00", "18:00", "", "반반차", "", "", "", "", "", ""),
                String.join(",", "X0001", "2026-11-03", "출근", "09:00", "18:00", "", "", "", "480", "480", "1500", "",
                        "")));
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("휴가단위"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("연장(분)"));
    }

    @Test
    void 같은_행의_반차_시간휴가와_근태구분이_겹치거나_직접_신청과_겹치면_거부한다() {
        stubLeave("ANNUAL", LeaveRequest.ProcessType.ANNUAL, true);
        when(records.plan(eq("C001"), eq(1L), any(), any(), any())).thenReturn(new ExternalAttendanceRecords.Planned(
                WorkHoursCalculator.LeaveKind.HALF_DAY_AM, 240, AnnualLeaveFiscalYear.LeaveDays.of(1)));
        when(records.pools(eq("C001"), eq(1L), any())).thenAnswer(inv -> null); // 잔여 검사는 따로 본다
        when(store.attendanceTypeUnits("C001", "BUSINESS_TRIP"))
                .thenReturn(Optional.of(new ExternalAttendanceStore.TypeUnits(true, true, true)));
        when(records.typeOverlap("C001", 1L, LocalDate.of(2026, 11, 6), WorkRecognition.Unit.DAY, null))
                .thenReturn("이 날 Glass HR 에서 신청한 근태 구분과 겹쳐요");
        List<DataImportService.RowResult> r = svc.preview(target, "C001", file(
                typeRow("2026-11-02", "오전반차", "", "종일", ""),        // 0 반차 + 종일 구분
                typeRow("2026-11-03", "오전반차", "", "오전반일", ""),     // 1 같은 반
                typeRow("2026-11-04", "시간", "120", "오후반일", ""),      // 2 시간 휴가 + 구분
                typeRow("2026-11-05", "오전반차", "", "오후반일", ""),     // 3 서로 다른 반 — 통과
                String.join(",", "X0001", "2026-11-06", "출근", "09:00", "18:00", "", "", "", "", "", "", "", "",
                        "", "", "", "BUSINESS_TRIP", "종일", ""))).rows();  // 4 직접 신청과 겹침
        assertThat(r.get(0).errors()).anyMatch(s -> s.contains("휴가와 근태구분이 겹쳐요"));
        assertThat(r.get(1).errors()).anyMatch(s -> s.contains("휴가와 근태구분이 겹쳐요"));
        assertThat(r.get(2).errors()).anyMatch(s -> s.contains("휴가와 근태구분이 겹쳐요"));
        assertThat(r.get(3).errors()).isEmpty();
        assertThat(r.get(4).errors()).anyMatch(s -> s.contains("신청한 근태 구분과 겹쳐요"));
    }

    @Test
    void 가져올_휴가가_직접_신청한_근태_구분과_겹치면_거부하고_근태단위가_잘못된_행은_행_오류만_낸다() {
        stubLeave("ANNUAL", LeaveRequest.ProcessType.ANNUAL, true);
        when(records.plan(eq("C001"), eq(1L), any(), any(), any())).thenReturn(new ExternalAttendanceRecords.Planned(
                WorkHoursCalculator.LeaveKind.HALF_DAY_AM, 240, AnnualLeaveFiscalYear.LeaveDays.of(1)));
        when(records.pools(eq("C001"), eq(1L), any())).thenAnswer(inv -> null);
        when(records.leaveTypeOverlap("C001", 1L, LocalDate.of(2026, 11, 2),
                WorkHoursCalculator.LeaveKind.HALF_DAY_AM)).thenReturn("이 날 Glass HR 에서 신청한 근태 구분과 휴가가 겹쳐요");
        when(store.attendanceTypeUnits("C001", "BUSINESS_TRIP"))
                .thenReturn(Optional.of(new ExternalAttendanceStore.TypeUnits(true, true, true)));
        List<DataImportService.RowResult> r = svc.preview(target, "C001", file(
                // 0 근태구분 열 없이 오전반차만 — 이미 신청한 종일 근태 구분과 겹침
                String.join(",", "X0001", "2026-11-02", "출근", "13:00", "18:00", "ANNUAL", "오전반차", "", "", "", "",
                        "", "", "", "", "", "", "", ""),
                // 1 유효한 근태구분 코드 + 잘못된 근태단위 — 요청 전체가 아니라 이 행만 오류
                String.join(",", "X0001", "2026-11-03", "출근", "09:00", "18:00", "", "", "", "", "", "", "", "",
                        "", "", "", "BUSINESS_TRIP", "반나절", ""))).rows();
        assertThat(r.get(0).errors()).anyMatch(s -> s.contains("근태 구분과 휴가가 겹쳐요"));
        assertThat(r.get(1).errors()).anyMatch(s -> s.contains("근태단위"));
        verify(records, never()).typeOverlap(any(), anyLong(), any(), any(), any());
    }

    private static String typeRow(String date, String leaveUnit, String leaveMin, String attUnit, String attMin) {
        return String.join(",", "X0001", date, "출근", "13:00", "18:00", "ANNUAL", leaveUnit, leaveMin, "", "", "",
                "", "", "", "", "", "BUSINESS_TRIP", attUnit, attMin);
    }

    @Test
    void 직접_찍은_기록과_겹칠_때_법인_설정을_따른다() {
        when(store.hasDirectPunch("C001", 1L, LocalDate.of(2026, 11, 2))).thenReturn(true);
        byte[] f = file(row("X0001", "2026-11-02", "출근", "09:00", "18:00"));

        // 기본(0): 가져온 기록을 쓴다.
        assertThat(svc.preview(target, "C001", f).confirmable()).isTrue();

        // 2: 그 행을 오류로 막는다.
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT), any())).thenReturn(2);
        assertThat(svc.preview(target, "C001", f).rows().get(0).errors()).anyMatch(s -> s.contains("직접 찍은"));

        // 1: 직접 찍은 기록 우선 — 가져온 행은 건너뛰고, 이전에 가져온 기록이 있으면 지워 집계가 직접 기록을 쓰게 한다.
        when(settings.value(eq("C001"), eq(EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT), any())).thenReturn(1);
        Confirmed c = svc.confirm(target, "C001", f, "ext.csv", ACTOR);
        assertThat(c.labels().get(0)).contains("건너뜀");
        verify(store).deleteImported("C001", 1L, LocalDate.of(2026, 11, 2));
        verify(store, never()).insertImported(anyString(), anyLong(), any(), any(), any(), anyString(), any());
        verify(board).recalculateBulk(eq("C001"), eq(List.of(1L)), eq(LocalDate.of(2026, 11, 2)),
                eq(LocalDate.of(2026, 11, 2)), eq("hr1"));
    }

    @Test
    void 근무구분이_없거나_매핑이_없고_출근시각도_없는_행은_행별_오류로_돌려준다() {
        Preview p = svc.preview(target, "C001", file(
                row("X0001", "2026-11-02", "", "", ""),
                row("X0001", "2026-11-03", "야간조", "", "")));
        assertThat(p.confirmable()).isFalse();
        assertThat(p.rows().get(0).errors()).anyMatch(s -> s.contains("근무구분을 써"));
        assertThat(p.rows().get(1).errors()).anyMatch(s -> s.contains("매핑 없는 근무구분"));
    }

    @Test
    void 묶음_되돌리기는_가져온_출퇴근만_지우고_다시_계산한다() {
        when(store.batchDates("C001", 7L)).thenReturn(List.of(
                new ExternalAttendanceStore.EmpDate(1L, LocalDate.of(2026, 11, 2)),
                new ExternalAttendanceStore.EmpDate(1L, LocalDate.of(2026, 11, 5))));
        when(store.batchMonths("C001", 7L)).thenReturn(List.of(YearMonth.of(2026, 11)));
        target.undoBatch("C001", 7L, List.of(), ACTOR);
        // 가져온 휴가는 원장 사용 취소로 잔여를 되돌리고, 결근·연장 승인·출퇴근은 묶음으로 취소·삭제한다.
        verify(records).cancelLeavesOfBatch(eq("C001"), eq(7L), any());
        verify(store).deleteBatch("C001", 7L);
        verify(board).recalculateBulk("C001", List.of(1L), LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 5), "hr1");

        when(periods.isLocked("C001", WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.of(2026, 11))).thenReturn(true);
        assertThatThrownBy(() -> target.undoBatch("C001", 7L, List.of(), ACTOR))
                .isInstanceOf(DataImportException.class)
                .satisfies(ex -> assertThat(((DataImportException) ex).status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 한_파일_최대_행_수는_이_대상만_늘린다() {
        assertThat(target.maxRows()).isGreaterThan(DataImportService.MAX_ROWS);
    }
}
