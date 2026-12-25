package com.glassehr.auth;

import com.glassehr.menu.MenuChangeLog;
import com.glassehr.org.OrgDeptService;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 로그인 계정 관리(#444, 시스템관리 &gt; 로그인 계정). 대상은 세션의 현재 법인 사원·계정만이며 다른 법인·고객사 것은 없는 것과
 * 같다(404).
 * <ul>
 *   <li>목록: 사원(사번·이름·부서·재직상태)과 계정(아이디·사용·잠김·마지막 로그인·비밀번호 변경 필요·부여 역할).
 *       사원 없이 만든 계정(법인 첫 관리자 등)도 보인다. 필터 NONE = 퇴직 아닌 사원 중 계정이 없는 사원.</li>
 *   <li>만들기: 사원 여러 명을 한 번에(하나라도 안 되면 모두 취소). 아이디 기본값 = 사번, 법인 안 중복 금지.
 *       기본 역할은 일반 직원(EMPLOYEE, 자동 역할이라 따로 넣지 않는다 — V013 ck_app_user_role_assignable).</li>
 *   <li>첫 비밀번호: 회사 이메일이 있고 메일 발송이 켜져 있으면 비밀번호 찾기와 같은 1회용 링크 메일
 *       ({@link PasswordResetService#setupMail}), 아니면 법인 규칙에 맞는 임시 비밀번호를 응답에 한 번만 담고 첫 로그인 때
 *       바꾸게 한다(#256 과 같은 생성기). SSO 강제 고객사(#205)의 비상용 아닌 계정은 비밀번호를 쓸 수 없으므로 링크·임시
 *       비밀번호 없이 만들고 회사 계정(SSO) 로그인을 안내한다.</li>
 *   <li>사용 중지·다시 사용·잠금 풀기. 자기 계정 사용 중지와 고객사의 마지막 사용 중 그룹 관리자 사용 중지는 막는다
 *       (역할 회수와 같은 규칙, {@link TenantRoleService#otherActiveGroupAdmins}).</li>
 *   <li>모든 변경은 {@link MenuChangeLog}(APP_USER)에 누가·언제·대상·무엇을 남긴다. 비밀번호·토큰·메일 주소는 남기지 않는다
 *       (개인정보 보호법 제29조·개인정보의 안전성 확보조치 기준).</li>
 * </ul>
 */
@Service
public class AppUserAdminService {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    static final int MAX_LOGIN_ID = 50;
    /** 한 번에 만들 수 있는 계정 수(운영 설정). */
    static final int MAX_BATCH = 200;

    public enum Filter { ALL, NONE, ACTIVE, INACTIVE, LOCKED }

    /** 첫 비밀번호 방식. MAIL = 설정 링크 메일, TEMP = 임시 비밀번호, SSO = 비밀번호 없음(회사 계정으로만 로그인). */
    public enum Method { MAIL, TEMP, SSO }

    public static class AccountException extends RuntimeException {
        private final HttpStatus status;

        AccountException(HttpStatus status, String message) {
            super(message);
            this.status = status;
        }

        public HttpStatus status() {
            return status;
        }
    }

    /** 목록 한 행. 계정이 없으면 loginId 이하가 null, 사원이 없는 계정이면 empId 이하가 null. */
    /**
     * autoCreated = 입사 때 자동으로 만든 계정, autoBlock = 자동으로 막은 이유(BEFORE_HIRE 입사일 전·RETIRED 퇴직, #445),
     * firstPasswordNeeded = 담당자가 첫 비밀번호를 안내해야 함(자동 계정인데 메일을 못 보냈고 아직 비밀번호가 없음).
     */
    public record Row(Long empId, String empNo, String empName, String deptName, String empStatus, String loginId,
            Boolean active, Boolean locked, LocalDateTime lastLoginAt, Boolean passwordMustChange, List<String> roles,
            Boolean autoCreated, String autoBlock, Boolean firstPasswordNeeded) {
    }

    public record CreateItem(Long empId, String loginId) {
    }

    public record CreateRequest(List<CreateItem> items) {
    }

    /** 만든 결과 한 줄. temporaryPassword 는 TEMP 일 때만 있고 응답으로 한 번만 나간다. */
    public record Created(Long empId, String empNo, String empName, String loginId, Method method,
            String temporaryPassword) {
        @Override
        public String toString() {
            return "Created[empId=" + empId + ", loginId=" + loginId + ", method=" + method + ", temporaryPassword=****]";
        }
    }

    /** 만든 결과와 트랜잭션이 끝난 뒤 보낼 메일(컨트롤러가 보낸다). */
    public record CreateResult(List<Created> created, List<PasswordResetMailer.Mail> mails) {
        @Override
        public String toString() {
            return "CreateResult[" + created.size() + "]";
        }
    }

    /** 감사 기록 값. 비밀번호·토큰·메일 주소 없음. */
    record AccountSnap(String loginId, Long empId, boolean active, String method) {
    }

    record LockSnap(String loginId, boolean locked) {
    }

    private record Emp(long empId, String empNo, String empName, String empStatus) {
    }

    private final JdbcTemplate jdbc;
    private final AppUserRepository users;
    private final PasswordPolicy policy;
    private final PasswordResetService resets;
    private final TenantRoleService roles;
    private final OrgDeptService org;
    private final MenuChangeLog changes;
    private final Clock clock;

    @Autowired
    public AppUserAdminService(JdbcTemplate jdbc, AppUserRepository users, PasswordPolicy policy,
            PasswordResetService resets, TenantRoleService roles, OrgDeptService org, MenuChangeLog changes) {
        this(jdbc, users, policy, resets, roles, org, changes, Clock.system(SEOUL));
    }

    AppUserAdminService(JdbcTemplate jdbc, AppUserRepository users, PasswordPolicy policy, PasswordResetService resets,
            TenantRoleService roles, OrgDeptService org, MenuChangeLog changes, Clock clock) {
        this.jdbc = jdbc;
        this.users = users;
        this.policy = policy;
        this.resets = resets;
        this.roles = roles;
        this.org = org;
        this.changes = changes;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<Row> list(AuthUser admin, Filter filter, String q) {
        String ent = admin.enterCd();
        LocalDateTime now = LocalDateTime.now(clock);
        Map<Long, String> deptNames = new HashMap<>();
        TenantRoleService.collectNames(org.tree(ent, org.today()).roots(), deptNames);
        Map<String, List<String>> grants = new HashMap<>();
        jdbc.query("SELECT login_id, role_code FROM app_user_role WHERE enter_cd = ? ORDER BY role_code", rs -> {
            grants.computeIfAbsent(rs.getString(1), k -> new ArrayList<>()).add(rs.getString(2));
        }, ent);
        Map<String, LocalDateTime> lastLogin = new HashMap<>();
        jdbc.query("SELECT login_id, MAX(occurred_at) FROM login_access_log WHERE enter_cd = ?"
                + " AND event_code = 'LOGIN_SUCCESS' GROUP BY login_id", rs -> {
                    Timestamp t = rs.getTimestamp(2);
                    if (t != null) {
                        lastLogin.put(rs.getString(1), t.toLocalDateTime());
                    }
                }, ent);
        // 사원 기준(계정 유무 무관) + 사원 없이 만든 계정.
        List<Row> all = jdbc.query("SELECT e.emp_id, e.emp_no, e.emp_name, e.current_dept_id, e.emp_status,"
                + " u.login_id, u.active_yn, u.locked_until, u.password_must_change_yn, u.auto_created_yn,"
                + " u.auto_block_code, CASE WHEN u.first_pw_notice_yn = 'Y' AND u.password_hash IS NULL THEN 'Y' END"
                + " FROM employee e LEFT JOIN app_user u ON u.enter_cd = e.enter_cd AND u.emp_id = e.emp_id"
                + " WHERE e.enter_cd = ?"
                + " UNION ALL SELECT NULL, NULL, NULL, NULL, NULL, u.login_id, u.active_yn, u.locked_until,"
                + " u.password_must_change_yn, u.auto_created_yn, u.auto_block_code,"
                + " CASE WHEN u.first_pw_notice_yn = 'Y' AND u.password_hash IS NULL THEN 'Y' END"
                + " FROM app_user u WHERE u.enter_cd = ? AND u.emp_id IS NULL"
                + " ORDER BY 2, 6", (rs, i) -> {
                    long empId = rs.getLong(1);
                    Long emp = rs.wasNull() ? null : empId;
                    long deptId = rs.getLong(4);
                    String dept = rs.wasNull() ? null : deptNames.get(deptId);
                    String loginId = rs.getString(6);
                    Timestamp lockedUntil = rs.getTimestamp(8);
                    return new Row(emp, rs.getString(2), rs.getString(3), dept, rs.getString(5), loginId,
                            loginId == null ? null : "Y".equals(rs.getString(7)),
                            loginId == null ? null : lockedUntil != null && lockedUntil.toLocalDateTime().isAfter(now),
                            loginId == null ? null : lastLogin.get(loginId),
                            loginId == null ? null : "Y".equals(rs.getString(9)),
                            loginId == null ? List.of() : grants.getOrDefault(loginId, List.of()),
                            loginId == null ? null : "Y".equals(rs.getString(10)), rs.getString(11),
                            loginId == null ? null : "Y".equals(rs.getString(12)));
                }, ent, ent);
        Filter f = filter == null ? Filter.ALL : filter;
        String needle = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        return all.stream().filter(r -> matches(r, f)).filter(r -> needle.isEmpty()
                || contains(r.empNo(), needle) || contains(r.empName(), needle) || contains(r.loginId(), needle))
                .toList();
    }

    private static boolean matches(Row r, Filter f) {
        return switch (f) {
            case ALL -> true;
            // 재직 중(재직·휴직)인데 계정이 없는 사원. 퇴직자는 계정이 필요 없다.
            case NONE -> r.loginId() == null && r.empId() != null && !"RETIRED".equals(r.empStatus());
            case ACTIVE -> Boolean.TRUE.equals(r.active());
            case INACTIVE -> Boolean.FALSE.equals(r.active());
            case LOCKED -> Boolean.TRUE.equals(r.locked());
        };
    }

    private static boolean contains(String s, String needle) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(needle);
    }

    @Transactional
    public CreateResult create(AuthUser admin, CreateRequest req) {
        List<CreateItem> items = req == null || req.items() == null ? List.of() : req.items();
        if (items.isEmpty()) {
            throw new AccountException(HttpStatus.BAD_REQUEST, "계정을 만들 사원을 골라 주세요");
        }
        if (items.size() > MAX_BATCH) {
            throw new AccountException(HttpStatus.BAD_REQUEST, "한 번에 " + MAX_BATCH + "명까지 만들 수 있어요");
        }
        String ent = admin.enterCd();
        LocalDateTime now = LocalDateTime.now(clock);
        Set<String> seenIds = new HashSet<>();
        Set<Long> seenEmps = new HashSet<>();
        List<Created> created = new ArrayList<>();
        List<PasswordResetMailer.Mail> mails = new ArrayList<>();
        for (CreateItem item : items) {
            if (item == null || item.empId() == null) {
                throw new AccountException(HttpStatus.BAD_REQUEST, "사원을 골라 주세요");
            }
            Emp emp = employee(ent, item.empId());
            if (!seenEmps.add(emp.empId())) {
                throw new AccountException(HttpStatus.BAD_REQUEST, emp.empName() + "(" + emp.empNo() + ")을 두 번 골랐어요");
            }
            Integer has = jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE enter_cd = ? AND emp_id = ?",
                    Integer.class, ent, emp.empId());
            if (has != null && has > 0) {
                throw new AccountException(HttpStatus.CONFLICT,
                        emp.empName() + "(" + emp.empNo() + ")은 이미 로그인 계정이 있어요");
            }
            String loginId = item.loginId() == null || item.loginId().isBlank() ? emp.empNo() : item.loginId().strip();
            if (loginId.length() > MAX_LOGIN_ID || loginId.chars().anyMatch(Character::isWhitespace)) {
                throw new AccountException(HttpStatus.BAD_REQUEST,
                        "아이디는 공백 없이 1~" + MAX_LOGIN_ID + "자로 입력해 주세요 (" + emp.empName() + ")");
            }
            if (!pathSafe(loginId)) {
                throw new AccountException(HttpStatus.BAD_REQUEST,
                        "아이디에는 / \\ ; % 를 쓸 수 없어요 (" + emp.empName() + ")");
            }
            if (!seenIds.add(loginId) || users.find(ent, loginId).isPresent()) {
                throw new AccountException(HttpStatus.CONFLICT, "이미 쓰는 아이디예요: " + loginId);
            }
            // #205: SSO 강제 고객사는 비상용 계정만 비밀번호를 쓴다. 링크도 임시 비밀번호도 쓸 수 없으니 비밀번호 없이 만든다.
            boolean sso = !resets.passwordAllowed(admin.tenantId(), ent, loginId);
            Optional<PasswordResetMailer.Mail> mail = sso ? Optional.empty()
                    : resets.setupMail(admin.tenantId(), ent, loginId, emp.empId());
            String temp = null;
            if (sso || mail.isPresent()) {
                // 비밀번호 없이 만든다(비밀번호 로그인 불가, NO_PASSWORD). 메일이면 링크에서 본인이 정하고, SSO 면 회사 계정으로 들어온다.
                jdbc.update("INSERT INTO app_user (enter_cd, login_id, emp_id, active_yn, password_must_change_yn)"
                        + " VALUES (?, ?, ?, 'Y', 'N')", ent, loginId, emp.empId());
                mail.ifPresent(mails::add);
            } else {
                temp = AdminPasswordResetService.temporaryPassword(
                        Math.max(AdminPasswordResetService.TEMP_MIN_LENGTH, policy.minLength(ent)), loginId);
                jdbc.update("INSERT INTO app_user (enter_cd, login_id, emp_id, active_yn, password_hash,"
                        + " password_changed_at, password_must_change_yn) VALUES (?, ?, ?, 'Y', ?, ?, 'Y')", ent, loginId,
                        emp.empId(), LoginService.hash(temp), Timestamp.valueOf(now));
            }
            Method method = sso ? Method.SSO : mail.isPresent() ? Method.MAIL : Method.TEMP;
            changes.record(admin, MenuChangeLog.APP_USER, loginId, null,
                    new AccountSnap(loginId, emp.empId(), true, method.name()));
            created.add(new Created(emp.empId(), emp.empNo(), emp.empName(), loginId, method, temp));
        }
        return new CreateResult(created, mails);
    }

    /** 사용 중지(active=false)·다시 사용. 사용 중지면 컨트롤러가 그 계정의 세션을 끝낸다. */
    @Transactional
    public void setActive(AuthUser admin, String loginIdRaw, boolean active) {
        String loginId = loginIdRaw == null ? "" : loginIdRaw.strip();
        String ent = admin.enterCd();
        if (!active && ent.equals(admin.homeEnterCd()) && loginId.equals(admin.loginId())) {
            throw new AccountException(HttpStatus.BAD_REQUEST, "내 계정은 사용 중지할 수 없어요");
        }
        // 마지막 그룹 관리자 검사와 동시 변경이 엇갈리지 않게 역할 회수와 같은 고객사 행으로 직렬화한다.
        roles.lockTenant(admin.tenantId());
        AppUser u = account(ent, loginId);
        if (u.isActive() == active) {
            return;
        }
        if (!active && u.getRoles().contains(AuthUser.ROLE_GROUP_ADMIN)
                && roles.otherActiveGroupAdmins(admin.tenantId(), ent, loginId) == 0) {
            throw new AccountException(HttpStatus.CONFLICT,
                    "마지막 그룹 관리자는 사용 중지할 수 없어요. 다른 계정에 먼저 그룹 관리자를 주세요");
        }
        u.setActive(active);
        users.save(u);
        changes.record(admin, MenuChangeLog.APP_USER, loginId, new AccountSnap(loginId, u.getEmpId(), !active, null),
                new AccountSnap(loginId, u.getEmpId(), active, null));
    }

    /** 로그인 실패 잠금을 푼다(실패 횟수도 0). */
    @Transactional
    public void unlock(AuthUser admin, String loginIdRaw) {
        String loginId = loginIdRaw == null ? "" : loginIdRaw.strip();
        AppUser u = account(admin.enterCd(), loginId);
        boolean wasLocked = u.isLockedAt(LocalDateTime.now(clock));
        u.recordSuccess();
        users.save(u);
        changes.record(admin, MenuChangeLog.APP_USER, loginId, new LockSnap(loginId, wasLocked),
                new LockSnap(loginId, false));
    }

    /**
     * 관리 API 는 아이디를 경로({@code /api/admin/app-users/{loginId}/...})로 받는다. 내장 Tomcat·Spring Security 는 인코딩된
     * 경로 구분자(%2F·%5C)·세미콜론·%25 와 . / .. 세그먼트를 요청 단계에서 거부하므로, 그런 아이디로 만들면 사용 중지·잠금 풀기·
     * 비밀번호 초기화를 할 수 없다. 만들 때 막는다.
     */
    static boolean pathSafe(String loginId) {
        return !".".equals(loginId) && !"..".equals(loginId)
                && loginId.chars().noneMatch(c -> c == '/' || c == '\\' || c == ';' || c == '%');
    }

    private AppUser account(String ent, String loginId) {
        if (loginId.isEmpty()) {
            throw new AccountException(HttpStatus.BAD_REQUEST, "아이디를 입력해 주세요");
        }
        return users.findForUpdate(ent, loginId)
                .orElseThrow(() -> new AccountException(HttpStatus.NOT_FOUND, "지금 법인에서 그 아이디를 찾을 수 없어요"));
    }

    /** 현재 법인 사원만. 다른 법인·고객사 사원은 없는 것과 같다(404). */
    private Emp employee(String ent, long empId) {
        List<Emp> found = jdbc.query("SELECT emp_id, emp_no, emp_name, emp_status FROM employee"
                + " WHERE enter_cd = ? AND emp_id = ?", (rs, i) -> new Emp(rs.getLong(1), rs.getString(2),
                        rs.getString(3), rs.getString(4)), ent, empId);
        if (found.isEmpty()) {
            throw new AccountException(HttpStatus.NOT_FOUND, "지금 법인에서 그 사원을 찾을 수 없어요");
        }
        Emp e = found.get(0);
        if ("RETIRED".equals(e.empStatus())) {
            throw new AccountException(HttpStatus.BAD_REQUEST, e.empName() + "(" + e.empNo() + ")은 퇴직자라 계정을 만들 수 없어요");
        }
        return e;
    }
}
