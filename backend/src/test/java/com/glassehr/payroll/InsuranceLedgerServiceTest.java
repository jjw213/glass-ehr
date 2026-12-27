package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.payroll.InsuranceLedgerStore.DeptCc;
import com.glassehr.payroll.InsuranceLedgerStore.EmpSum;
import com.glassehr.payroll.InsuranceLedgerStore.MonthSum;
import com.glassehr.payroll.InsuranceLedgerStore.Remit;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 4대보험 예수금(2026-12-27): 차액·이월 잔액 계산, 코스트센터 나누기, 고지 총액 저장 검사. 금액은 가짜 값. */
class InsuranceLedgerServiceTest {

    private static final YearMonth DEC = YearMonth.of(2026, 12);
    private final InsuranceLedgerStore store = mock(InsuranceLedgerStore.class);
    private final AppointmentService appointments = mock(AppointmentService.class);
    private final InsuranceLedgerService service = new InsuranceLedgerService(store, appointments);
    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    @Test
    void 차액은_급여대장_합계에서_고지_총액을_빼고_고지를_넣은_달만_잔액에_쌓는다() {
        var sums = List.of(new MonthSum("202610", "HEALTH", 100, 100), new MonthSum("202611", "HEALTH", 110, 110),
                new MonthSum("202612", "HEALTH", 120, 120), new MonthSum("202612", "NATIONAL_PENSION", 50, 50));
        var remits = List.of(new Remit("202610", "HEALTH", 190, null), new Remit("202612", "HEALTH", 250, "12월 고지"));
        var rows = InsuranceLedgerService.rows("202612", sums, remits, Map.of("NATIONAL_PENSION", 100L));
        assertThat(rows).extracting(InsuranceLedgerService.Row::insurance).containsExactly("NATIONAL_PENSION", "HEALTH");
        var health = rows.get(1);
        assertThat(health.total()).isEqualTo(240);
        assertThat(health.noticeTotal()).isEqualTo(250L);
        assertThat(health.diff()).isEqualTo(-10L);
        // 10월 +10 만 이월(11월은 고지 총액이 없어 모르는 달)
        assertThat(health.carriedBefore()).isEqualTo(10);
        assertThat(health.balance()).isZero();
        assertThat(health.memo()).isEqualTo("12월 고지");
        var pension = rows.get(0);
        assertThat(pension.diff()).isNull();
        assertThat(pension.uploadedNotice()).isEqualTo(100L);
        assertThat(pension.balance()).isZero();
    }

    @Test
    void 코스트센터별로_귀속월_말일_소속_부서의_코스트센터에_나눈다() {
        when(store.empSums("C001", DEC)).thenReturn(List.of(new EmpSum(1, "HEALTH", 90, 90), new EmpSum(2, "HEALTH", 80, 80),
                new EmpSum(3, "HEALTH", 70, 70)));
        LocalDate end = DEC.atEndOfMonth();
        when(appointments.assignmentsOn("C001", end)).thenReturn(Map.of(
                1L, new AssignmentView(1, end, 10L, null, null, null), 2L, new AssignmentView(2, end, 10L, null, null, null),
                3L, new AssignmentView(3, end, 20L, null, null, null)));
        when(store.deptCostCenters("C001", end)).thenReturn(Map.of(10L, new DeptCc("CC100", "경영지원")));
        var v = service.view(user, DEC);
        assertThat(v.costCenters()).hasSize(2);
        assertThat(v.costCenters().get(0)).satisfies(r -> {
            assertThat(r.code()).isEqualTo("CC100");
            assertThat(r.empCount()).isEqualTo(2);
            assertThat(r.employee()).isEqualTo(170);
            assertThat(r.employer()).isEqualTo(170);
        });
        assertThat(v.costCenters().get(1).code()).isNull();
        assertThat(v.costCenters().get(1).name()).isEqualTo("미지정");
    }

    @Test
    void 고지_총액_저장은_보험_중복_음수를_거부하고_null_은_지운다() {
        for (var bad : List.of(List.of(new InsuranceLedgerService.RemitRequest("DENTAL", 1L, null)),
                List.of(new InsuranceLedgerService.RemitRequest("HEALTH", -1L, null)),
                List.of(new InsuranceLedgerService.RemitRequest("HEALTH", 1L, null),
                        new InsuranceLedgerService.RemitRequest("HEALTH", 2L, null)))) {
            assertThatThrownBy(() -> service.saveRemits(user, DEC, bad)).isInstanceOf(PayrollInputException.class);
        }
        verify(store, never()).saveRemit(any(), any(), any(), any(), any(), any());
        service.saveRemits(user, DEC, List.of(new InsuranceLedgerService.RemitRequest("HEALTH", 250L, " 메모 "),
                new InsuranceLedgerService.RemitRequest("EMPLOYMENT", null, null)));
        verify(store).saveRemit("C001", DEC, "HEALTH", 250L, "메모", "pay");
        verify(store).saveRemit("C001", DEC, "EMPLOYMENT", null, null, "pay");
    }
}
