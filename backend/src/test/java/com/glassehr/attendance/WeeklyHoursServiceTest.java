package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.WeeklyHoursMonitor.Limits;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateItem;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.org.OrgDeptService;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingRepository;
import com.glassehr.tenant.EnterSettingTestSupport;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * 한도를 legal_rate 에서 그 주 월요일 기준으로 읽어 분으로 바꾸는지 본다.
 * 기준값은 임의의 가짜 값(법령 수치가 아님)이고 날짜는 2099년.
 */
class WeeklyHoursServiceTest {

    private static final LocalDate MON = LocalDate.of(2099, 3, 2);

    private final LegalRateService rates = mock(LegalRateService.class);
    private final WeeklyHoursService service = new WeeklyHoursService(mock(WorkHoursService.class), rates,
            mock(EmployeeRepository.class), mock(OrgDeptService.class),
            EnterSettingTestSupport.defaults(Map.of(EnterSettingKey.WEEKLY_HOURS_WARN_REMAIN_MINUTES, 90)),
            Clock.fixed(Instant.parse("2099-03-04T01:00:00Z"), WorkHoursService.SEOUL));

    private static LegalRateRow row(LegalRateItem item, String value) {
        return new LegalRateRow(item.name(), LocalDate.of(2099, 1, 1), null, new BigDecimal(value), "HOURS", "테스트", null);
    }

    @Test
    void 한도는_legal_rate_시간값을_분으로_바꾸고_경고_기준은_회사_설정() {
        when(rates.getEffective(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, MON)).thenReturn(row(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, "10"));
        when(rates.getEffective(LegalRateItem.WEEKLY_OVERTIME_LIMIT_HOURS, MON)).thenReturn(row(LegalRateItem.WEEKLY_OVERTIME_LIMIT_HOURS, "2.5"));
        Limits limits = service.limits("C001", MON);
        assertThat(limits.standardMinutes()).isEqualTo(600);
        assertThat(limits.overtimeMinutes()).isEqualTo(150);
        assertThat(limits.warnRemainMinutes()).isEqualTo(90);
    }

    /** #172: 경고 기준은 법인 설정이다. 법인 A 는 자기 값, 값이 없는 법인 B 는 서버 기본값(240분)을 쓴다. */
    @Test
    void 법인_A와_B는_서로_다른_주_52시간_근접_경고_기준을_쓴다() {
        EnterSettingRepository repo = mock(EnterSettingRepository.class);
        when(repo.findEffective("C001", "WEEKLY_HOURS_WARN_REMAIN_MINUTES", MON)).thenReturn(Optional.of(60));
        when(repo.findEffective("C002", "WEEKLY_HOURS_WARN_REMAIN_MINUTES", MON)).thenReturn(Optional.empty());
        WeeklyHoursService byEnter = new WeeklyHoursService(mock(WorkHoursService.class), rates,
                mock(EmployeeRepository.class), mock(OrgDeptService.class),
                EnterSettingTestSupport.withRepo(repo, Map.of()),
                Clock.fixed(Instant.parse("2099-03-04T01:00:00Z"), WorkHoursService.SEOUL));
        when(rates.getEffective(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, MON)).thenReturn(row(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, "10"));
        when(rates.getEffective(LegalRateItem.WEEKLY_OVERTIME_LIMIT_HOURS, MON)).thenReturn(row(LegalRateItem.WEEKLY_OVERTIME_LIMIT_HOURS, "2.5"));
        assertThat(byEnter.limits("C001", MON).warnRemainMinutes()).isEqualTo(60);
        assertThat(byEnter.limits("C002", MON).warnRemainMinutes()).isEqualTo(240);
    }

    @Test
    void 분_정수가_아닌_기준값은_거부() {
        when(rates.getEffective(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, MON)).thenReturn(row(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, "10.001"));
        assertThatThrownBy(() -> service.limits("C001", MON)).isInstanceOf(IllegalStateException.class);
    }

    /** 간주 정책은 앞날도 근무일정대로 계산되므로, 누적은 오늘(수)까지만 더한다. */
    @Test
    void 이번_주_누적은_오늘까지만_더한다() {
        WorkHoursService workHours = mock(WorkHoursService.class);
        EmployeeRepository employees = mock(EmployeeRepository.class);
        WeeklyHoursService svc = new WeeklyHoursService(workHours, rates, employees, mock(OrgDeptService.class),
                EnterSettingTestSupport.defaults(Map.of(EnterSettingKey.WEEKLY_HOURS_WARN_REMAIN_MINUTES, 90)),
                Clock.fixed(Instant.parse("2099-03-04T01:00:00Z"), WorkHoursService.SEOUL));
        com.glassehr.employee.Employee e = mock(com.glassehr.employee.Employee.class);
        when(e.getEmpId()).thenReturn(1L);
        when(e.getEnterCd()).thenReturn("C001");
        when(employees.findByEnterCdAndEmpId("C001", 1L)).thenReturn(Optional.of(e));
        LocalDate wed = MON.plusDays(2);
        WorkHoursService.WeekInputs week = new WorkHoursService.WeekInputs("C001", MON, java.util.Set.of(), Map.of());
        when(workHours.weekInputs("C001", wed)).thenReturn(week);
        when(workHours.computeWeek(1L, week)).thenReturn(MON.datesUntil(MON.plusDays(5)).map(d ->
                new DailyWorkSummaryRow(1L, d, "WORKDAY", 1L, 480, null, 0, d.atTime(9, 0), d.atTime(18, 0), 60,
                        480, 480, 480, 0, 0, 0, 0, 0, null, null, null, null, null, "PREVIEW", d.atTime(0, 0)))
                .toList());
        when(rates.getEffective(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, MON)).thenReturn(row(LegalRateItem.WEEKLY_STANDARD_WORK_HOURS, "10"));
        when(rates.getEffective(LegalRateItem.WEEKLY_OVERTIME_LIMIT_HOURS, MON)).thenReturn(row(LegalRateItem.WEEKLY_OVERTIME_LIMIT_HOURS, "2.5"));
        AuthUser user = mock(AuthUser.class);
        when(user.empId()).thenReturn(1L);
        when(user.enterCd()).thenReturn("C001");

        assertThat(svc.mine(user).me().week().workedMinutes()).isEqualTo(3 * 480);
    }

    @Test
    void 사원과_연결되지_않은_계정은_내_주간을_못_본다() {
        AuthUser user = mock(AuthUser.class);
        when(user.empId()).thenReturn(null);
        assertThatThrownBy(() -> service.mine(user)).isInstanceOf(AttendanceException.class);
    }

    @Test
    void 경고_기준이_음수면_시작하지_않는다() {
        // 범위 검사는 법인 설정 기본값을 읽을 때 한다(#131).
        assertThatThrownBy(() -> EnterSettingTestSupport.defaults(Map.of(EnterSettingKey.WEEKLY_HOURS_WARN_REMAIN_MINUTES, -1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
