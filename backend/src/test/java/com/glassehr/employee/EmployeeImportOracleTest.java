package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.NotConfirmableException;
import com.glassehr.dataimport.ImportCsv;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 데이터 가져오기 공통 부품(#206) 완료 기준을 Oracle 실DB 로 본다: 오류 행이 하나라도 있으면 확정되지 않고,
 * 확정한 묶음을 되돌리면 사원·주민등록번호 행이 가져오기 전과 같아진다. 실행 조건: {@code ORACLE_IT=true}.
 * 값은 모두 명백한 가짜 값(1900년대 날짜, 0으로 채운 주민등록번호)이고 끝나면 지운다.
 * 암호화 키는 테스트 전용 고정값(운영 키 아님)이다.
 */
@SpringBootTest(properties = {
        "glassehr.rrn.enc-keys=1:AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=",
        "glassehr.rrn.current-key-version=1",
        "glassehr.rrn.hmac-key=CQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQkJCQk="})
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class EmployeeImportOracleTest {

    private static final String A = "C001";
    private static final String NAME_PREFIX = "예시가져오기IT";
    private static final RequestActor HR = new RequestActor("it-import", RequestActor.Role.HR, "127.0.0.1", A);
    private static final String HEADER = new String(ImportCsv.template(EmployeeImportTarget.COLUMNS),
            StandardCharsets.UTF_8).replace("﻿", "").lines().findFirst().orElseThrow();

    @Autowired
    private DataImportService imports;

    @Autowired
    private EmployeeImportTarget target;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EmployeeService employeeService;

    @AfterEach
    void tearDown() {
        // #445 테스트가 중간에 실패해도 자동 계정이 남아 사원 삭제가 FK 로 막히지 않게 먼저 지운다.
        for (long id : jdbc.queryForList("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_name LIKE ?",
                Long.class, A, NAME_PREFIX + "%")) {
            jdbc.update("UPDATE app_user SET password_hash = NULL, password_changed_at = NULL"
                    + " WHERE enter_cd = ? AND emp_id = ?", A, id);
            employeeService.discardAutoAccountForImportUndo(A, id);
        }
        jdbc.update("DELETE FROM import_batch_item WHERE batch_id IN (SELECT batch_id FROM import_batch WHERE created_by = ?)",
                HR.actorId());
        jdbc.update("DELETE FROM import_batch WHERE created_by = ?", HR.actorId());
        jdbc.update("DELETE FROM emp_rrn WHERE emp_id IN (SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_name LIKE ?)",
                A, NAME_PREFIX + "%");
        jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_name LIKE ?", A, NAME_PREFIX + "%");
    }

    /** 양식 열 순서: 사업장,성명,성별,생년월일,주소,이력,종사업무,직군,입사일,갱신일,계약시작,계약종료,고용형태,주소정,근무지,고용메모,기타,부서,직급,직책,주민 */
    private static String row(String name, String type, String rrn) {
        return String.join(",", "S01", NAME_PREFIX + name, "M", "1880-01-01", "\"가상시 예시구, 샘플로 0\"", "", "시험", "",
                "1903-03-02", "", "", "", type, "2400", "", "", "", "", "STAFF", "", rrn);
    }

    private static byte[] file(String... rows) {
        return ("﻿" + HEADER + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private int employees() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE enter_cd = ?", Integer.class, A);
    }

    private int rrnRows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM emp_rrn r JOIN employee e ON e.emp_id = r.emp_id"
                + " WHERE e.enter_cd = ?", Integer.class, A);
    }

    @Test
    void 오류_행이_하나라도_있으면_확정되지_않는다() {
        int before = employees();
        byte[] f = file(row("일", "REGULAR", ""), row("이", "NOPE_IT", ""));
        assertThat(imports.preview(target, A, f).confirmable()).isFalse();
        assertThatThrownBy(() -> imports.confirm(target, A, f, "it.csv", HR)).isInstanceOf(NotConfirmableException.class);
        assertThat(employees()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM import_batch WHERE created_by = ?", Integer.class,
                HR.actorId())).isZero();
    }

    @Test
    void 확정한_묶음을_되돌리면_가져오기_전과_같다() {
        int empBefore = employees();
        int rrnBefore = rrnRows();

        Confirmed c = imports.confirm(target, A, file(row("일", "REGULAR", "000000-0000031"), row("이", "REGULAR", "")),
                "it.csv", HR);
        assertThat(c.created()).isEqualTo(2);
        assertThat(employees()).isEqualTo(empBefore + 2);
        assertThat(rrnRows()).isEqualTo(rrnBefore + 1);
        List<Long> ids = jdbc.queryForList("SELECT ref_id FROM import_batch_item WHERE enter_cd = ? AND batch_id = ?"
                + " ORDER BY seq", Long.class, A, c.batchId());
        assertThat(ids).hasSize(2);
        // #346 매일 연차 배치가 입사 전 사원에게도 반영 결과(SKIPPED)를 남겨도 되돌리기는 막히지 않는다.
        for (long id : ids) {
            jdbc.update("INSERT INTO annual_leave_sync_result (enter_cd, emp_id, run_date, status, updated_by)"
                    + " VALUES (?, ?, TRUNC(SYSDATE), 'SKIPPED', 'annual-leave-batch')", A, id);
        }

        // 다른 법인 세션으로는 이 묶음이 없는 것과 같다(404).
        assertThatThrownBy(() -> imports.undo(target, "ZZNONE", c.batchId(), HR))
                .isInstanceOfSatisfying(DataImportException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));

        // #445 기본 설정(자동 만들기 켬)이면 가져온 사원마다 계정이 자동으로 생긴다. 쓰기 전이면 되돌리기가 함께 지운다.
        for (long id : ids) {
            assertThat(accounts(id)).isEqualTo(1);
        }

        assertThat(imports.undo(target, A, c.batchId(), HR).status()).isEqualTo("UNDONE");
        assertThat(employees()).isEqualTo(empBefore);
        assertThat(rrnRows()).isEqualTo(rrnBefore);
        for (long id : ids) {
            assertThat(accounts(id)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE emp_id = ?", Integer.class, id)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM annual_leave_sync_result WHERE emp_id = ?",
                    Integer.class, id)).isZero();
        }
        // 두 번 되돌릴 수 없다.
        assertThatThrownBy(() -> imports.undo(target, A, c.batchId(), HR))
                .isInstanceOfSatisfying(DataImportException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 자동_계정에_비밀번호를_정했으면_되돌리지_않는다() {
        int empBefore = employees();
        Confirmed c = imports.confirm(target, A, file(row("삼", "REGULAR", "")), "it.csv", HR);
        long id = jdbc.queryForObject("SELECT ref_id FROM import_batch_item WHERE enter_cd = ? AND batch_id = ?",
                Long.class, A, c.batchId());
        // 본인이 첫 비밀번호를 정한 계정은 이미 쓰인 계정이라 지우지 않는다(#445).
        // ck_app_user_pw_changed: 비밀번호가 있으면 변경 시각도 있어야 한다.
        // ck_app_user_pw_hash: BCrypt 형식이어야 한다(가짜 값).
        jdbc.update("UPDATE app_user SET password_hash = '$2a$10$fakefakefakefake'"
                + ", password_changed_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND emp_id = ?", A, id);

        assertThatThrownBy(() -> imports.undo(target, A, c.batchId(), HR))
                .isInstanceOfSatisfying(DataImportException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        assertThat(accounts(id)).isEqualTo(1);
        assertThat(employees()).isEqualTo(empBefore + 1);

        // 정리: 비밀번호를 지우면 쓰지 않은 자동 계정이라 되돌릴 수 있다.
        jdbc.update("UPDATE app_user SET password_hash = NULL, password_changed_at = NULL"
                + " WHERE enter_cd = ? AND emp_id = ?", A, id);
        assertThat(imports.undo(target, A, c.batchId(), HR).status()).isEqualTo("UNDONE");
        assertThat(accounts(id)).isZero();
        assertThat(employees()).isEqualTo(empBefore);
    }

    @Test
    void SSO로_로그인한_자동_계정은_비밀번호가_없어도_되돌리지_않는다() {
        int empBefore = employees();
        Confirmed c = imports.confirm(target, A, file(row("사", "REGULAR", "")), "it.csv", HR);
        long id = jdbc.queryForObject("SELECT ref_id FROM import_batch_item WHERE enter_cd = ? AND batch_id = ?",
                Long.class, A, c.batchId());
        String loginId = jdbc.queryForObject("SELECT login_id FROM app_user WHERE enter_cd = ? AND emp_id = ?",
                String.class, A, id);
        // SSO 강제 계정은 비밀번호 없이 로그인한다. 로그인 성공 기록이 있으면 쓴 계정이다(#445 리뷰).
        jdbc.update("INSERT INTO login_access_log (login_id, event_code, client_ip, occurred_at, enter_cd, auth_method)"
                + " VALUES (?, 'LOGIN_SUCCESS', '127.0.0.1', SYSTIMESTAMP, ?, 'SSO')", loginId, A);
        try {
            assertThatThrownBy(() -> imports.undo(target, A, c.batchId(), HR))
                    .isInstanceOfSatisfying(DataImportException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
            assertThat(accounts(id)).isEqualTo(1);
            assertThat(employees()).isEqualTo(empBefore + 1);
        } finally {
            jdbc.update("DELETE FROM login_access_log WHERE enter_cd = ? AND login_id = ?", A, loginId);
        }
        // 정리: 기록이 없으면 쓰지 않은 자동 계정이라 되돌릴 수 있다.
        assertThat(imports.undo(target, A, c.batchId(), HR).status()).isEqualTo("UNDONE");
        assertThat(accounts(id)).isZero();
    }

    private int accounts(long empId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE enter_cd = ? AND emp_id = ?", Integer.class, A,
                empId);
    }
}
