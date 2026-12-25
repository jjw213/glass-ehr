package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.Permission;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeService;
import com.glassehr.employee.RequestActor;
import com.glassehr.message.MessageDtos.MessageView;
import com.glassehr.message.MessageDtos.ThreadSummary;
import com.glassehr.message.MessageService;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Oracle 실DB에서 지원 전환 대상자 알림(#200, docs/support-login-design.md 5·6장)을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 시작 알림 즉시, 직접 종료·만료 자동 종료 각각 종료 알림 정확히 1건, 알림은 관리자–대상자 1:1 방에 관리자가 보낸 시스템 메시지라
 * 대상자가 답장하면 관리자에게 간다. 종료가 커밋된 뒤 알림을 넣으므로 테스트는 트랜잭션으로 감싸지 않고 직접 지운다.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class SupportLoginNoticeOracleTest {

    private static final String C = "C001";
    private static final String IP = "127.0.0.1";
    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, IP, C);

    @Autowired
    private SupportLoginService support;

    @Autowired
    private SupportLoginExpiryJob job;

    @Autowired
    private MessageService messages;

    @Autowired
    private EmployeeService employees;

    @Autowired
    private JdbcTemplate jdbc;

    private String subjectId;
    private String actorId;
    private long actorEmp;
    private long subjectEmp;

    private long employee(String name) {
        long id = employees.create(C, new EmployeeCreateRequest("S01", name, "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, LocalDate.of(1903, 1, 1), null, null, null, "REGULAR", 2400,
                null, null, null, null, "STAFF", null, null), HR).empId();
        // #445 입사 등록이 자동으로 만든 계정은 지운다: 이 테스트는 계정을 직접 만들고, '계정 없는 사원'을 센다.
        // (속성으로 끄면 Spring 테스트 컨텍스트가 하나 더 생겨 CI 에서 뒤 Oracle 테스트의 컨텍스트 로딩이 실패했다)
        employees.discardAutoAccountForImportUndo(C, id);
        return id;
    }

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        actorId = "it-sl-a-" + suffix;
        subjectId = "it-sl-s-" + suffix;
        actorEmp = employee("예시관리자알림");
        subjectEmp = employee("예시대상자알림");
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at, emp_id)"
                + " VALUES (?, ?, 'Y', ?, SYSTIMESTAMP, ?)", C, subjectId, LoginService.hash("Example-pw-200!"), subjectEmp);
    }

    @AfterEach
    void tearDown() {
        // 이 테스트의 두 사원은 새로 만든 사원이라 참여 방은 이 테스트가 만든 1:1 방뿐이다.
        List<Long> ids = jdbc.queryForList("SELECT DISTINCT thread_id FROM msg_thread_member WHERE enter_cd = ?"
                + " AND emp_id IN (?, ?)", Long.class, C, actorEmp, subjectEmp);
        for (Long t : ids) {
            jdbc.update("DELETE FROM msg_read WHERE enter_cd = ? AND thread_id = ?", C, t);
            jdbc.update("DELETE FROM msg_message WHERE enter_cd = ? AND thread_id = ?", C, t);
            jdbc.update("DELETE FROM msg_direct_thread WHERE enter_cd = ? AND thread_id = ?", C, t);
            jdbc.update("DELETE FROM msg_thread_member WHERE enter_cd = ? AND thread_id = ?", C, t);
            jdbc.update("DELETE FROM msg_thread WHERE enter_cd = ? AND thread_id = ?", C, t);
        }
        jdbc.update("DELETE FROM support_login_action WHERE enter_cd = ? AND subject_login_id = ?", C, subjectId);
        jdbc.update("DELETE FROM support_login_session WHERE enter_cd = ? AND subject_login_id = ?", C, subjectId);
        jdbc.update("DELETE FROM app_user WHERE enter_cd = ? AND login_id = ?", C, subjectId);
    }

    /** 관리자: 지원 전환 권한과 대상자보다 넓은 권한(관리자 역할 아님). */
    private AuthUser actor() {
        return new AuthUser("T001", C, C, actorId, actorEmp, Set.of("HR"), EnumSet.allOf(Permission.class), Set.of(), IP);
    }

    private static AuthUser as(String loginId, long empId) {
        return new AuthUser("T001", C, C, loginId, empId, Set.of("EMPLOYEE"), Set.of(), Set.of(), IP);
    }

    private String empNo(long empId) {
        return jdbc.queryForObject("SELECT emp_no FROM employee WHERE enter_cd = ? AND emp_id = ?", String.class, C, empId);
    }

    @Test
    void 검색은_계정_없는_사원과_퇴직자를_이유별로_세고_후보에_넣지_않는다() {
        long noAccount = employee("예시무계정검색");
        long retired = employee("예시퇴직검색");
        jdbc.update("UPDATE employee SET emp_status = 'RETIRED' WHERE enter_cd = ? AND emp_id = ?", C, retired);
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at, emp_id)"
                + " VALUES (?, ?, 'Y', ?, SYSTIMESTAMP, ?)", C, subjectId + "r", LoginService.hash("Example-pw-200!"), retired);
        try {
            SupportLoginService.CandidateResult a = support.candidates(actor(), empNo(noAccount), IP);
            assertThat(a.candidates()).noneMatch(c -> c.empId() == noAccount);
            assertThat(a.excluded()).anyMatch(x -> x.reason().equals("NO_ACCOUNT") && x.count() >= 1);

            SupportLoginService.CandidateResult r = support.candidates(actor(), empNo(retired), IP);
            assertThat(r.candidates()).noneMatch(c -> c.empId() == retired);
            assertThat(r.excluded()).anyMatch(x -> x.reason().equals("RETIRED") && x.count() >= 1);

            SupportLoginService.CandidateResult s = support.candidates(actor(), empNo(subjectEmp), IP);
            assertThat(s.candidates()).anyMatch(c -> c.loginId().equals(subjectId));
        } finally {
            jdbc.update("DELETE FROM app_user WHERE enter_cd = ? AND login_id = ?", C, subjectId + "r");
        }
    }

    private int notices(long supportId, String kind) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM msg_message WHERE enter_cd = ? AND ref_id = ? AND msg_kind = ?",
                Integer.class, C, supportId, kind);
    }

    private long directThread() {
        return jdbc.queryForObject("SELECT thread_id FROM msg_direct_thread WHERE enter_cd = ? AND emp_lo = ? AND emp_hi = ?",
                Long.class, C, Math.min(actorEmp, subjectEmp), Math.max(actorEmp, subjectEmp));
    }

    @Test
    void 직접_종료는_시작_알림과_종료_알림_1건씩_대상자_답장은_관리자에게_간다() {
        long id = support.start(actor(), subjectId, "휴가 신청 오류 확인 요청", IP).supportId();
        assertThat(notices(id, SupportLoginNotifier.KIND_START)).isEqualTo(1);

        support.end(C, id, SupportLoginService.END_MANUAL);
        support.end(C, id, SupportLoginService.END_MANUAL);
        assertThat(notices(id, SupportLoginNotifier.KIND_END)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT notice_message_id FROM support_login_session WHERE enter_cd = ? AND support_id = ?",
                Long.class, C, id)).isNotNull();

        // 알림 방은 관리자–대상자 두 명만 있는 1:1 방이고, 보낸 사람은 관리자다.
        long thread = directThread();
        assertThat(jdbc.queryForList("SELECT emp_id FROM msg_thread_member WHERE enter_cd = ? AND thread_id = ?", Long.class,
                C, thread)).containsExactlyInAnyOrder(actorEmp, subjectEmp);
        List<MessageView> seen = messages.messages(as(subjectId, subjectEmp), thread, null, null).messages();
        assertThat(seen).extracting(MessageView::kind)
                .containsExactly(SupportLoginNotifier.KIND_START, SupportLoginNotifier.KIND_END);
        assertThat(seen).allSatisfy(m -> {
            assertThat(m.senderEmpId()).isEqualTo(actorEmp);
            assertThat(m.mine()).isFalse();
        });
        assertThat(seen.get(1).text()).contains("직접 종료").contains("/me/account-access/" + id);

        // 대상자가 그 방에서 답장하면 관리자의 대화방 목록에 안 읽은 메시지로 온다.
        MessageView reply = messages.send(as(subjectId, subjectEmp), thread, "확인했어요");
        assertThat(reply.kind()).isEqualTo("USER");
        ThreadSummary forActor = messages.threads(as(actorId, actorEmp)).stream().filter(t -> t.id() == thread)
                .findFirst().orElseThrow();
        assertThat(forActor.preview()).isEqualTo("확인했어요");
        assertThat(forActor.unread()).isGreaterThanOrEqualTo(1);

        // 다음 전환은 같은 1:1 방을 다시 쓴다.
        long second = support.start(actor(), subjectId, "근태 화면 문의 다시 확인", IP).supportId();
        support.end(C, second, SupportLoginService.END_MANUAL);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM msg_message WHERE enter_cd = ? AND ref_id = ?", Integer.class,
                C, second)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM msg_direct_thread WHERE enter_cd = ? AND thread_id = ?",
                Integer.class, C, thread)).isEqualTo(1);
        assertThat(directThread()).isEqualTo(thread);
    }

    @Test
    void 만료는_요청이_없어도_예약_작업이_끝내고_종료_알림_1건() {
        long id = support.start(actor(), subjectId, "급여명세서 화면 문의 확인", IP).supportId();
        jdbc.update("UPDATE support_login_session SET started_at = SYSTIMESTAMP - INTERVAL '31' MINUTE,"
                + " expires_at = SYSTIMESTAMP - INTERVAL '1' MINUTE WHERE enter_cd = ? AND support_id = ?", C, id);

        job.run();
        job.run();
        assertThat(jdbc.queryForObject("SELECT end_reason FROM support_login_session WHERE enter_cd = ? AND support_id = ?",
                String.class, C, id)).isEqualTo(SupportLoginService.END_EXPIRED);
        assertThat(notices(id, SupportLoginNotifier.KIND_END)).isEqualTo(1);
        // 이미 끝났으니 관리자 쪽 종료 요청이 와도 다시 알리지 않는다.
        support.end(C, id, SupportLoginService.END_MANUAL);
        assertThat(notices(id, SupportLoginNotifier.KIND_END)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT body FROM msg_message WHERE enter_cd = ? AND ref_id = ? AND msg_kind = ?",
                String.class, C, id, SupportLoginNotifier.KIND_END)).contains("분 경과 자동 종료");
    }

    @Test
    void 알림이_빠진_종료_전환은_예약_작업이_다시_알린다() {
        long id = support.start(actor(), subjectId, "알림 재시도 확인 요청", IP).supportId();
        // 알림 없이 끝난 상태를 만든다(알림 실패 흉내).
        jdbc.update("UPDATE support_login_session SET ended_at = SYSTIMESTAMP, end_reason = 'LOGOUT'"
                + " WHERE enter_cd = ? AND support_id = ?", C, id);
        assertThat(notices(id, SupportLoginNotifier.KIND_END)).isZero();

        job.run();
        assertThat(notices(id, SupportLoginNotifier.KIND_END)).isEqualTo(1);
    }
}
