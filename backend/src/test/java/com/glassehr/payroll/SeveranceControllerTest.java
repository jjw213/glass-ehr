package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.tenant.TenantModuleResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class SeveranceControllerTest {
    private final PayEmpInfoStore employees = mock(PayEmpInfoStore.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AverageWageService averages = mock(AverageWageService.class);
    private final TenantModuleResolver modules = mock(TenantModuleResolver.class);
    private final PrivacyAccessLogger log = mock(PrivacyAccessLogger.class);
    private final AuthUser user = new AuthUser("T", "E", "E", "test", null, Set.of(), Set.of(), Set.of(), null);
    private final HttpServletRequest request = mock(HttpServletRequest.class);
    private final SeveranceController api = new SeveranceController(employees, jdbc, modules, averages,
            mock(SeveranceService.class), log);

    @Test
    void otherCompanyIsHiddenAndLogged() {
        assertThatThrownBy(() -> api.detail(1, user, request)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("사원");
        verify(log).log(user, null, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.NOT_FOUND, null);
        verifyNoInteractions(jdbc, averages);
    }

    @Test
    void onlySubscribedCompanyReadsApprovedMaternityDates() {
        var hire = LocalDate.of(2023, 1, 1);
        var last = hire.plusYears(2);
        when(employees.employee("E", 1)).thenReturn(Optional.of(new PayEmpInfoStore.Emp(1, "", "", hire, last)));
        when(averages.propose("E", 1, last.plusDays(1))).thenReturn(
                new AverageWageService.Proposal(null, List.of(), List.of(), List.of(), List.of()));
        when(modules.enabledModules("T")).thenReturn(Set.of("payroll"), Set.of("payroll", "attendance"));
        assertThat(api.detail(1, user, request).getBody().attendance()).isEmpty();
        verify(jdbc, never()).query(contains("leave_request"), any(RowMapper.class), any(Object[].class));
        when(jdbc.queryForObject(contains("pay_ins_settlement_balance"), eq(Long.class), eq("E"), eq(1L))).thenReturn(350L);
        assertThat(api.detail(1, user, request).getBody().carryBalance()).isEqualTo(350L);
        verify(jdbc).query(contains("leave_request"), any(RowMapper.class), eq("E"), eq(1L), eq(last), eq(hire));
        verify(log, times(2)).log(user, 1L, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, null);
    }
}
