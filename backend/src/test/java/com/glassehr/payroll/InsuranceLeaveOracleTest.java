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

    @Autowired
    private InsuranceReportService reports;

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "it-pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    @Test
    void 등록_수정_신고일_입력과_신고_대기_조회() {
        jdbc.update("""
                INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,
                    job_description, hire_date, employment_type_code)
                VALUES ('C001', 'S01-1903-493', 'S01', '휴직예시', 'M', DATE '1880-01-01', '가상시 예시구',
                    '시험', DATE '1903-01-01', 'REGULAR')
                """);
        long empId = jdbc.queryForObject(
                "SELECT emp_id FROM employee WHERE enter_cd = 'C001' AND emp_no = 'S01-1903-493'", Long.class);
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

        var key = new InsuranceReportService.Key(empId, "LEAVE", health.leaveId(), "HEALTH");
        assertThat(reports.list(user, "HEALTH", "S01", "LEAVE")).filteredOn(i -> i.key().equals(key))
                .singleElement().satisfies(i -> assertThat(i.status()).isEqualTo("DONE"));
        var review = new InsuranceReportService.Review(key, "DONE", start.plusDays(1), "접수 확인");
        reports.save(user, review);
        reports.save(user, review);
        assertThat(reports.list(user, "HEALTH", "S01", "LEAVE")).filteredOn(i -> i.key().equals(key))
                .singleElement().satisfies(i -> assertThat(i.receipt()).isEqualTo("접수 확인"));
        assertThat(store.find("C001", health.leaveId()).orElseThrow().reportDate()).isEqualTo(start.plusDays(1));

        reports.save(user, new InsuranceReportService.Review(key, "EXCLUDED", null, null));
        assertThat(store.list("C001", empId, true)).isEmpty();
        assertThat(reports.list(user, "HEALTH", "S01", "LEAVE")).filteredOn(i -> i.key().equals(key))
                .singleElement().satisfies(i -> assertThat(i.status()).isEqualTo("EXCLUDED"));

        // 다른 법인 조건으로는 찾지 못한다
        assertThat(store.find("ZZ99", health.leaveId())).isEmpty();
        assertThat(store.update("ZZ99", health, "x")).isZero();
        assertThat(store.delete("ZZ99", health.leaveId())).isZero();
        assertThat(store.bySourceAppt("C001", -1L)).isEmpty();

        service.delete(user, health.leaveId());
        assertThat(store.find("C001", health.leaveId())).isEmpty();
    }

    private long insertReportEmployee() {
        jdbc.update("""
                INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,
                    job_description, hire_date, employment_type_code)
                VALUES ('C001', 'S01-1903-503', 'S01', '신고예시', 'M', DATE '1880-01-01', '가상시 예시구',
                    '시험', DATE '1903-01-01', 'REGULAR')
                """);
        return jdbc.queryForObject(
                "SELECT emp_id FROM employee WHERE enter_cd = 'C001' AND emp_no = 'S01-1903-503'", Long.class);
    }

    @Test
    void 급여표_인상별로_신고하고_같은_금액의_개인_임금으로_전환하면_후보가_늘지_않는다(
            @Autowired PaySalaryTableStore tables, @Autowired PayEmpInfoStore wages) {
        long empId = insertReportEmployee();
        String grade = tables.grades("C001").get(0).code();
        LocalDate jan = LocalDate.of(2031, 1, 1);
        LocalDate may = jan.plusMonths(4);
        long previous = 0;
        for (int month = 0; month <= 4; month++) {
            LocalDate from = jan.plusMonths(month);
            if (month > 0) tables.updateTo("C001", previous, from.minusDays(1), "it-pay");
            previous = tables.insertVersion("C001", from, null, "it-pay");
            long amount = month < 2 ? 2_000_000L : 2_100_000L + (month - 2) * 100_000L;
            tables.insertCells("C001", previous, from, List.of(new PaySalaryTableStore.Cell(grade, 1, amount)));
        }
        wages.insertWage("C001", new PayEmpInfoStore.Wage(0, empId, "MONTHLY", 2_000_000L, jan,
                may.minusDays(1), null, null, true, grade, 1), "it-pay");
        wages.insertWage("C001", new PayEmpInfoStore.Wage(0, empId, "MONTHLY", 2_200_000L, may,
                null, null, null), "it-pay");

        var items = reports.list(user, "HEALTH", "S01", "WAGE").stream()
                .filter(i -> i.key().empId() == empId).toList();
        assertThat(items).extracting(InsuranceReportService.Item::occurred).containsExactly(jan.plusMonths(3), jan.plusMonths(2));
        assertThat(items).extracting(InsuranceReportService.Item::amount).containsExactly(2_200_000L, 2_100_000L);
        reports.save(user, new InsuranceReportService.Review(items.get(1).key(), "DONE", jan.plusMonths(2), "접수"));
        assertThat(reports.list(user, "HEALTH", "S01", "WAGE")).filteredOn(i -> i.key().empId() == empId)
                .extracting(InsuranceReportService.Item::receipt).containsExactly(null, "접수");
    }

    @Test
    void 확정_발령과_실제_임금변경만_보험별로_조회하고_재처리해도_결과를_유지한다() {
        long empId = insertReportEmployee();
        int seq = 0;
        for (String type : List.of("HIRE", "RETURN", "RETIREMENT")) {
            jdbc.update("""
                    INSERT INTO hr_appointment (appt_no, appt_type_code, enter_cd, emp_id, effective_date,
                        after_emp_status, reason, confirmed_yn, confirmed_at)
                    VALUES (?, ?, 'C001', ?, ?, ?, 'IT 신고 확인', 'Y', SYSTIMESTAMP)
                    """, "AP-1903-05030" + seq, type, empId, LocalDate.of(1903, ++seq, 1),
                    "RETIREMENT".equals(type) ? "RETIRED" : "ACTIVE");
        }
        for (int month = 1; month <= 3; month++) {
            jdbc.update("""
                    INSERT INTO pay_emp_wage (enter_cd, emp_id, wage_type, amount, effective_from, effective_to, created_by)
                    VALUES ('C001', ?, 'MONTHLY', ?, ?, ?, 'it-pay')
                    """, empId, month == 3 ? 200 : 100, LocalDate.of(1903, month, 1),
                    LocalDate.of(1903, month + 1, 1).minusDays(1));
        }
        for (String type : List.of("HIRE", "RETURN", "RETIREMENT", "WAGE")) {
            var items = reports.list(user, null, "S01", type).stream().filter(i -> i.key().empId() == empId).toList();
            assertThat(items).hasSize(4);
            if ("WAGE".equals(type)) {
                var health = items.stream().filter(i -> "HEALTH".equals(i.key().insurance())).findFirst().orElseThrow();
                reports.save(user, new InsuranceReportService.Review(health.key(), "MISSING", null, null, "NORMAL", 50));
                assertThat(reports.list(user, "HEALTH", "S01", type)).filteredOn(i -> i.key().equals(health.key()))
                        .singleElement().satisfies(i -> {
                            assertThat(i.reportCase()).isEqualTo("NORMAL");
                            assertThat(i.employeeCount()).isEqualTo(50);
                            assertThat(i.missing()).contains("주민등록번호 미등록");
                        });
            }
            var first = items.get(0);
            assertThat(first.deadline()).isNull();
            var review = new InsuranceReportService.Review(first.key(), "DONE", first.occurred(), "접수");
            reports.save(user, review);
            reports.save(user, review);
            assertThat(reports.list(user, first.key().insurance(), "S01", type))
                    .filteredOn(i -> i.key().empId() == empId).singleElement()
                    .satisfies(i -> assertThat(i.receipt()).isEqualTo("접수"));
        }
    }
}
