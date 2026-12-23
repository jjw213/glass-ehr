package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.SyncResultRow;
import com.glassehr.attendance.AnnualLeaveSyncResultService.AnnualLedgerView;
import com.glassehr.attendance.AnnualLeaveSyncResultService.SyncResultPage;
import com.glassehr.attendance.AnnualLeaveSyncResultService.SyncResultView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/** 연차 반영 결과 저장과 연차 원장 조회(#346). 값은 저장 경로 확인용 가짜 값(법령 정답 아님). */
class AnnualLeaveSyncResultServiceTest {

    private static final String A = "A01";
    private static final String B = "B01";
    private static final long EMP_A = 1L;
    private static final long EMP_B = 9L;
    /** 2026-12-23 09:00 서울. */
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-23T00:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

    private final AnnualLeaveLedgerService ledger = mock(AnnualLeaveLedgerService.class);
    private final AnnualLeaveLedgerMapper mapper = mock(AnnualLeaveLedgerMapper.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final AnnualLeaveSyncResultService service = new AnnualLeaveSyncResultService(ledger, mapper, employees,
            CLOCK);
    /** 결과 테이블 대신: (법인|사원) → 마지막 행. */
    private final Map<String, SyncResultRow> table = new HashMap<>();

    private static AuthUser user(String enterCd) {
        return new AuthUser("T001", enterCd, enterCd, "hr1", 1L, Set.of(), Set.of(Permission.LEAVE_GRANT_MANAGE),
                Set.of(), "127.0.0.1");
    }

    @BeforeEach
    void setUp() {
        when(employees.findByEnterCdAndEmpId(A, EMP_A)).thenReturn(Optional.of(mock(Employee.class)));
        when(employees.findByEnterCdAndEmpId(B, EMP_B)).thenReturn(Optional.of(mock(Employee.class)));
        when(employees.findByEnterCdAndEmpId(A, EMP_B)).thenReturn(Optional.empty());
        doAnswer(inv -> {
            SyncResultRow r = inv.getArgument(1);
            table.put(inv.getArgument(0) + "|" + r.empId(), r);
            return 1;
        }).when(mapper).upsertSyncResult(anyString(), any());
        when(mapper.findSyncResult(anyString(), anyLong()))
                .thenAnswer(inv -> table.get(inv.getArgument(0) + "|" + inv.getArgument(1)));
    }

    private static AnnualLeaveLedgerService.Outcome outcome(String status, List<String> conflicts,
            List<String> unresolved) {
        return new AnnualLeaveLedgerService.Outcome(status, 0, 0, 0, conflicts, unresolved);
    }

    @Test
    void 보류는_사유와_함께_남는다() {
        when(ledger.sync(A, EMP_A, TODAY)).thenReturn(outcome("UNRESOLVED", List.of(), List.of("출근율 입력 보류", "휴직 유형 미정")));

        SyncResultRow r = service.syncAndRecord(A, EMP_A, TODAY, AnnualLeaveLedgerService.BATCH_ACTOR);

        assertThat(r.status()).isEqualTo("UNRESOLVED");
        assertThat(table.get(A + "|" + EMP_A)).satisfies(saved -> {
            assertThat(saved.runDate()).isEqualTo(TODAY);
            assertThat(saved.unresolvedReason()).isEqualTo("출근율 입력 보류\n휴직 유형 미정");
            assertThat(saved.updatedBy()).isEqualTo("annual-leave-batch");
            assertThat(saved.updatedAt()).isEqualTo(LocalDateTime.of(2026, 12, 23, 9, 0));
        });
        assertThat(AnnualLeaveSyncResultService.view(table.get(A + "|" + EMP_A)).unresolved())
                .containsExactly("출근율 입력 보류", "휴직 유형 미정");
    }

    @Test
    void 불일치는_건수와_내용이_남는다() {
        when(ledger.sync(A, EMP_A, TODAY)).thenReturn(outcome("DONE", List.of("ANNUAL 2026-01-01: 원장 15일, 재계산 16일"),
                List.of()));

        service.syncAndRecord(A, EMP_A, TODAY, "batch");

        assertThat(table.get(A + "|" + EMP_A)).satisfies(saved -> {
            assertThat(saved.status()).isEqualTo("DONE");
            assertThat(saved.conflictCount()).isEqualTo(1);
            assertThat(saved.conflicts()).contains("원장 15일, 재계산 16일");
            assertThat(saved.failureReason()).isNull();
        });
    }

    @Test
    void 예외는_실패로_남고_다음_사원을_막지_않는다() {
        when(ledger.sync(A, EMP_A, TODAY)).thenThrow(new IllegalStateException("원장 종류를 알 수 없어요: X\n다음 줄"));

        SyncResultRow r = service.syncAndRecord(A, EMP_A, TODAY, "batch");

        assertThat(r.status()).isEqualTo("FAILED");
        assertThat(table.get(A + "|" + EMP_A).failureReason())
                .isEqualTo("IllegalStateException: 원장 종류를 알 수 없어요: X 다음 줄");
    }

    @Test
    void 실패_사유는_1000자로_자른다() {
        String reason = AnnualLeaveSyncResultService.failureReason(new RuntimeException("가".repeat(2000)));
        assertThat(reason).hasSize(1000).startsWith("RuntimeException: ");
    }

    @Test
    void 결과_저장이_실패해도_반영_결과는_돌려준다() {
        when(ledger.sync(A, EMP_A, TODAY)).thenReturn(outcome("DONE", List.of(), List.of()));
        doThrow(new RuntimeException("db")).when(mapper).upsertSyncResult(anyString(), any());

        assertThat(service.syncAndRecord(A, EMP_A, TODAY, "batch").status()).isEqualTo("DONE");
    }

    @Test
    void 다시_반영하면_결과가_갱신된다() {
        when(ledger.sync(A, EMP_A, TODAY)).thenReturn(outcome("UNRESOLVED", List.of(), List.of("보류")))
                .thenReturn(outcome("DONE", List.of(), List.of()));
        service.syncAndRecord(A, EMP_A, TODAY, AnnualLeaveLedgerService.BATCH_ACTOR);
        assertThat(table.get(A + "|" + EMP_A).status()).isEqualTo("UNRESOLVED");

        SyncResultView v = service.resync(user(A), EMP_A);

        assertThat(v.status()).isEqualTo("DONE");
        assertThat(v.unresolved()).isEmpty();
        assertThat(v.updatedBy()).isEqualTo("hr1");
        assertThat(table.get(A + "|" + EMP_A).status()).isEqualTo("DONE");
    }

    @Test
    void 다시_반영_결과_저장이_실패하면_이전_결과를_돌려주지_않고_오류() {
        when(ledger.sync(A, EMP_A, TODAY)).thenReturn(outcome("DONE", List.of(), List.of()))
                .thenThrow(new IllegalStateException("원장 오류"));
        service.syncAndRecord(A, EMP_A, TODAY, AnnualLeaveLedgerService.BATCH_ACTOR);
        doThrow(new RuntimeException("db")).when(mapper).upsertSyncResult(anyString(), any());

        assertThatThrownBy(() -> service.resync(user(A), EMP_A)).isInstanceOf(IllegalStateException.class)
                .hasMessage("연차 반영 결과를 저장하지 못했어요");
        assertThat(table.get(A + "|" + EMP_A).status()).isEqualTo("DONE");
    }

    @Test
    void 다른_법인_사원은_다시_반영도_원장_조회도_404() {
        assertThatThrownBy(() -> service.resync(user(A), EMP_B))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.ledger(user(A), EMP_B))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(ledger, never()).sync(anyString(), anyLong(), any());
        verify(mapper, never()).upsertSyncResult(anyString(), any());
        verify(mapper, never()).findEntries(anyString(), anyLong());
    }

