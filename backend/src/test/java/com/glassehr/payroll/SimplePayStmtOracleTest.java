package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.SimplePayStmtStore.EmpInfo;
import com.glassehr.payroll.SimplePayStmtStore.Header;
import com.glassehr.payroll.SimplePayStmtStore.Src;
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
 * Oracle 실DB에서 #556 간이지급명세서 저장(V175): lock_no 조건부 갱신, 버전 제약, 사본(의제 표시)·확인 사유 복사,
 * 원천세 신고서 최신 버전만 비교, 소득자 식별정보 상태(원문 없이), 제출자 잠금, 법인 격리.
 * 실행 조건 {@code ORACLE_IT=true}. 가짜 법인·2099년이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class SimplePayStmtOracleTest {

    private static final String ENTER = "ZZSP1";
    private static final String OTHER = "ZZSP2";
    private static final String BIZ = "0000005563";

    @Autowired private SimplePayStmtStore store;
    @Autowired private WithholdingReportStore whtStore;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void company() {
        for (String e : List.of(ENTER, OTHER)) {
            jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                    + " VALUES (?, 'IT 간이지급 법인(예시)', ?, 'Y', 0, 'T001')", e, e.equals(ENTER) ? "0000005561" : "0000005562");
            jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", e);
        }
        jdbc.update("INSERT INTO pay_payer_map (enter_cd, site_code, payer_name, payer_biz_no, submitter_name,"
                + " submitter_biz_no, tax_place, basis, effective_from, created_by) VALUES (?, 'S01', '예시지급자',"
                + " '0000005561', '예시제출자', ?, '가상세무서', '사업자등록증(예시)', DATE '2099-01-01', 'it')", ENTER, BIZ);
    }

    private static Src src(long run, long emp, boolean deemed) {
        return new Src(run, 1, emp, null, null, "S01", null, "209911", LocalDate.of(2100, 1, 10),
                deemed ? LocalDate.of(2100, 1, 10) : null, "209912", deemed, 1_000, 200, 800, 8L, null);
    }

    @Test
    void 조건부_갱신과_버전_제약과_확인_사유_복사() {
        long v1 = store.insert(ENTER, BIZ, "EARNED", "209912", "209912", 1, null, null, null, "it");
        store.replaceSources(ENTER, v1, List.of(src(10, 20, true), src(11, 21, false)));
        assertThat(store.sources(ENTER, v1)).extracting(Src::deemed).containsExactlyInAnyOrder(true, false);
        assertThat(store.sources(ENTER, v1)).extracting(Src::localTax).containsOnlyNulls();
        assertThat(store.sources(OTHER, v1)).isEmpty();

        assertThat(store.markClosed(ENTER, v1, 0, "it")).isZero();
        assertThat(store.markVerified(ENTER, v1, 0, "it")).isEqualTo(1);
        assertThat(store.touchDraft(ENTER, v1, 0, null, "it")).isZero();
        assertThat(store.markClosed(OTHER, v1, 1, "it")).isZero();
        assertThat(store.markClosed(ENTER, v1, 1, "a")).isEqualTo(1);
        assertThat(store.markClosed(ENTER, v1, 1, "b")).isZero();
        assertThat(store.header(ENTER, v1).closedBy()).isEqualTo("a");
        assertThat(store.header(OTHER, v1)).isNull();

        store.insertAck(ENTER, v1, "WHT_MISSING", 11, 21, "원천세 수정 예정(예시)", "it");
        assertThatThrownBy(() -> store.insertAck(ENTER, v1, "WHT_MISSING", 11, 21, "중복", "it"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> store.insert(ENTER, BIZ, "EARNED", "209912", "209912", 2, v1, null, null, "it"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> store.insert(ENTER, BIZ, "DAILY", "209912", "209912", 1, null, null, null, "it"))
                .isInstanceOf(DataIntegrityViolationException.class);
        long v2 = store.insert(ENTER, BIZ, "EARNED", "209912", "209912", 2, v1, "재확정(예시)", "소득자 추가 1명", "it2");
        store.copyAcks(ENTER, v1, v2, "it2");
        assertThat(store.acks(ENTER, v2)).singleElement().satisfies(a -> {
            assertThat(a.reason()).isEqualTo("원천세 수정 예정(예시)");
            assertThat(a.createdBy()).isEqualTo("it2");
        });
        assertThat(store.overlapping(ENTER, BIZ, "EARNED", "209907", "209912")).extracting(Header::versionNo)
                .containsExactly(1, 2);
        assertThat(store.headers(OTHER, "209901", "209912")).isEmpty();
        long ack = store.acks(ENTER, v2).get(0).ackId();
        assertThat(store.deleteAck(OTHER, v2, ack)).isZero();
        assertThat(store.deleteAck(ENTER, v2, ack)).isEqualTo(1);
        assertThat(store.lockSubmitter(ENTER, BIZ)).isTrue();
        assertThat(store.lockSubmitter(OTHER, BIZ)).isFalse();
    }

    @Test
    void 원천세는_최신_버전만_읽고_식별정보는_상태만_본다() {
        long w1 = whtStore.insertReport(ENTER, "S01", "MONTHLY", "209912", "209912", 1, null, null, null, "it");
        whtStore.replaceSources(ENTER, w1, List.of(new WithholdingReportStore.Src(10, 1, 20, null, null, "209912",
                LocalDate.of(2099, 12, 24), LocalDate.of(2099, 12, 24), 1_000, 0, 1_000, 0L, 0L, "EARNED")));
        long w2 = whtStore.insertReport(ENTER, "S01", "MONTHLY", "209912", "209912", 2, w1, "재확정(예시)", null, "it");
        whtStore.replaceSources(ENTER, w2, List.of(new WithholdingReportStore.Src(10, 2, 20, null, null, "209912",
                LocalDate.of(2099, 12, 24), LocalDate.of(2099, 12, 24), 1_200, 0, 1_200, 0L, 0L, "EARNED")));
        assertThat(store.whtSources(ENTER, "209912", "209912")).singleElement().satisfies(w -> {
            assertThat(w.reportId()).isEqualTo(w2);
            assertThat(w.gross()).isEqualTo(1_200);
            assertThat(w.status()).isEqualTo("DRAFT");
        });
        assertThat(store.whtSources(OTHER, "209912", "209912")).isEmpty();

        for (String no : List.of("S01-1903-561", "S01-1903-562", "S01-1903-563")) {
            jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                    + " job_description, hire_date, employment_type_code) VALUES (?, ?, 'S01', '예시간이', 'M',"
                    + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", ENTER, no);
        }
        List<Long> ids = jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? ORDER BY emp_no", Long.class,
                ENTER);
        // 가짜 암호문·해시(원문 없음). 000000 은 월·일이 0이라 형식 오류로 본다.
        jdbc.update("INSERT INTO emp_rrn (enter_cd, emp_id, rrn_enc, rrn_masked, rrn_hash, key_version, updated_by)"
                + " VALUES (?, ?, HEXTORAW('00'), '800101-*******', HEXTORAW(RPAD('A1', 64, '0')), 1, 'it')", ENTER,
                ids.get(0));
        jdbc.update("INSERT INTO emp_rrn (enter_cd, emp_id, rrn_enc, rrn_masked, rrn_hash, key_version, updated_by)"
                + " VALUES (?, ?, HEXTORAW('00'), '000000-*******', HEXTORAW(RPAD('B2', 64, '0')), 1, 'it')", ENTER,
                ids.get(1));
        assertThat(store.empInfos(ENTER, ids)).extracting(EmpInfo::idStatus)
                .containsExactlyInAnyOrder("OK", "INVALID", "MISSING");
        assertThat(store.empInfos(ENTER, ids)).allSatisfy(i -> assertThat(i.hireDate()).isEqualTo(LocalDate.of(1903, 1, 1)));
        assertThat(store.empInfos(OTHER, ids)).isEmpty();
    }
}
