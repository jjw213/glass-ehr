package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.payroll.WithholdingReportStore.Adj;
import com.glassehr.payroll.WithholdingReportStore.CycleGrant;
import com.glassehr.payroll.WithholdingReportStore.Header;
import com.glassehr.payroll.WithholdingReportStore.Src;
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
 * Oracle 실DB에서 #555 신고서 저장(V173): lock_no 조건부 갱신(오래된 화면·동시 마감 거부), 버전 제약, 사본·조정 복사,
 * 반기 승인 겹침, 법인 격리. 실행 조건 {@code ORACLE_IT=true}. 가짜 법인·2099년이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class WithholdingReportOracleTest {

    private static final String ENTER = "ZZWR1";
    private static final String OTHER = "ZZWR2";

    @Autowired private WithholdingReportStore store;
    @Autowired private JdbcTemplate jdbc;

    @BeforeEach
    void company() {
        for (String e : List.of(ENTER, OTHER)) {
            jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                    + " VALUES (?, 'IT 원천세 법인(예시)', ?, 'Y', 0, 'T001')", e, e.equals(ENTER) ? "0000005551" : "0000005552");
            jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'IT 본사(예시)')", e);
        }
    }

    @Test
    void 조건부_갱신으로_오래된_화면과_동시_마감을_거부한다() {
        long id = store.insertReport(ENTER, "S01", "MONTHLY", "209903", "209903", 1, null, null, null, "it");
        store.replaceSources(ENTER, id, List.of(new Src(10, 1, 20, null, null, "209903", LocalDate.of(2099, 3, 25),
                LocalDate.of(2099, 3, 25), 1_000, 0, 1_000, 0L, 0L, "EARNED"), new Src(11, 1, 20, null, null, "209903",
                LocalDate.of(2099, 3, 31), null, 500, 0, 500, null, null, "EARNED")));
        assertThat(store.sources(ENTER, id)).extracting(Src::incomeTax).containsExactly(0L, null);
        assertThat(store.sources(ENTER, id)).extracting(Src::incomeKind).containsOnly("EARNED");
        assertThat(store.sources(OTHER, id)).isEmpty();

        assertThat(store.markClosed(ENTER, id, 0, "it")).isZero(); // 검증 전 마감 불가
        assertThat(store.markVerified(ENTER, id, 0, "it")).isEqualTo(1);
        assertThat(store.touchDraft(ENTER, id, 0, null, "it")).isZero(); // 오래된 화면
        assertThat(store.markClosed(OTHER, id, 1, "it")).isZero(); // 다른 법인
        assertThat(store.markClosed(ENTER, id, 1, "a")).isEqualTo(1);
        assertThat(store.markClosed(ENTER, id, 1, "b")).isZero(); // 같은 화면의 두 번째 마감
        assertThat(store.touchDraft(ENTER, id, 2, null, "it")).isZero(); // 마감본 편집 불가
        Header h = store.header(ENTER, id);
        assertThat(h.status()).isEqualTo("CLOSED");
        assertThat(h.closedBy()).isEqualTo("a");
        assertThat(h.lockNo()).isEqualTo(2);
        assertThat(store.header(OTHER, id)).isNull();
        assertThat(store.lockSite(ENTER, "S01")).isTrue();
        assertThat(store.lockSite(ENTER, "S09")).isFalse();
    }

    @Test
    void 조정_편집으로_초안에_돌아가도_기존_차이_메모를_유지한다() {
        long id = store.insertReport(ENTER, "S01", "MONTHLY", "209903", "209903", 1, null, null, null, "it");
        assertThat(store.touchDraft(ENTER, id, 0, "추가 1건", "it")).isEqualTo(1);
        assertThat(store.markVerified(ENTER, id, 1, "it")).isEqualTo(1);
        assertThat(store.touchDraft(ENTER, id, 2, null, "it")).isEqualTo(1);
        Header h = store.header(ENTER, id);
        assertThat(h.diffNote()).isEqualTo("추가 1건");
        assertThat(h.status()).isEqualTo("DRAFT");
        assertThat(h.lockNo()).isEqualTo(3);
        assertThat(h.verifiedBy()).isNull();
        assertThat(h.verifiedAt()).isNull();
    }

    @Test
    void 수정_신고는_부모와_사유가_필요하고_조정을_잇는다() {
        long v1 = store.insertReport(ENTER, "S01", "MONTHLY", "209903", "209903", 1, null, null, null, "it");
        store.insertAdj(ENTER, v1, new Adj(0, "REFUND", -100, -10, "환급(예시)", "근거(예시)", null, null, null), "it");
        assertThatThrownBy(() -> store.insertReport(ENTER, "S01", "MONTHLY", "209903", "209903", 2, v1, null, null, "it"))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> store.insertReport(ENTER, "S01", "MONTHLY", "209903", "209903", 1, null, null, null, "it"))
                .isInstanceOf(DataIntegrityViolationException.class);
        long v2 = store.insertReport(ENTER, "S01", "MONTHLY", "209903", "209903", 2, v1, "재확정(예시)", "추가 1건", "it2");
        store.copyAdjustments(ENTER, v1, v2, "it2");
        assertThat(store.adjustments(ENTER, v2)).singleElement().satisfies(a -> {
            assertThat(a.basis()).isEqualTo("근거(예시)");
            assertThat(a.createdBy()).isEqualTo("it2");
        });
        assertThat(store.overlappingReports(ENTER, "S01", "209901", "209906")).extracting(Header::versionNo)
                .containsExactly(1, 2);
        assertThat(store.headers(OTHER, "209901", "209912")).isEmpty();
        long adj = store.adjustments(ENTER, v2).get(0).adjId();
        assertThat(store.deleteAdj(OTHER, v2, adj)).isZero();
        assertThat(store.deleteAdj(ENTER, v2, adj)).isEqualTo(1);
    }

    @Test
    void 반기_승인_겹침과_법인_격리() {
        store.insertGrant(ENTER, new CycleGrant(0, "S01", null, "APPROVED", "승인 통지서(예시)", LocalDate.of(2099, 1, 1),
                LocalDate.of(2099, 6, 30), true), "it");
        long id = store.grants(ENTER).get(0).cycleId();
        assertThat(store.grants(ENTER).get(0).clear()).isTrue();
        assertThat(store.overlappingGrants(ENTER, "S01", LocalDate.of(2099, 6, 30), null, null)).containsExactly(id);
        assertThat(store.overlappingGrants(ENTER, "S01", LocalDate.of(2099, 7, 1), null, null)).isEmpty();
        assertThat(store.overlappingGrants(ENTER, "S01", LocalDate.of(2099, 2, 1), null, id)).isEmpty();
        assertThat(store.grants(OTHER)).isEmpty();
        assertThat(store.grant(OTHER, id)).isNull();
        assertThat(store.deleteGrant(OTHER, id)).isZero();
        assertThatThrownBy(() -> store.insertGrant(ENTER, new CycleGrant(0, "S01", null, "OTHER", "x",
                LocalDate.of(2099, 7, 1), null, true), "it")).isInstanceOf(DataIntegrityViolationException.class);
        assertThat(store.deleteGrant(ENTER, id)).isEqualTo(1);
    }
}
