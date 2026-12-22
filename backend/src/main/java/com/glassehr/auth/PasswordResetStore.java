package com.glassehr.auth;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 비밀번호 찾기(#257) 저장소. 토큰은 SHA-256 해시만 다루고 원문은 받지 않는다. 테이블은 V102.
 * 테스트는 이 클래스를 메모리 구현으로 바꿔 끼운다.
 */
@Repository
public class PasswordResetStore {

    /** 토큰 행. used·revoked 는 시각이 있으면 true. */
    public record TokenRow(String tenantId, String enterCd, String loginId, LocalDateTime expiresAt, boolean used,
            boolean revoked) {
    }

    private final JdbcTemplate jdbc;

    public PasswordResetStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 계정·IP 제한 모두 법인 단위다. 첫 요청이나 없는 계정도 횟수 조회부터 커밋까지 같은 행으로 직렬화한다. */
    public void lockRequestLimits(String enterCd) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    /** 요청 한 건을 남기고, 그 법인의 하루 지난 요청 기록은 지운다(입력한 아이디·IP 를 오래 두지 않게). */
    public void recordRequest(String tenantId, String enterCd, String loginId, String clientIp, LocalDateTime now) {
        jdbc.update("DELETE FROM password_reset_request WHERE enter_cd = ? AND requested_at < ?", enterCd,
                Timestamp.valueOf(now.minusDays(1)));
        jdbc.update("INSERT INTO password_reset_request (tenant_id, enter_cd, login_id, client_ip, requested_at)"
                + " VALUES (?, ?, ?, ?, ?)", tenantId, enterCd, loginId, clientIp, Timestamp.valueOf(now));
    }

    public int countAccountRequests(String tenantId, String enterCd, String loginId, LocalDateTime since) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_request WHERE tenant_id = ?"
                + " AND enter_cd = ? AND login_id = ? AND requested_at >= ?", Integer.class, tenantId, enterCd, loginId,
                Timestamp.valueOf(since));
        return n == null ? 0 : n;
    }

    /** 같은 법인 안에서 같은 IP 의 요청 수(법인별 테이블이라 법인 조건을 건다). */
    public int countIpRequests(String enterCd, String clientIp, LocalDateTime since) {
        if (clientIp == null) {
            return 0;
        }
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM password_reset_request WHERE enter_cd = ?"
                + " AND client_ip = ? AND requested_at >= ?", Integer.class, enterCd, clientIp, Timestamp.valueOf(since));
        return n == null ? 0 : n;
    }

    /** 사원 회사 메일(employee.work_email, V071). 없으면 empty. */
    public Optional<String> workEmail(String enterCd, Long empId) {
        if (empId == null) {
            return Optional.empty();
        }
        List<String> rows = jdbc.queryForList("SELECT work_email FROM employee WHERE enter_cd = ? AND emp_id = ?",
                String.class, enterCd, empId);
        return rows.stream().filter(s -> s != null && !s.isBlank()).map(String::strip).findFirst();
    }

    /** 그 계정의 쓰지 않은 토큰을 모두 무효로 하고(새로 요청하면 이전 링크는 못 씀) 새 토큰 해시를 넣는다. */
    public void replaceToken(String tokenHash, String tenantId, String enterCd, String loginId, LocalDateTime now,
            LocalDateTime expiresAt) {
        revokeOthers(enterCd, loginId, now);
        jdbc.update("INSERT INTO password_reset_token (token_hash, tenant_id, enter_cd, login_id, created_at, expires_at)"
                + " VALUES (?, ?, ?, ?, ?, ?)", tokenHash, tenantId, enterCd, loginId, Timestamp.valueOf(now),
                Timestamp.valueOf(expiresAt));
    }

    /** 변경 시에는 계정을 먼저 잠근 뒤 토큰도 잠가 다시 확인한다. */
    public Optional<TokenRow> findToken(String tokenHash, boolean forUpdate) {
        List<TokenRow> rows = jdbc.query("SELECT tenant_id, enter_cd, login_id, expires_at, used_at, revoked_at"
                + " FROM password_reset_token WHERE token_hash = ?" + (forUpdate ? " FOR UPDATE" : ""),
                (rs, i) -> new TokenRow(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4).toLocalDateTime(), rs.getTimestamp(5) != null, rs.getTimestamp(6) != null),
                tokenHash);
        return rows.stream().findFirst();
    }

    /** 이 토큰을 사용 처리하고 같은 계정의 다른 남은 토큰도 무효로 한다. */
    public void markUsed(String tokenHash, String enterCd, String loginId, LocalDateTime now) {
        jdbc.update("UPDATE password_reset_token SET used_at = ? WHERE enter_cd = ? AND token_hash = ?",
                Timestamp.valueOf(now), enterCd, tokenHash);
        revokeOthers(enterCd, loginId, now);
    }

    private void revokeOthers(String enterCd, String loginId, LocalDateTime now) {
        jdbc.update("UPDATE password_reset_token SET revoked_at = ? WHERE enter_cd = ? AND login_id = ?"
                + " AND used_at IS NULL AND revoked_at IS NULL", Timestamp.valueOf(now), enterCd, loginId);
    }
}
