package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PayPaymentDataStore.Basis;
import com.glassehr.payroll.PayPaymentDataStore.PayerMap;
import com.glassehr.payroll.PayPaymentDataStore.Payment;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 #554 공통 지급 자료 선택(확정·재확정·취소·외부 확정·복수 차수·확정본 누락·법인 격리)과 V171 매핑 제약을
 * 검증한다. 실행 조건: {@code ORACLE_IT=true}. 가짜 법인·사원·2099년 귀속월이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PayPaymentDataOracleTest {

    private static final String ENTER = "ZZPD1";
    private static final String OTHER = "ZZPD2";

    @Autowired private PayPaymentDataStore store;
    @Autowired private PayLedgerStore ledger;
    @Autowired private JdbcTemplate jdbc;

    private long empId;

    @BeforeEach
    void company() {
        for (String e : List.of(ENTER, OTHER)) {
            jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                    + " VALUES (?, 'IT 지급자료 법인(예시)', ?, 'Y', 0, 'T001')", e, e.equals(ENTER) ? "0000000554" : "0000000555");
            jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", e);
            jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                    + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-554', 'S01', '예시지급', 'M',"
                    + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", e);
        }
        empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, ENTER);
    }

    private long run(String enter, int seq, String kind, String stage, String mode, String payDate) {
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, calc_mode, stage,"
                + " created_by) VALUES (?, '209903', ?, ?, ?, TO_DATE(?, 'YYYY-MM-DD'), ?, ?, 'it')", enter, seq, kind,
                "IT 차수 " + seq, payDate, mode, stage);
        return jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = ? AND pay_month = '209903' AND run_seq = ?",
                Long.class, enter, seq);
    }

    private void confirm(String enter, long runId, int no, long gross, long tax, String payDate) {
        long emp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, enter);
        ledger.insert(enter, new Head(runId, no, "209903", "REGULAR", "IT 차수", LocalDate.parse(payDate), 1L, 1, gross,
                tax, gross - tax, 0, "it", null), List.of(new Emp(emp, "S01-1903-554", "예시지급", null, null, null, "S01",
                "IT 본사(예시)", null, "IT 부서", "시험", null, null, null, null, null, gross, gross - 100, 100, tax,
                gross - tax, 0)), tax < 0 ? List.of() : List.of(
                new Line(emp, "DEDUCT", "SYS.INCOME_TAX", "소득세", tax, null, "가짜"),
                new Line(emp, "DEDUCT", "SYS.LOCAL_TAX", "지방소득세", tax / 10, null, "가짜")));
    }

    @Test
    void 신고는_확정_당시_특례_금액을_읽고_재확정하면_새_금액을_쓴다() {
        long id = run(ENTER, 1, "REGULAR", "CONFIRMED", "INTERNAL", "2099-03-25");
        jdbc.update("INSERT INTO pay_run_target (enter_cd, run_id, emp_id, hire_date)"
                + " VALUES (?, ?, ?, DATE '1903-01-01')", ENTER, id, empId);
        var calc = new PayCalcStore(jdbc);
        calc.insert(ENTER, id, new PayCalcEngine.Result(empId, List.of(), List.of(), 1000, 900, 100),
                List.of(), null, 1, "it");
        calc.saveReportAmounts(ENTER, id, empId, 1050, 0);
        confirm(ENTER, id, 1, 1000, 30, "2099-03-25");
        calc.saveReportAmounts(ENTER, id, empId, 1080, 0);

        Payment p = store.payments(ENTER, Basis.PAY_MONTH, "209903", "209903", null).get(0);
        assertThat(p.gross()).isEqualTo(1050);
        assertThat(p.taxable()).isEqualTo(1050);
        assertThat(p.nontax()).isZero();
        confirm(ENTER, id, 2, 1000, 30, "2099-03-25");
        assertThat(store.payments(ENTER, Basis.PAY_MONTH, "209903", "209903", null))
                .extracting(Payment::taxable).containsExactly(1080L);
    }

    @Test
    void 확정본_한_벌만_복수_차수에서_중복_누락없이() {
        long regular = run(ENTER, 1, "REGULAR", "PAID", "INTERNAL", "2099-03-25");
        confirm(ENTER, regular, 1, 1_000, 30, "2099-03-25");
        confirm(ENTER, regular, 2, 1_200, 40, "2099-03-25"); // 재확정: 2번만
        long reverted = run(ENTER, 2, "BONUS", "CALCULATED", "INTERNAL", "2099-03-30");
        confirm(ENTER, reverted, 1, 500, 10, "2099-03-30"); // 확정 취소: 빠짐
        long external = run(ENTER, 3, "OTHER", "CONFIRMED", "EXTERNAL", "2099-04-05");
        confirm(ENTER, external, 1, 300, 5, "2099-04-05");
        long noTax = run(ENTER, 4, "BONUS", "PAID", "INTERNAL", "2099-03-31");
        confirm(ENTER, noTax, 1, 200, -1, "2099-03-31"); // 세액 줄 없음 → null
        long missing = run(ENTER, 5, "BONUS", "PAID", "INTERNAL", "2099-03-28"); // 확정본 누락
        long other = run(OTHER, 1, "REGULAR", "PAID", "INTERNAL", "2099-03-25");
        confirm(OTHER, other, 1, 9_000, 90, "2099-03-25");

        List<Payment> byMonth = store.payments(ENTER, Basis.PAY_MONTH, "209903", "209903", null);
        assertThat(byMonth).extracting(Payment::runId).containsExactly(regular, noTax, external);
        Payment first = byMonth.get(0);
        assertThat(first.confirmNo()).isEqualTo(2);
        assertThat(first.gross()).isEqualTo(1_200);
        assertThat(first.incomeTax()).isEqualTo(40);
        assertThat(first.localTax()).isEqualTo(4);
        assertThat(first.empId()).isEqualTo(empId);
        assertThat(byMonth.get(1).incomeTax()).isNull();
        assertThat(byMonth.get(2).calcMode()).isEqualTo("EXTERNAL");

        assertThat(store.payments(ENTER, Basis.PAY_DATE, "209903", "209903", null)).extracting(Payment::runId)
                .containsExactly(regular, noTax);
        assertThat(store.payments(ENTER, Basis.PAY_DATE, "209904", "209904", "S01")).extracting(Payment::runId)
                .containsExactly(external);
        assertThat(store.payments(ENTER, Basis.PAY_MONTH, "209903", "209903", "S02")).isEmpty();
        assertThat(store.missingConfirm(ENTER, Basis.PAY_MONTH, "209903", "209903"))
                .extracting(PayPaymentDataStore.RunRef::runId).containsExactly(missing);
        assertThat(store.unpaidUpTo(ENTER, "209903", null)).extracting(PayPaymentDataStore.RunRef::runId)
                .containsExactly(external);
        assertThat(store.payments("ZZNONE", Basis.PAY_MONTH, "209903", "209903", null)).isEmpty();
    }

    @Test
    void 미지급은_지급일이_기간_밖이어도_최신_확정본의_사업장만_검토한다() {
        long id = run(ENTER, 1, "REGULAR", "CONFIRMED", "INTERNAL", "2099-04-05");
        confirm(ENTER, id, 1, 1_000, 30, "2099-04-05");
        confirm(ENTER, id, 2, 1_200, 40, "2099-04-05");
        jdbc.update("UPDATE pay_ledger_emp SET site_code = 'S02' WHERE enter_cd = ? AND run_id = ? AND confirm_no = 2",
                ENTER, id);

        assertThat(store.unpaidUpTo(ENTER, "209903", "S01")).isEmpty();
        assertThat(store.unpaidUpTo(ENTER, "209903", "S02")).extracting(PayPaymentDataStore.RunRef::runId)
                .containsExactly(id);
    }

    private PayerMap map(String site, LocalDate from, LocalDate to) {
        return new PayerMap(0, site, null, "예시지급자", "0000000554", "예시제출자", "0000000554", "가상세무서",
                "사업자등록증(예시)", from, to);
    }

    @Test
    void 매핑_겹침_조회와_법인_격리_제약() {
        assertThat(store.lockSite(ENTER, "S01")).isTrue();
        assertThat(store.lockSite(ENTER, "S09")).isFalse();
        store.insert(ENTER, map("S01", LocalDate.of(2099, 1, 1), LocalDate.of(2099, 3, 31)), "it");
        long id = store.maps(ENTER).get(0).mapId();
        assertThat(store.overlapping(ENTER, "S01", LocalDate.of(2099, 3, 31), null, null)).containsExactly(id);
        assertThat(store.overlapping(ENTER, "S01", LocalDate.of(2099, 4, 1), null, null)).isEmpty();
        assertThat(store.overlapping(ENTER, "S01", LocalDate.of(2098, 1, 1), LocalDate.of(2098, 12, 31), null)).isEmpty();
        assertThat(store.overlapping(ENTER, "S01", LocalDate.of(2099, 2, 1), null, id)).isEmpty();
        assertThat(store.maps(OTHER)).isEmpty();
        assertThat(store.sites(ENTER)).extracting(PayPaymentDataStore.Site::siteCode).contains("S01").doesNotContain("S09");
        assertThat(store.find(OTHER, id)).isNull();
        assertThat(store.delete(OTHER, id)).isZero();
        assertThatThrownBy(() -> store.insert(ENTER, map("S01", LocalDate.of(2099, 1, 1), null), "it"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> store.insert(ENTER, new PayerMap(0, "S01", null, "a", "12", "b", "0000000554", "c", "d",
                LocalDate.of(2099, 5, 1), null), "it")).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(store.delete(ENTER, id)).isEqualTo(1);
    }
}
