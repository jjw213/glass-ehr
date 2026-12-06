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
 * Oracle 실DB에서 V076 작업 기간·이력(감사 기록) 제약과 잠금을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 귀속월은 가짜 값(2099년)이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class WorkPeriodOracleTest {

    private static final String ENTER = "C001";
    private static final YearMonth MONTH = YearMonth.of(2099, 7);
    private static final AuthUser HR = new AuthUser("T001", ENTER, ENTER, "it-hr", null, Set.of("ADMIN"),
            Set.of(Permission.ATTENDANCE_CLOSE, Permission.ATTENDANCE_CLOSE_REVERT), Set.of(), "127.0.0.1");

    @Autowired
    private WorkPeriodService service;

    @Autowired
    private WorkPeriodGuard guard;

    @Autowired
    private JdbcTemplate jdbc;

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
