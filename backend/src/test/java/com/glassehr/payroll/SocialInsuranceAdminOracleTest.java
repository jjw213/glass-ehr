package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 4대보험 요율 조회 SQL(LIKE ESCAPE·반개구간)과 사업장 산재보험료율 저장·기준일 조회. 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class SocialInsuranceAdminOracleTest {

    @Autowired
    private SocialInsuranceAdminService service;

    @Autowired
    private AccidentRateStore store;

    @Autowired
    private InsuranceNoticeStore notices;

    @Autowired
    private InsuranceLedgerService ledger;

    @Autowired
    private InsuranceLedgerStore ledgerStore;

    @Autowired
    private JdbcTemplate jdbc;

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "it-pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");

    @Test
    void 요율_조회는_보험_항목만_보험_순서로_돌려준다() {
        // 보험 시드가 없는 CI에서도 정렬과 필터를 검증한다.
        for (String code : java.util.List.of("HEALTH_IT_ADMIN", "NATIONAL_PENSION_IT_ADMIN", "OTHER_IT_ADMIN")) {
            jdbc.update("INSERT INTO legal_rate_item (item_code, item_name, unit, legal_basis) VALUES (?, ?, ?, ?)",
                    code, "IT 가상 항목", "PERCENT", "테스트용 근거");
        }
        var v = service.rates(user, LocalDate.of(2026, 6, 1));
        assertThat(v.rates()).isNotEmpty();
        assertThat(v.rates()).extracting(SocialInsuranceAdminService.RateView::itemCode)
                .containsSubsequence("NATIONAL_PENSION_IT_ADMIN", "HEALTH_IT_ADMIN").doesNotContain("OTHER_IT_ADMIN");
        assertThat(v.rates()).extracting(SocialInsuranceAdminService.RateView::group)
                .doesNotContain("OTHER").first().isEqualTo("NATIONAL_PENSION");
    }

    @Test
    void 사업장_산재보험료율을_넣고_기준일에_찾는다() {
        String site = store.sites("C001").get(0).siteCode();
        var row = service.createAccident(user, new SocialInsuranceAdminService.AccidentRequest(site, "IT-1", "IT 가상 업종",
                new BigDecimal("7.5"), new BigDecimal("0.6"), LocalDate.of(2090, 1, 1), LocalDate.of(2090, 12, 31), null));
        assertThat(row.totalRate()).isEqualByComparingTo("8.1");
        assertThat(store.effective("C001", LocalDate.of(2090, 6, 1))).containsKey(site);
        assertThat(store.effective("C001", LocalDate.of(2091, 1, 1))).doesNotContainKey(site);
        assertThat(store.employeeSites("C001")).isNotNull();
    }

    @Test
    void 공단_고지_금액은_같은_귀속월_사원_보험이면_바꾸고_합계를_낸다() {
        jdbc.update("""
                INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,
                    job_description, hire_date, employment_type_code)
                VALUES ('C001', 'S01-1903-479', 'S01', '고지예시', 'M', DATE '1880-01-01', '가상시 예시구',
                    '시험', DATE '1903-01-01', 'REGULAR')
                """);
        long emp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = 'C001' AND emp_no = 'S01-1903-479'",
                Long.class);
        java.time.YearMonth m = java.time.YearMonth.of(2090, 1);
        long id = notices.upsert("C001", m, emp, "HEALTH", 100L, 100L, "it");
        assertThat(notices.upsert("C001", m, emp, "HEALTH", 200L, 150L, "it")).isEqualTo(id);
        assertThat(notices.list("C001", m)).singleElement()
                .isEqualTo(new InsuranceNoticeStore.Notice(id, emp, "S01-1903-479", "고지예시", "HEALTH", 200L, 150L));
        assertThat(notices.totals("C001", m)).singleElement().satisfies(t -> {
            assertThat(t.employeeAmount()).isEqualTo(200L);
            assertThat(t.employerAmount()).isEqualTo(150L);
        });
        assertThat(notices.byEmployee("C001", m).get(emp).get("HEALTH")).containsExactly(200L, 150L);
        assertThat(notices.deleteMonth("C001", m)).isEqualTo(1);
    }

    @Test
    void 예수금_조회와_고지_총액_저장_SQL() {
        java.time.YearMonth m = java.time.YearMonth.of(2090, 2);
        var v = ledger.saveRemits(user, m, java.util.List.of(new InsuranceLedgerService.RemitRequest("HEALTH", 1000L, "it")));
        assertThat(v.rows()).singleElement().satisfies(r -> {
            assertThat(r.noticeTotal()).isEqualTo(1000L);
            assertThat(r.diff()).isEqualTo(-1000L);
        });
        assertThat(ledgerStore.deptCostCenters("C001", m.atEndOfMonth())).isNotNull();
        assertThat(ledgerStore.empSums("C001", m)).isEmpty();
        ledger.saveRemits(user, m, java.util.List.of(new InsuranceLedgerService.RemitRequest("HEALTH", null, null)));
        assertThat(ledgerStore.remitsUpTo("C001", m)).noneMatch(r -> r.month().equals("209002"));
    }
}
