package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import com.glassehr.payroll.PaySlipService.PublishRequest;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 임금명세서 공개·본인 조회·PDF·열람 기록(#421)을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 가짜 법인·사원·귀속월(2099년)이며 각 테스트는 롤백한다. 금액은 시험용 가짜 값이다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PaySlipOracleTest {

    private static final String ENTER = "ZZPS1";

    @Autowired
    private PaySlipService service;

    @Autowired
    private PayLedgerStore ledger;

    @Autowired
    private PaySlipStore store;

    @Autowired
    private JdbcTemplate jdbc;

    private long runId;
    private long empId;
    private long otherEmp;

    @BeforeEach
    void company() {
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 명세서 법인(예시)', '0000000421', 'Y', 0, 'T001')", ENTER);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", ENTER);
        empId = emp("S01-1903-421", "예시사원명세");
        otherEmp = emp("S01-1903-422", "예시사원다른");
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES (?, '209903', 1, 'REGULAR', 'IT 3월 정기', DATE '2099-03-25', 'it-pay')", ENTER);
        runId = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = ?", Long.class, ENTER);
        confirm(1);
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
    }

    private long emp(String no, String name) {
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, ?, 'S01', ?, 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", ENTER, no, name);
        return jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_no = ?", Long.class,
                ENTER, no);
    }

    /** 본인(empId)만 들어간 확정본. */
    private void confirm(int no) {
        Head h = new Head(runId, no, "209903", "REGULAR", "IT 3월 정기", LocalDate.of(2099, 3, 25), 1L, 1, 1_000,
                100, 900, 50, "it-pay", null);
        Emp e = new Emp(empId, "S01-1903-421", "예시사원명세", LocalDate.of(1880, 1, 1), LocalDate.of(1903, 1, 1),
                null, "S01", "IT 본사(예시)", null, "IT 부서", "시험", 20, 9_600L, 60L, 0L, 0L, 1_000, 1_000, 0, 100,
                900, 50);
        ledger.insert(ENTER, h, List.of(e), List.of(new Line(empId, "PAY", "BASE", "기본급", 1_000, null, "월 기본급"),
                new Line(empId, "DEDUCT", "INCOME_TAX", "소득세", 100, null, "간이세액표"),
                new Line(empId, "EMPLOYER", "NP", "국민연금 회사 부담", 50, null, "보험 근거")));
    }

    private static AuthUser user(Long emp) {
        return new AuthUser("T001", ENTER, ENTER, emp == null ? "it-payroll" : "it-emp-" + emp, emp,
                Set.of(), Set.of(), Set.of(), "127.0.0.1");
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneId.of("Asia/Seoul"));
    }

    @Test
    void 공개_전에는_본인도_볼_수_없고_공개하면_본인만_본다() {
        AuthUser me = user(empId);
        assertThat(service.mine(me)).isEmpty();
        assertThatThrownBy(() -> service.mySlip(me, runId)).hasMessageContaining("찾을 수 없어요");

        service.publish(user(null), runId, new PublishRequest(null, false));
        assertThat(service.mine(me)).extracting(PaySlipService.MyItem::runId).containsExactly(runId);
        PaySlipService.Slip s = service.mySlip(me, runId);
        assertThat(s.pays()).extracting(PaySlipService.SlipLine::name).containsExactly("기본급");
        assertThat(s.deducts()).extracting(PaySlipService.SlipLine::name).containsExactly("소득세");
        assertThat(s.net()).isEqualTo(900);

        // 확정본에 없는 다른 사원, 사원이 아닌 계정, 다른 법인 세션 → 404
        assertThat(service.mine(user(otherEmp))).isEmpty();
        assertThatThrownBy(() -> service.mySlip(user(otherEmp), runId)).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.myPdf(user(otherEmp), runId)).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.mySlip(user(null), runId)).hasMessageContaining("찾을 수 없어요");
        AuthUser otherEnter = new AuthUser("T001", "ZZNONE", "ZZNONE", "x", empId, Set.of(), Set.of(), Set.of(),
                "127.0.0.1");
        assertThatThrownBy(() -> service.mySlip(otherEnter, runId)).hasMessageContaining("찾을 수 없어요");

        // 열람 현황: 본인 1명 열람
        PaySlipService.Status st = service.status(user(null), runId);
        assertThat(st.viewedCount()).isEqualTo(1);
        assertThat(st.views()).singleElement().satisfies(v -> {
            assertThat(v.empId()).isEqualTo(empId);
            assertThat(v.viewCount()).isEqualTo(1);
            assertThat(v.firstViewedAt()).isNotNull();
        });
        assertThat(st.publish().visible()).isTrue();
    }

    @Test
    void 공개_알림에는_금액과_자유입력_차수명이_없다() {
        service.publish(user(otherEmp), runId, null);
        String body = jdbc.queryForObject("SELECT body FROM msg_message WHERE enter_cd = ? AND msg_kind = ?"
                + " AND ref_id = ? AND sender_emp_id = ?", String.class, ENTER, PaySlipService.MSG_KIND, runId, otherEmp);
        assertThat(body).isEqualTo("2099년 3월 임금명세서를 급여명세서 화면에서 확인해 주세요.");
    }

    @Test
    void 예약_공개는_시각_전까지_안_보이고_취소하면_다시_안_보인다() {
        AuthUser me = user(empId);
        service.publish(user(null), runId, new PublishRequest(now().plusDays(1), false));
        assertThat(service.mine(me)).isEmpty();
        assertThat(service.status(user(null), runId).publish().visible()).isFalse();
        assertThatThrownBy(() -> service.myPdf(me, runId)).hasMessageContaining("찾을 수 없어요");
        assertThat(service.status(user(null), runId).viewedCount()).isZero();

        service.cancel(user(null), runId);
        store.publish(ENTER, runId, 1, now().minusMinutes(1), "it-payroll", now());
        assertThat(service.mine(me)).hasSize(1);
        service.cancel(user(null), runId);
        assertThat(service.mine(me)).isEmpty();
        assertThatThrownBy(() -> service.mySlip(me, runId)).hasMessageContaining("찾을 수 없어요");
        assertThatThrownBy(() -> service.cancel(user(null), runId)).hasMessageContaining("공개 중인 명세서가 없어요");
    }

    @Test
    void 확정을_되돌리거나_다시_확정하면_다시_공개하기_전까지_안_보인다() {
        AuthUser me = user(empId);
        service.publish(user(null), runId, null);
        assertThat(service.mine(me)).hasSize(1);
        service.mySlip(me, runId);
        assertThat(service.status(user(null), runId).viewedCount()).isOne();
        jdbc.update("UPDATE pay_run SET stage = 'CALCULATED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        assertThat(service.mine(me)).isEmpty();
        assertThatThrownBy(() -> service.publish(user(null), runId, null)).hasMessageContaining("확정한 차수만");

        confirm(2);
        jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", ENTER, runId);
        assertThat(service.mine(me)).isEmpty();
        service.publish(user(null), runId, null);
        assertThat(service.mine(me)).hasSize(1);
        assertThat(service.status(user(null), runId).viewedCount()).isZero();
        assertThatThrownBy(() -> service.publish(user(null), runId, null)).hasMessageContaining("이미 공개한");
    }

    @Test
    void 빠진_기재사항이_있으면_확인해야_공개된다() {
        jdbc.update("UPDATE pay_ledger_line SET basis_text = NULL WHERE enter_cd = ? AND line_kind = 'PAY'", ENTER);
        assertThat(service.status(user(null), runId).checks()).extracting(PaySlipService.Check::code)
                .containsExactly("BASIS_MISSING");
        assertThatThrownBy(() -> service.publish(user(null), runId, new PublishRequest(null, false)))
                .hasMessageContaining("계산방법");
        service.publish(user(null), runId, new PublishRequest(null, true));
        assertThat(service.mine(user(empId))).hasSize(1);
    }

    @Test
    void PDF에_성명_항목별_금액_계산방법_공제_실지급액이_들어간다() throws Exception {
        service.publish(user(null), runId, null);
        PaySlipService.Pdf pdf = service.myPdf(user(empId), runId);
        try (PDDocument doc = Loader.loadPDF(pdf.bytes())) {
            String text = new PDFTextStripper().getText(doc);
            assertThat(text).contains("임 금 명 세 서", "예시사원명세", "S01-1903-421", "2099-03-25", "기본급", "1,000원",
                    "월 기본급", "소득세", "100원", "900원", "IT 명세서 법인(예시)").doesNotContain("국민연금 회사 부담");
        }
        assertThat(service.status(user(null), runId).views()).singleElement()
                .satisfies(v -> assertThat(v.viewCount()).isEqualTo(1));
    }
}
