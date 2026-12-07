package com.glassehr.sso;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 고객사 SSO 설정(V071 tenant_sso_config, #205). 고객사당 한 행. client secret 은 암호문만 다룬다(복호화는 {@link SsoService}).
 */
@Repository
public class SsoConfigRepository {

    /** 저장된 설정. secretEnc 는 서버 마스터 키로 암호화한 값(IV ‖ 암호문 ‖ 태그), secretKeyVersion 은 그 키 버전. */
    public record Stored(String tenantId, String issuer, String clientId, byte[] secretEnc, int secretKeyVersion,
            MatchBy matchBy, String empNoClaim, List<String> allowedDomains, boolean enabled, boolean enforced,
            String breakGlassEnterCd, String breakGlassLoginId) {
    }

    public enum MatchBy {
        /** ID 토큰 email = employee.work_email */
        EMAIL,
        /** ID 토큰의 empNoClaim 클레임 = employee.emp_no */
        EMP_NO
    }

    private final JdbcTemplate jdbc;

    public SsoConfigRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Stored> find(String tenantId) {
        if (tenantId == null) {
            return Optional.empty();
        }
        return jdbc.query("SELECT tenant_id, issuer, client_id, client_secret_enc, secret_key_version, match_by,"
                + " emp_no_claim, allowed_domains, enabled_yn, enforced_yn, break_glass_enter_cd, break_glass_login_id"
                + " FROM tenant_sso_config WHERE tenant_id = ?", (rs, i) -> new Stored(rs.getString(1), rs.getString(2),
                        rs.getString(3), rs.getBytes(4), rs.getInt(5), MatchBy.valueOf(rs.getString(6)), rs.getString(7),
                        splitDomains(rs.getString(8)), "Y".equals(rs.getString(9)), "Y".equals(rs.getString(10)),
                        rs.getString(11), rs.getString(12)), tenantId).stream().findFirst();
    }

    /** 마스터 키 교체 때 client secret 을 현재 키로 다시 암호화할 설정 전체. */
    public List<Stored> allConfigs() {
        return jdbc.query("SELECT tenant_id, issuer, client_id, client_secret_enc, secret_key_version, match_by,"
                + " emp_no_claim, allowed_domains, enabled_yn, enforced_yn, break_glass_enter_cd, break_glass_login_id"
                + " FROM tenant_sso_config", (rs, i) -> new Stored(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getBytes(4), rs.getInt(5), MatchBy.valueOf(rs.getString(6)), rs.getString(7),
                        splitDomains(rs.getString(8)), "Y".equals(rs.getString(9)), "Y".equals(rs.getString(10)),
                        rs.getString(11), rs.getString(12)));
    }

    public void updateSecret(String tenantId, byte[] encrypted, int keyVersion) {
        jdbc.update("UPDATE tenant_sso_config SET client_secret_enc = ?, secret_key_version = ?,"
                + " updated_at = SYSTIMESTAMP WHERE tenant_id = ?", encrypted, keyVersion, tenantId);
    }

    /** 있으면 바꾸고 없으면 넣는다. */
    public void save(Stored s, String updatedBy) {
        Object[] values = {s.issuer(), s.clientId(), s.secretEnc(), s.secretKeyVersion(), s.matchBy().name(),
                s.empNoClaim(), s.allowedDomains().isEmpty() ? null : String.join(",", s.allowedDomains()),
                s.enabled() ? "Y" : "N", s.enforced() ? "Y" : "N", s.breakGlassEnterCd(), s.breakGlassLoginId(),
                updatedBy, s.tenantId()};
        int n = jdbc.update("UPDATE tenant_sso_config SET issuer = ?, client_id = ?, client_secret_enc = ?,"
                + " secret_key_version = ?, match_by = ?, emp_no_claim = ?, allowed_domains = ?, enabled_yn = ?,"
                + " enforced_yn = ?, break_glass_enter_cd = ?, break_glass_login_id = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE tenant_id = ?", values);
        if (n == 0) {
            jdbc.update("INSERT INTO tenant_sso_config (issuer, client_id, client_secret_enc, secret_key_version,"
                    + " match_by, emp_no_claim, allowed_domains, enabled_yn, enforced_yn, break_glass_enter_cd,"
                    + " break_glass_login_id, updated_by, tenant_id) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    values);
        }
    }

    /** 비상용 계정이 그 고객사 법인의 비밀번호가 있는 사용 중 GROUP_ADMIN 인가. */
    public boolean isActiveGroupAdminWithPassword(String tenantId, String enterCd, String loginId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM app_user u"
                + " JOIN enter_company c ON c.enter_cd = u.enter_cd"
                + " JOIN app_user_role r ON r.enter_cd = u.enter_cd AND r.login_id = u.login_id"
                + " WHERE c.tenant_id = ? AND u.enter_cd = ? AND u.login_id = ? AND u.active_yn = 'Y'"
                + " AND u.password_hash IS NOT NULL"
                + " AND r.role_code = 'GROUP_ADMIN'", Integer.class, tenantId, enterCd, loginId);
        return n != null && n > 0;
    }

    /**
     * 그 법인에서 매핑 값에 맞는 사원의 계정 아이디. 사원이 없거나 계정이 없거나 둘 이상이면 empty
     * (모호하면 아무에게도 연결하지 않는다). 계정 사용 여부·잠금은 비밀번호 로그인과 같이 LoginService.ssoLogin 이 본다. 이메일은 고객사 안 유일(앱 검사)이어야 해서 고객사 전체에서 둘 이상이어도 empty.
     */
    public Optional<String> findLoginId(String tenantId, String enterCd, MatchBy by, String value) {
        String where = by == MatchBy.EMAIL ? "e.work_email = ?" : "e.emp_no = ?";
        if (by == MatchBy.EMAIL) {
            Integer inTenant = jdbc.queryForObject("SELECT COUNT(*) FROM employee e JOIN enter_company c"
                    + " ON c.enter_cd = e.enter_cd WHERE c.tenant_id = ? AND e.work_email = ?", Integer.class,
                    tenantId, value);
            if (inTenant == null || inTenant != 1) {
                return Optional.empty();
            }
        }
        List<String> ids = jdbc.queryForList("SELECT u.login_id FROM employee e"
                + " JOIN enter_company c ON c.enter_cd = e.enter_cd"
                + " JOIN app_user u ON u.enter_cd = e.enter_cd AND u.emp_id = e.emp_id"
                + " WHERE c.tenant_id = ? AND e.enter_cd = ? AND " + where, String.class, tenantId, enterCd, value);
        return ids.size() == 1 ? Optional.of(ids.get(0)) : Optional.empty();
    }

    static List<String> splitDomains(String s) {
        if (s == null || s.isBlank()) {
            return List.of();
        }
        return Arrays.stream(s.split(",")).map(String::strip).filter(d -> !d.isEmpty()).toList();
    }
}
