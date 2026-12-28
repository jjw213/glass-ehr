package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.payroll.InsuranceLeaveService.LeaveRequest;
import com.glassehr.payroll.InsuranceLeaveService.ReportRequest;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 4대보험 휴직 처리(V154, #493) 저장·조회 SQL과 법인 조건. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class InsuranceLeaveOracleTest {

    @Autowired
    private InsuranceLeaveService service;

    @Autowired
    private InsuranceLeaveStore store;

    @Autowired
    private JdbcTemplate jdbc;

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "it-pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    @Test
    void 등록_수정_신고일_입력과_신고_대기_조회() {
        long empId = jdbc.queryForObject("SELECT MIN(emp_id) FROM employee WHERE enter_cd = 'C001'", Long.class);
        LocalDate start = LocalDate.of(2090, 2, 28);
        var health = service.create(user, empId, new LeaveRequest("HEALTH", "PARENTAL_LEAVE", start,
                LocalDate.of(2092, 2, 29), null, true, "IT 가상"));
        assertThat(health.reduction()).isTrue();
        assertThat(health.status()).isEqualTo("ACTIVE");
        assertThat(health.empNo()).isNotBlank();
        assertThat(store.list("C001", empId, true)).extracting(InsuranceLeaveStore.Row::leaveId).contains(health.leaveId());

        assertThatThrownBy(() -> service.create(user, empId, new LeaveRequest("HEALTH", null, LocalDate.of(2092, 2, 29),
                null, null, false, null))).isInstanceOf(PayrollInputException.class);

        var reported = service.report(user, new ReportRequest(List.of(health.leaveId()), LocalDate.of(2090, 3, 10)));
        assertThat(reported.get(0).reportDate()).isEqualTo(LocalDate.of(2090, 3, 10));
        assertThat(store.list("C001", empId, true)).extracting(InsuranceLeaveStore.Row::leaveId)
                .doesNotContain(health.leaveId());

        // 다른 법인 조건으로는 찾지 못한다
        assertThat(store.find("ZZ99", health.leaveId())).isEmpty();
        assertThat(store.update("ZZ99", health, "x")).isZero();
        assertThat(store.delete("ZZ99", health.leaveId())).isZero();
        assertThat(store.bySourceAppt("C001", -1L)).isEmpty();

        service.delete(user, health.leaveId());
        assertThat(store.find("C001", health.leaveId())).isEmpty();
    }
}
