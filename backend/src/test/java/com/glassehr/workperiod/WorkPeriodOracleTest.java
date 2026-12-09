package com.glassehr.workperiod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import java.time.YearMonth;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 V077 작업 기간·이력(감사 기록) 제약과 잠금을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 귀속월은 가짜 값(2099년)이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class WorkPeriodOracleTest {

    /**
     * 사원이 없는 가짜 법인. C001 에는 사원이 있어 근태 마감(#39)이 2099년 법령 기준값으로 다시 집계하려 하는데,
     * 이 테스트는 잠금·이력만 본다(기준값 시드는 통합 테스트 DB에 넣지 않는다).
     */
    private static final String ENTER = "ZZWP1";
    private static final YearMonth MONTH = YearMonth.of(2099, 7);
    private static final AuthUser HR = new AuthUser("T001", ENTER, ENTER, "it-hr", null, Set.of("ADMIN"),
            Set.of(Permission.ATTENDANCE_CLOSE, Permission.ATTENDANCE_CLOSE_REVERT), Set.of(), "127.0.0.1");

    @Autowired
    private WorkPeriodService service;

    @Autowired
    private WorkPeriodGuard guard;

    @Autowired
    private JdbcTemplate jdbc;

    @org.junit.jupiter.api.BeforeEach
    void company() {
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, 'IT 작업기간 법인(예시)', '0000000197', 'Y', 0, 'T001')", ENTER);
    }

    @Test
    void 마감하면_잠기고_되돌리기는_사유와_수행자를_이력에_남긴다() {
        WorkPeriodKind att = WorkPeriodKind.ATTENDANCE_MONTH;
        service.advance(HR, att, MONTH, "OPEN");
        service.advance(HR, att, MONTH, "REVIEW");
        assertThatThrownBy(() -> guard.requireOpen(ENTER, att, MONTH))
                .isInstanceOf(WorkPeriodException.class)
                .satisfies(e -> assertThat(((WorkPeriodException) e).status()).isEqualTo(HttpStatus.CONFLICT));

        var view = service.revert(HR, att, MONTH, "CLOSED", "출근 누락 정정");
        assertThat(view.stage()).isEqualTo("REVIEW");
        assertThat(view.locked()).isFalse();
        guard.requireOpen(ENTER, att, MONTH);

        assertThat(view.history()).extracting(WorkPeriodStore.HistRow::action)
                .containsExactly("ADVANCE", "ADVANCE", "REVERT");
        Map<String, Object> audit = jdbc.queryForMap("SELECT from_stage, to_stage, reason, actor_login_id"
                + " FROM work_period_hist WHERE enter_cd = ? AND period_kind = ? AND period_month = '209907'"
                + " AND action = 'REVERT'", ENTER, att.name());
        assertThat(audit).containsEntry("FROM_STAGE", "CLOSED").containsEntry("TO_STAGE", "REVIEW")
                .containsEntry("REASON", "출근 누락 정정").containsEntry("ACTOR_LOGIN_ID", "it-hr");
    }

    @Test
    void 사유_없는_되돌리기_이력은_DB가_거부한다() {
        service.advance(HR, WorkPeriodKind.ATTENDANCE_MONTH, MONTH, "OPEN");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO work_period_hist (enter_cd, period_kind, period_month,"
                + " action, from_stage, to_stage, actor_login_id) VALUES (?, 'ATTENDANCE_MONTH', '209907', 'REVERT',"
                + " 'REVIEW', 'OPEN', 'it-hr')", ENTER)).isInstanceOf(DataIntegrityViolationException.class);
    }
}
