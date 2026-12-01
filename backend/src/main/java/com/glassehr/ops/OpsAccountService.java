package com.glassehr.ops;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 운영자 계정(#176, docs/saas-design.md 2장). 고객사·법인 사용자(app_user)와 따로 둔다.
 *
 * <ul>
 *   <li>로그인: 비밀번호(BCrypt) + TOTP 코드가 모두 맞아야 한다. 하나라도 틀리면 같은 실패 응답(무엇이 틀렸는지 알려 주지 않음).</li>
 *   <li>연속 실패 {@code glassehr.ops.max-failed-attempts}(기본 5)회면 {@code glassehr.ops.lock-minutes}(기본 15)분 잠근다.
 *       법정 수치가 아닌 보안 운영값이다.</li>
 *   <li>한 번 쓴 TOTP 코드(시간 단계)는 다시 받지 않는다.</li>
 *   <li>계정 생성은 서버 명령({@link OpsAdminCommand})으로만 한다.</li>
 * </ul>
 */
@Service
public class OpsAccountService {

    public enum Outcome {
        OK, BAD_CREDENTIALS, LOCKED
    }

    public record Result(Outcome outcome, String loginId, LocalDateTime lockedUntil) {
    }

    /** 새 계정과 인증 앱 등록 정보. 비밀키는 이것으로 한 번만 보여 준다. */
    public record Created(String loginId, String totpSecret, String otpauthUri) {
    }

    record Account(String loginId, String passwordHash, String totpSecret, Long lastStep, int failed,
            LocalDateTime lockedUntil) {
    }

    static final String ISSUER = "Glass HR 운영자";
    static final String LOGIN_ID_PATTERN = "^[a-z0-9][a-z0-9._-]{2,49}$";
    static final int MIN_PASSWORD = 12;
    /** BCrypt 가 읽는 최대 길이(UTF-8 바이트). */
    static final int MAX_PASSWORD_BYTES = 72;
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();
    /** 없는 아이디도 비밀번호 비교 시간을 같게 하려고 쓰는 해시. */
    private static final String DUMMY_HASH = ENCODER.encode("ops-dummy-password");

    private final JdbcTemplate jdbc;
    private final OpsAudit audit;
    private final int maxFailed;
    private final Duration lock;
    private final Clock clock;

    @Autowired
    public OpsAccountService(JdbcTemplate jdbc, OpsAudit audit,
            @Value("${glassehr.ops.max-failed-attempts:5}") int maxFailed,
            @Value("${glassehr.ops.lock-minutes:15}") int lockMinutes) {
        this(jdbc, audit, maxFailed, lockMinutes, Clock.system(SEOUL));
    }

    OpsAccountService(JdbcTemplate jdbc, OpsAudit audit, int maxFailed, int lockMinutes, Clock clock) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.maxFailed = maxFailed;
        this.lock = Duration.ofMinutes(lockMinutes);
        this.clock = clock;
    }

    /** 아이디 정규화(앞뒤 공백 제거·소문자). */
    static String normalize(String loginId) {
        return loginId == null ? "" : loginId.strip().toLowerCase();
    }

    /** 새 계정 입력 검사. 문제가 없으면 null. */
    static String validate(String loginId, String password) {
        if (!normalize(loginId).matches(LOGIN_ID_PATTERN)) {
            return "운영자 아이디는 영문 소문자·숫자로 시작하고 영문 소문자·숫자·. _ - 로 3~50자여야 해요";
        }
        if (password == null || password.length() < MIN_PASSWORD) {
            return "운영자 비밀번호는 " + MIN_PASSWORD + "자 이상이어야 해요";
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_PASSWORD_BYTES) {
            return "운영자 비밀번호는 UTF-8 " + MAX_PASSWORD_BYTES + "바이트 이하여야 해요";
        }
        return null;
    }

    /**
     * 운영자 계정을 만든다(서버 명령 전용). 같은 아이디가 있으면 {@link IllegalStateException}.
     * 입력이 틀리면 {@link IllegalArgumentException}.
     */
    public Created create(String loginId, String password) {
        String err = validate(loginId, password);
        if (err != null) {
            throw new IllegalArgumentException(err);
        }
        String id = normalize(loginId);
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM ops_account WHERE login_id = ?", Integer.class, id);
        if (n != null && n > 0) {
            throw new IllegalStateException("이미 있는 운영자 아이디예요: " + id);
        }
        String secret = Totp.newSecret();
        jdbc.update("INSERT INTO ops_account (login_id, password_hash, totp_secret) VALUES (?, ?, ?)", id,
                ENCODER.encode(password), secret);
        audit.record(id, null, OpsAudit.Action.ACCOUNT_CREATE, "서버 명령으로 생성", null);
        return new Created(id, secret, Totp.otpauthUri(ISSUER, id, secret));
    }

    /** 사용 중인 운영자 계정인지(요청마다 세션의 운영자를 다시 확인한다). */
    public boolean isActive(String loginId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM ops_account WHERE login_id = ? AND active_yn = 'Y'",
                Integer.class, loginId);
        return n != null && n > 0;
    }

    private Optional<Account> findForUpdate(String loginId) {
        List<Account> rows = jdbc.query("SELECT login_id, password_hash, totp_secret, last_totp_step,"
                + " failed_login_count, locked_until FROM ops_account WHERE login_id = ? AND active_yn = 'Y'"
                + " FOR UPDATE",
                (rs, i) -> {
                    long last = rs.getLong("last_totp_step");
                    Long lastStep = rs.wasNull() ? null : last;
                    Timestamp lu = rs.getTimestamp("locked_until");
                    return new Account(rs.getString("login_id"), rs.getString("password_hash"),
                            rs.getString("totp_secret"), lastStep, rs.getInt("failed_login_count"),
                            lu == null ? null : lu.toLocalDateTime());
                }, loginId);
        return rows.stream().findFirst();
    }

    /** 비밀번호 + TOTP 로그인. 성공·실패 모두 감사 기록을 남긴다. */
    @Transactional
    public Result login(String loginId, String password, String totpCode, String clientIp) {
        String id = normalize(loginId);
        // 자격 증명 확인부터 실패 횟수·잠금 저장까지 행 잠금을 유지해 동시 갱신 유실을 막는다.
        Optional<Account> found = id.matches(LOGIN_ID_PATTERN) ? findForUpdate(id) : Optional.empty();
        if (found.isEmpty()) {
            ENCODER.matches(password == null ? "" : password, DUMMY_HASH);
            audit.record(id, null, OpsAudit.Action.LOGIN_FAIL, "없거나 사용 중지된 아이디", clientIp);
            return new Result(Outcome.BAD_CREDENTIALS, null, null);
        }
        Account a = found.get();
        LocalDateTime now = LocalDateTime.now(clock);
        if (a.lockedUntil() != null && a.lockedUntil().isAfter(now)) {
            audit.record(id, null, OpsAudit.Action.LOGIN_FAIL, "잠긴 계정", clientIp);
            return new Result(Outcome.LOCKED, id, a.lockedUntil());
        }
        boolean pwOk = password != null && ENCODER.matches(password, a.passwordHash());
        long step = pwOk ? Totp.matchStep(a.totpSecret(), totpCode, Totp.stepOf(clock.millis()),
                a.lastStep() == null ? Long.MIN_VALUE : a.lastStep()) : -1;
        // 같은 코드를 동시에 두 번 보내도 한 번만 통과하도록 시간 단계를 조건부로 올린다.
        boolean ok = step >= 0 && jdbc.update("UPDATE ops_account SET failed_login_count = 0, locked_until = NULL,"
                + " last_totp_step = ?, last_login_at = ? WHERE login_id = ?"
                + " AND (last_totp_step IS NULL OR last_totp_step < ?)", step, Timestamp.valueOf(now), id, step) == 1;
        if (ok) {
            audit.record(id, null, OpsAudit.Action.LOGIN_SUCCESS, null, clientIp);
            return new Result(Outcome.OK, id, null);
        }
        int failed = a.failed() + 1;
        LocalDateTime lockedUntil = failed >= maxFailed ? now.plus(lock) : null;
        jdbc.update("UPDATE ops_account SET failed_login_count = ?, locked_until = ? WHERE login_id = ?",
                lockedUntil == null ? failed : 0, lockedUntil == null ? null : Timestamp.valueOf(lockedUntil), id);
        audit.record(id, null, OpsAudit.Action.LOGIN_FAIL, pwOk ? "인증 코드 불일치" : "비밀번호 불일치", clientIp);
        return lockedUntil == null ? new Result(Outcome.BAD_CREDENTIALS, id, null)
                : new Result(Outcome.LOCKED, id, lockedUntil);
    }
}