    @Test
    void 결과_목록은_세션_법인과_기본_필터_보류_불일치_실패() {
        when(mapper.countSyncResults(A, "ISSUES")).thenReturn(1);
        when(mapper.findSyncResults(A, "ISSUES", 0, 50)).thenReturn(List.of(new SyncResultRow(EMP_A, "E001",
                "김가짜", TODAY, "FAILED", null, 0, null, "X", "batch", LocalDateTime.of(2026, 12, 23, 0, 30))));

        SyncResultPage page = service.results(user(A), null, 0, 0);

        assertThat(page.status()).isEqualTo("ISSUES");
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.rows()).singleElement().satisfies(r -> assertThat(r.status()).isEqualTo("FAILED"));
        verify(mapper, never()).countSyncResults(eq(B), anyString());
    }

    @Test
    void 결과_목록_상태와_페이지() {
        when(mapper.countSyncResults(A, "CONFLICT")).thenReturn(3);
        SyncResultPage page = service.results(user(A), "conflict", 5, 500);
        assertThat(page.size()).isEqualTo(200);
        assertThat(page.rows()).isEmpty();
        verify(mapper, never()).findSyncResults(anyString(), anyString(), any(Integer.class), any(Integer.class));

        assertThatThrownBy(() -> service.results(user(A), "DROP", 0, 50))
                .isInstanceOfSatisfying(AttendanceException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    private static LedgerRow row(long id, String type, String kind, LocalDate grant, long num, long den) {
        return new LedgerRow(id, EMP_A, type, "HIRE_DATE", kind, grant, grant, num, den, grant.minusYears(1),
                grant.minusDays(1), grant.plusYears(1).minusDays(1), "근거", null, "annual-leave-batch",
                LocalDateTime.of(2026, 1, 1, 0, 30));
    }

    @Test
    void 원장_조회는_행과_발생분별_잔여() {
        LocalDate g1 = LocalDate.of(2025, 1, 1);
        LocalDate g2 = LocalDate.of(2026, 1, 1);
        when(mapper.findEntries(A, EMP_A)).thenReturn(List.of(
                row(1, "ACCRUAL", "ANNUAL", g1, 15, 1),
                row(2, "USE", "ANNUAL", g1, 1, 2),
                row(3, "EXPIRE", "ANNUAL", g1, 29, 2),
                row(4, "ACCRUAL", "ANNUAL", g2, 15, 1),
                row(5, "USE", "ANNUAL", g2, 3, 1),
                new LedgerRow(6L, EMP_A, "SETTLEMENT", "HIRE_DATE", null, g2, g2, 0, 1, g1, g2, null, "근거", "메모",
                        "annual-leave-batch", LocalDateTime.of(2026, 1, 1, 0, 30))));

        AnnualLedgerView v = service.ledger(user(A), EMP_A);

        assertThat(v.entries()).hasSize(6);
        assertThat(v.entries().get(1).days()).isEqualTo("1/2");
        assertThat(v.accruals()).hasSize(2);
        assertThat(v.accruals().get(0)).satisfies(b -> {
            assertThat(b.used()).isEqualTo("1/2");
            assertThat(b.expired()).isEqualTo("29/2");
            assertThat(b.remaining()).isEqualTo("0");
            assertThat(b.expiredOut()).isTrue();
        });
        assertThat(v.accruals().get(1)).satisfies(b -> {
            assertThat(b.accrued()).isEqualTo("15");
            assertThat(b.remaining()).isEqualTo("12");
            assertThat(b.expiredOut()).isFalse();
        });
        assertThat(v.lastSync()).isNull();
    }

    @Test
    void 배치는_사원마다_결과를_남긴다() {
        EmployeeRepository.EmpKey k1 = key(A, EMP_A);
        EmployeeRepository.EmpKey k2 = key(B, EMP_B);
        when(employees.findAllByOrderByEnterCdAscEmpIdAsc()).thenReturn(List.of(k1, k2));
        when(ledger.sync(A, EMP_A, TODAY)).thenThrow(new IllegalArgumentException("x"));
        when(ledger.sync(B, EMP_B, TODAY)).thenReturn(outcome("UNRESOLVED", List.of(), List.of("보류")));

        new AnnualLeaveDailyBatch(service, employees).run(TODAY);

        ArgumentCaptor<SyncResultRow> rows = ArgumentCaptor.forClass(SyncResultRow.class);
        verify(mapper).upsertSyncResult(eq(A), rows.capture());
        verify(mapper).upsertSyncResult(eq(B), rows.capture());
        assertThat(rows.getAllValues()).extracting(SyncResultRow::status).containsExactly("FAILED", "UNRESOLVED");
    }

    private static EmployeeRepository.EmpKey key(String enterCd, long empId) {
        EmployeeRepository.EmpKey k = mock(EmployeeRepository.EmpKey.class);
        when(k.getEnterCd()).thenReturn(enterCd);
        when(k.getEmpId()).thenReturn(empId);
        return k;
    }
}
