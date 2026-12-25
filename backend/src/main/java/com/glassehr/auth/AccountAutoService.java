package com.glassehr.auth;

import com.glassehr.menu.MenuChangeLog;
import com.glassehr.message.MessageRepository;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 입사 때 로그인 계정 자동 만들기·퇴직 때 자동 막기(#445). 법인 설정(회사 설정 &gt; 인사)으로 켜고 끈다.
 * <ul>
 *   <li>만들기({@link #onHired}): 입사 발령 확정·인사정보 신규 등록 때. 설정 {@link EnterSettingKey#HR_ACCOUNT_AUTO_CREATE}
 *       이 꺼졌거나, 그 사원 계정이 이미 있거나, 퇴직자면 건너뛴다. 아이디는 {@link EnterSettingKey#HR_ACCOUNT_LOGIN_ID_RULE}
 *       (사번 / 회사 이메일 앞부분 — 이메일이 없으면 사번). 아이디가 이미 쓰이거나 쓸 수 없으면 만들지 않고 담당자에게 알린다.
 *       입사일이 오늘 뒤면 사용 안 함(BEFORE_HIRE)으로 만들고 입사일에 {@link #reconcile}이 켠다.</li>
 *   <li>첫 비밀번호 안내는 계정 관리 화면(#444)과 같은 경로: SSO 강제면 안내 없음, 회사 이메일·메일 발송이 되면 설정 링크
 *       메일(트랜잭션이 끝난 뒤 발송), 아니면 비밀번호 없이 두고 담당자(인사 역할)에게 '첫 비밀번호 안내 필요' 메시지 —
 *       담당자가 계정 관리 화면의 비밀번호 초기화로 임시 비밀번호를 준다. 비밀번호·토큰은 여기서 남기지 않는다.</li>
 *   <li>맞추기({@link #reconcile}): 발령 확정 뒤와 매일 발령 반영 뒤({@code AppointmentDailySync}). 퇴직 발령은 발령일부터,
 *       발령 없는 퇴직일은 다음 날부터 재직상태가 퇴직이 된다(AppointmentHistory) — 퇴직 발령일 당일은 계정을 막지 않는다.
 *       퇴직이면 설정 {@link EnterSettingKey#HR_ACCOUNT_RETIRE_ACTION}
 *       = 0 일 때 사용 중지(RETIRED)하고 세션을 끊는다. 퇴직으로 막힌 계정은 복직·재입사·퇴직 취소로 재직 상태가 되면 다시 켠다
 *       (새 사번 재입사는 새 사원이라 {@link #onHired}가 새 계정을 만든다). 관리자가 직접 바꾼 계정은 건드리지 않는다 —
 *       퇴직으로 막힌 계정을 관리자가 다시 사용하면 retire_keep_yn = Y 로 남겨 다시 막지 않는다. 발령 없이 퇴직 처리 화면에서
 *       퇴직일만 기록한 사원도 퇴직일 다음 날부터 퇴직으로 본다.</li>
 *   <li>변경은 {@link MenuChangeLog}(APP_USER)에 주체 SYSTEM 으로 남긴다.</li>
 * </ul>
 */
@Service
public class AccountAutoService {

    private static final Logger log = LoggerFactory.getLogger(AccountAutoService.class);
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final String BEFORE_HIRE = "BEFORE_HIRE";
    static final String RETIRED = "RETIRED";
    static final String SYSTEM_ACTOR = "SYSTEM";
    static final String MSG_KIND = "ACCOUNT_NOTICE";

    public enum Outcome { CREATED, CREATED_BEFORE_HIRE, OFF, EXISTS, RETIRED_EMP, LOGIN_ID_TAKEN }

    record Emp(long empId, String empNo, String empName, String status, LocalDate hireDate, String workEmail,
            LocalDate retireDate) {
    }

    private record Account(String loginId, boolean active, String blockCode, boolean retireKeep) {
    }

    private static final String ACCOUNT_COLS = "u.login_id, u.active_yn, u.auto_block_code, u.retire_keep_yn";
    private static final org.springframework.jdbc.core.RowMapper<Account> ACCOUNT = (rs, i) -> new Account(
            rs.getString(1), "Y".equals(rs.getString(2)), rs.getString(3), "Y".equals(rs.getString(4)));

    /** 감사 기록 값. 비밀번호·토큰·메일 주소 없음. */
    record AutoSnap(String loginId, Long empId, boolean active, String reason) {
    }

    private final JdbcTemplate jdbc;
    private final AppUserRepository users;
    private final EnterSettingService settings;
    private final PasswordResetService resets;
    private final PasswordResetMailer mailer;
    private final MessageRepository messages;
    private final MenuChangeLog changes;
    /** 마지막 그룹 관리자 보호. TenantRoleService → 조직 → 발령 → 이 서비스로 이어지는 순환을 피하려고 쓸 때 꺼낸다. */
    private final ObjectProvider<TenantRoleService> roles;
    private final ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions;
    private final Clock clock;

    @Autowired
    public AccountAutoService(JdbcTemplate jdbc, AppUserRepository users, EnterSettingService settings,
            PasswordResetService resets, PasswordResetMailer mailer, MessageRepository messages, MenuChangeLog changes,
            ObjectProvider<TenantRoleService> roles,
            ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions) {
        this(jdbc, users, settings, resets, mailer, messages, changes, roles, sessions, Clock.system(SEOUL));
    }

    AccountAutoService(JdbcTemplate jdbc, AppUserRepository users, EnterSettingService settings,
            PasswordResetService resets, PasswordResetMailer mailer, MessageRepository messages, MenuChangeLog changes,
            ObjectProvider<TenantRoleService> roles,
            ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> sessions, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.settings = settings;
        this.resets = resets;
        this.mailer = mailer;
        this.messages = messages;
        this.changes = changes;
        this.roles = roles;
        this.sessions = sessions;
        this.clock = clock.withZone(SEOUL);
    }

    /** 입사(발령 확정·신규 등록) 때 계정을 자동으로 만든다. 호출자 트랜잭션 안에서 부른다. */
    @Transactional
    public Outcome onHired(String enterCd, long empId) {
        if (settings.valueToday(enterCd, EnterSettingKey.HR_ACCOUNT_AUTO_CREATE) != 1) {
            return Outcome.OFF;
        }
        Optional<Emp> found = employee(enterCd, empId);
        if (found.isEmpty() || RETIRED.equals(found.get().status())) {
            return Outcome.RETIRED_EMP;
        }
        Emp e = found.get();
        if (account(enterCd, empId).isPresent()) {
            return Outcome.EXISTS;
        }
        String loginId = loginId(enterCd, e);
        if (loginId == null || users.find(enterCd, loginId).isPresent()) {
            notifyManagers(enterCd, e, "[로그인 계정 자동 만들기 못 함] " + e.empName() + "(" + e.empNo()
                    + ")의 아이디로 쓸 값" + (loginId == null ? "이 올바르지 않아" : "(" + loginId + ")을 이미 다른 계정이 써서")
                    + " 계정을 자동으로 만들지 못했어요. 시스템관리 > 로그인 계정에서 다른 아이디로 만들어 주세요.");
            return Outcome.LOGIN_ID_TAKEN;
        }
        LocalDate today = LocalDate.now(clock);
        boolean beforeHire = e.hireDate().isAfter(today);
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, emp_id, active_yn, password_must_change_yn,"
                + " auto_created_yn, auto_block_code) VALUES (?, ?, ?, ?, 'N', 'Y', ?)", enterCd, loginId, empId,
                beforeHire ? "N" : "Y", beforeHire ? BEFORE_HIRE : null);
        record(enterCd, loginId, null, new AutoSnap(loginId, empId, !beforeHire, beforeHire ? BEFORE_HIRE : "HIRE"));
        if (beforeHire) {
            return Outcome.CREATED_BEFORE_HIRE;
        }
        firstPassword(enterCd, e, loginId);
        return Outcome.CREATED;
    }

    /**
     * 사원 가져오기 되돌리기(#445 리뷰)에서 입사 등록이 자동으로 만든 계정과 그 안내만 지운다. 호출자 트랜잭션 안에서 부른다.
     * 자동으로 만들었고(auto_created_yn = Y) 아직 비밀번호가 정해지지 않았고 역할이 없는 계정만 지운다 — 본인이 비밀번호를
     * 정했거나 관리자가 역할을 준 계정은 남겨 두어 사원 삭제가 FK 로 막히게 한다(되돌리기 거부).
     * 첫 비밀번호 안내 토큰·요청과 담당자 안내 대화방(그 사원의 계정 안내 메시지만 있는 방)도 함께 지운다.
     * 감사 기록(menu_perm_change_log)은 남기고 삭제도 SYSTEM 주체로 기록한다.
     */
    @Transactional
    public void discardForImportUndo(String enterCd, long empId) {
        List<Account> autos = jdbc.query("SELECT " + ACCOUNT_COLS + " FROM app_user u"
                + " WHERE u.enter_cd = ? AND u.emp_id = ? AND u.auto_created_yn = 'Y' AND u.password_hash IS NULL"
                + " AND NOT EXISTS (SELECT 1 FROM app_user_role r WHERE r.enter_cd = u.enter_cd AND r.login_id = u.login_id)"
                // SSO 강제 계정은 비밀번호 없이 로그인하므로 로그인 성공 기록이 있으면 쓴 계정으로 본다(#445 리뷰)
                + " AND NOT EXISTS (SELECT 1 FROM login_access_log l WHERE l.enter_cd = u.enter_cd"
                + " AND l.login_id = u.login_id AND l.event_code = 'LOGIN_SUCCESS')"
                + " FOR UPDATE", ACCOUNT, enterCd, empId);
        for (Account a : autos) {
            jdbc.update("DELETE FROM password_reset_token WHERE enter_cd = ? AND login_id = ?", enterCd, a.loginId());
            jdbc.update("DELETE FROM password_reset_request WHERE enter_cd = ? AND login_id = ?", enterCd, a.loginId());
            jdbc.update("DELETE FROM app_user WHERE enter_cd = ? AND login_id = ?", enterCd, a.loginId());
            record(enterCd, a.loginId(), new AutoSnap(a.loginId(), empId, a.active(), a.blockCode()), null);
        }
        List<Long> threads = jdbc.queryForList("SELECT m.thread_id FROM msg_thread_member m WHERE m.enter_cd = ?"
                + " AND m.emp_id = ? AND EXISTS (SELECT 1 FROM msg_message x WHERE x.enter_cd = m.enter_cd"
                + " AND x.thread_id = m.thread_id AND x.msg_kind = ? AND x.ref_id = ?)"
                + " AND NOT EXISTS (SELECT 1 FROM msg_message x WHERE x.enter_cd = m.enter_cd AND x.thread_id = m.thread_id"
                + " AND (x.msg_kind <> ? OR x.ref_id IS NULL OR x.ref_id <> ?))",
                Long.class, enterCd, empId, MSG_KIND, empId, MSG_KIND, empId);
        for (Long t : threads) {
            jdbc.update("DELETE FROM msg_read WHERE enter_cd = ? AND thread_id = ?", enterCd, t);
            jdbc.update("DELETE FROM msg_message WHERE enter_cd = ? AND thread_id = ?", enterCd, t);
            jdbc.update("DELETE FROM msg_direct_thread WHERE enter_cd = ? AND thread_id = ?", enterCd, t);
            jdbc.update("DELETE FROM msg_thread_member WHERE enter_cd = ? AND thread_id = ?", enterCd, t);
            jdbc.update("DELETE FROM msg_thread WHERE enter_cd = ? AND thread_id = ?", enterCd, t);
        }
    }

    /**
     * 사원 계정을 지금 재직 상태에 맞춘다(입사일 도래 사용, 퇴직 사용 중지·세션 종료, 복직·재입사 다시 사용).
     *
     * @return 바꿨으면 true
     */
    @Transactional
    public boolean reconcile(String enterCd, long empId) {
        Optional<Emp> found = employee(enterCd, empId);
        if (found.isEmpty()) {
            return false;
        }
        Emp e = found.get();
        LocalDate today = LocalDate.now(clock);
        // 퇴직 처리 화면(RetirementService)은 퇴직일만 기록하고 재직상태는 바꾸지 않는다. 확정 발령 이력이 있으면
        // AppointmentHistory.stateOn 이 마지막 발령 상태(재직)를 돌려주므로 퇴직일 다음 날부터는 퇴직일로도 퇴직으로 본다
        // (HrStatsService 와 같은 기준, #445 리뷰). 퇴직일 뒤로는 발령할 수 없어 복직으로 다시 재직이 될 수 없다.
        boolean retiredByDate = e.retireDate() != null && e.retireDate().isBefore(today);
        boolean retired = RETIRED.equals(e.status()) || retiredByDate;
        String tenantId = null;
        if (retired) {
            // 마지막 그룹 관리자 검사가 계정 사용 중지·역할 회수와 엇갈리지 않게 같은 고객사 행으로 직렬화한다(#445 리뷰).
            // 그쪽과 같은 순서(고객사 → 계정)로 잠가 교착을 피한다.
            tenantId = tenantOf(enterCd);
            if (tenantId != null) {
                roles.getObject().lockTenant(tenantId);
            }
        }
        Optional<Account> acc = accountForUpdate(enterCd, empId);
        if (acc.isEmpty()) {
            return false;
        }
        Account a = acc.get();
        if (!retired && a.retireKeep()) {
            // 다시 재직이 되면 관리자의 '퇴직자 계정 유지' 결정은 끝난다 — 다음 퇴직 때는 다시 자동으로 막는다.
            jdbc.update("UPDATE app_user SET retire_keep_yn = 'N' WHERE enter_cd = ? AND login_id = ?", enterCd,
                    a.loginId());
        }
        if (BEFORE_HIRE.equals(a.blockCode()) && !retired && !e.hireDate().isAfter(today)) {
            setActive(enterCd, a, empId, true, null, "HIRE_DATE");
            firstPassword(enterCd, e, a.loginId());
            return true;
        }
        if (RETIRED.equals(a.blockCode()) && !retired) {
            setActive(enterCd, a, empId, true, null, "REHIRED");
            return true;
        }
        // 퇴직 발령은 발령일부터 재직상태가 RETIRED 지만, 설정('퇴직일 다음 날 사용 중지')대로 발령일 당일은 막지 않고
        // 다음 날 매일 반영이 막는다(#445 리뷰). 관리자가 퇴직으로 막힌 계정을 다시 사용으로 바꿨으면(retire_keep_yn)
        // 관리자 결정이 우선이라 막지 않는다.
        if (retired && a.active() && !a.retireKeep()
                && (retiredByDate || !retirementEffectiveToday(enterCd, empId, today))
                && settings.valueToday(enterCd, EnterSettingKey.HR_ACCOUNT_RETIRE_ACTION) == 0) {
            if (lastGroupAdmin(tenantId, enterCd, a.loginId())) {
                // 마지막 그룹 관리자를 막으면 고객사에서 계정·역할을 관리할 수 없게 된다. 계정 사용 중지·역할 회수와 같은 규칙
                // (TenantRoleService.otherActiveGroupAdmins)으로 막지 않고, 다른 계정에 그룹 관리자를 주도록 안내한다.
                log.warn("퇴직자 계정이 마지막 그룹 관리자라 자동으로 막지 않았어요 enterCd={} empId={}", enterCd, empId);
                lastAdminNotice(enterCd, e, a.loginId());
                return false;
            }
            setActive(enterCd, a, empId, false, RETIRED, RETIRED);
            afterCommit(() -> AdminPasswordResetController.endSessions(sessions, enterCd, a.loginId()));
            return true;
        }
        return false;
    }

    /** 그룹 관리자 역할이 있고, 그 계정을 빼면 고객사에 사용 중 그룹 관리자가 없는지. 호출자가 고객사 행을 잠근다. */
    private boolean lastGroupAdmin(String tenantId, String enterCd, String loginId) {
        Integer mine = jdbc.queryForObject("SELECT COUNT(*) FROM app_user_role WHERE enter_cd = ? AND login_id = ?"
                + " AND role_code = ?", Integer.class, enterCd, loginId, AuthUser.ROLE_GROUP_ADMIN);
        return mine != null && mine > 0
                && (tenantId == null || roles.getObject().otherActiveGroupAdmins(tenantId, enterCd, loginId) == 0);
    }

    static final String LAST_ADMIN_PREFIX = "[퇴직자 계정 자동 막기 보류]";

    /** 마지막 그룹 관리자라 막지 못했다는 안내. 매일 반영이 같은 안내를 되풀이하지 않게 이미 남겼으면 보내지 않는다. */
    private void lastAdminNotice(String enterCd, Emp e, String loginId) {
        Integer sent = jdbc.queryForObject("SELECT COUNT(*) FROM msg_message WHERE enter_cd = ? AND msg_kind = ?"
                + " AND ref_id = ? AND body LIKE ?", Integer.class, enterCd, MSG_KIND, e.empId(), LAST_ADMIN_PREFIX + "%");
        if (sent != null && sent > 0) {
            return;
        }
        notifyManagers(enterCd, e, LAST_ADMIN_PREFIX + " " + e.empName() + "(" + e.empNo() + ")은 퇴직했지만 로그인 계정(아이디 "
                + loginId + ")이 고객사의 마지막 그룹 관리자라 자동으로 사용 중지하지 않았어요. 시스템관리 > 로그인 계정에서 "
                + "다른 계정에 그룹 관리자를 준 뒤 이 계정을 사용 중지해 주세요.");
    }

    private void setActive(String enterCd, Account a, long empId, boolean active, String block, String reason) {
        jdbc.update("UPDATE app_user SET active_yn = ?, auto_block_code = ? WHERE enter_cd = ? AND login_id = ?",
                active ? "Y" : "N", block, enterCd, a.loginId());
        record(enterCd, a.loginId(), new AutoSnap(a.loginId(), empId, a.active(), a.blockCode()),
                new AutoSnap(a.loginId(), empId, active, reason));
    }

    /** 첫 비밀번호 안내(계정 관리 화면 #444 와 같은 판정). */
    private void firstPassword(String enterCd, Emp e, String loginId) {
        String tenantId = tenantOf(enterCd);
        if (!resets.passwordAllowed(tenantId, enterCd, loginId)) {
            return; // #205 SSO 강제: 회사 계정으로 로그인한다.
        }
        Optional<PasswordResetMailer.Mail> mail = resets.setupMail(tenantId, enterCd, loginId, e.empId());
        if (mail.isPresent()) {
            PasswordResetMailer.Mail m = mail.get();
            afterCommit(() -> mailer.sendAsync(m));
            return;
        }
        jdbc.update("UPDATE app_user SET first_pw_notice_yn = 'Y' WHERE enter_cd = ? AND login_id = ?", enterCd, loginId);
        notifyManagers(enterCd, e, "[첫 비밀번호 안내 필요] " + e.empName() + "(" + e.empNo() + ")의 로그인 계정(아이디 "
                + loginId + ")을 자동으로 만들었어요. 회사 이메일이 없거나 메일 발송이 꺼져 있어 안내 메일을 보내지 못했어요. "
                + "시스템관리 > 로그인 계정에서 비밀번호 초기화로 임시 비밀번호를 만들어 본인에게 전해 주세요.");
    }

    /**
     * 담당자(인사 역할, 사용 중 계정)에게 시스템 메시지. 1:1 대화방은 두 사원이어야 하므로 그 사원과의 방에 그 사원 이름으로
     * 남긴다(본문에 비밀번호·토큰 없음). 알림 실패로 입사 처리를 막지 않는다.
     */
    private void notifyManagers(String enterCd, Emp e, String body) {
        Set<Long> to = new TreeSet<>(users.findActiveEmpIdsWithRole(enterCd, AuthUser.ROLE_HR));
        to.remove(e.empId());
        LocalDateTime now = LocalDateTime.now(clock);
        for (long hr : to) {
            try {
                long thread = messages.findOrCreateDirectThread(enterCd, hr, e.empId());
                messages.insertSystemMessage(enterCd, thread, e.empId(), body, now, MSG_KIND, e.empId());
            } catch (RuntimeException ex) {
                log.warn("계정 안내 알림 실패 enterCd={} empId={}: {}", enterCd, e.empId(), ex.getClass().getSimpleName());
            }
        }
    }

    /** 아이디 규칙. 쓸 수 없는 값이면 null. */
    String loginId(String enterCd, Emp e) {
        String id = e.empNo();
        if (settings.valueToday(enterCd, EnterSettingKey.HR_ACCOUNT_LOGIN_ID_RULE) == 1 && e.workEmail() != null) {
            int at = e.workEmail().indexOf('@');
            String local = (at < 0 ? e.workEmail() : e.workEmail().substring(0, at)).strip();
            if (!local.isEmpty()) {
                id = local;
            }
        }
        if (id == null || id.isEmpty() || id.length() > AppUserAdminService.MAX_LOGIN_ID
                || id.chars().anyMatch(Character::isWhitespace) || !AppUserAdminService.pathSafe(id)) {
            return null;
        }
        return id;
    }

    private Optional<Emp> employee(String enterCd, long empId) {
        List<Emp> rows = jdbc.query("SELECT emp_id, emp_no, emp_name, emp_status, hire_date, work_email, retire_date"
                + " FROM employee WHERE enter_cd = ? AND emp_id = ?", (rs, i) -> {
                    Date hire = rs.getDate(5);
                    Date retire = rs.getDate(7);
                    return new Emp(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            hire == null ? null : hire.toLocalDate(), rs.getString(6),
                            retire == null ? null : retire.toLocalDate());
                }, enterCd, empId);
        return rows.stream().findFirst();
    }

    /**
     * 오늘(또는 그 뒤) 효력이 나는 확정 퇴직 발령이 있는지. 취소 발령이 확정된 원 발령은 뺀다.
     * 발령 없이 퇴직일만 있는 사원은 퇴직일 다음 날부터 RETIRED 라(AppointmentHistory) 여기서 걸리지 않는다.
     */
    private boolean retirementEffectiveToday(String enterCd, long empId, LocalDate today) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM hr_appointment a WHERE a.enter_cd = ? AND a.emp_id = ?"
                + " AND a.confirmed_yn = 'Y' AND a.after_emp_status = 'RETIRED' AND a.effective_date >= ?"
                + " AND NOT EXISTS (SELECT 1 FROM hr_appointment_cancel c JOIN hr_appointment x"
                + " ON x.enter_cd = c.enter_cd AND x.appt_id = c.cancel_appt_id WHERE c.enter_cd = a.enter_cd"
                + " AND x.enter_cd = a.enter_cd AND c.original_appt_id = a.appt_id AND x.confirmed_yn = 'Y')",
                Integer.class, enterCd, empId, Date.valueOf(today));
        return n != null && n > 0;
    }

    private Optional<Account> account(String enterCd, long empId) {
        return accountRows("", enterCd, empId);
    }

    private Optional<Account> accountForUpdate(String enterCd, long empId) {
        return accountRows(" FOR UPDATE", enterCd, empId);
    }

    private Optional<Account> accountRows(String suffix, String enterCd, long empId) {
        return jdbc.query("SELECT " + ACCOUNT_COLS + " FROM app_user u WHERE u.enter_cd = ? AND u.emp_id = ?" + suffix,
                ACCOUNT, enterCd, empId).stream().findFirst();
    }

    private String tenantOf(String enterCd) {
        return jdbc.query("SELECT tenant_id FROM enter_company WHERE enter_cd = ?", (rs, i) -> rs.getString(1), enterCd)
                .stream().findFirst().orElse(null);
    }

    private void record(String enterCd, String loginId, AutoSnap before, AutoSnap after) {
        AuthUser system = new AuthUser(tenantOf(enterCd), enterCd, enterCd, SYSTEM_ACTOR, null, Set.of(), Set.of(),
                Set.of(), null);
        changes.record(system, MenuChangeLog.APP_USER, loginId, before, after);
    }

    /** 트랜잭션이 커밋된 뒤 실행(메일·세션 종료). 트랜잭션 밖이면 바로. */
    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
