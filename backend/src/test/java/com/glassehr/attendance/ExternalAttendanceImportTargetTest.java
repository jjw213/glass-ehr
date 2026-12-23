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
        target = new ExternalAttendanceImportTarget(store, employees, periods, settings, board,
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
        return String.join(",", ext, date, type, in, out, "", "", "", "", "", "", "", "");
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
                row("X0001", "2026-11-04", "휴가", "", ""),                  // 3 가져오기 2 이후 지원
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
        assertThat(r.get(3).errors()).anyMatch(s -> s.contains("가져오기 2 이후"));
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
