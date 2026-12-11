package com.glassehr.trial;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.TenantRoleService;
import com.glassehr.ops.OpsAudit;
import com.glassehr.ops.OpsNotifier;
import com.glassehr.tenant.EnterCompanyAdminService;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 무료체험 신청과 체험 고객사 생성(#178, docs/saas-design.md 2.2).
 * <ul>
 *   <li>신청: 로그인 전 공개 화면. 같은 IP·같은 이메일의 신청 횟수를 기간마다 제한하고, 같은 이메일로 처리 중·체험 중인 신청이 있으면 거부한다.
 *       CAPTCHA 는 쓰지 않는다. 승인 방식은 설정({@code glassehr.trial.approval-mode}: MANUAL 운영자 승인 후 생성(기본) / AUTO 즉시 생성).</li>
 *   <li>생성: 고객사(TRIAL, 체험 기간 {@code glassehr.trial.days} 기본 14일)·모듈(전부 켬)·기본 역할을 만들고, 법인은 그룹 관리자의
 *       법인 추가와 같은 코드({@link EnterCompanyAdminService#createInTenant})로 기준 법인({@code glassehr.trial.source-enter-cd})의
 *       기준 데이터를 복사해 만든 뒤 데모 데이터를 넣는다. 관리자 아이디는 {@link #ADMIN_LOGIN_ID}, 비밀번호는 신청자가 정한 값.</li>
 *   <li>코드: 회사 코드 trial-번호, 고객사 TR번호, 법인 TE번호, 사업자등록번호 자리는 99+번호 8자리(체험용 가짜 값, 실제 번호 아님).</li>
 * </ul>
 */
@Service
public class TrialService {

    public static final String ADMIN_LOGIN_ID = "admin";
    static final int MAX_REASON = 150;

    public enum ApprovalMode {
        MANUAL, AUTO
    }

    /** 처리 거부(상태 코드와 화면 문구). */
    public static class TrialException extends RuntimeException {
        private final int status;

        public TrialException(int status, String msg) {
            super(msg);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    /** 신청 결과. 승인 전이어도 회사 코드·아이디는 미리 알려 준다(승인 뒤 그대로 쓴다). */
    public record ApplyResult(long applicationId, String status, String companyCode, String enterCd, String loginId,
            LocalDateTime trialEndsAt) {
    }

    /** 운영자 목록 한 줄. 파기된 신청은 개인정보가 비어 있다. */
    public record Row(long applicationId, String companyName, String contactName, String email, String phone,
            String headcountBand, String status, String tenantId, String decidedBy, LocalDateTime decidedAt,
            String rejectReason, LocalDateTime createdAt, boolean purged) {
    }

    private final JdbcTemplate jdbc;
    private final EnterCompanyAdminService enters;
    private final TrialDemoData demo;
    private final OpsAudit audit;
    private final OpsNotifier notifier;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final ApprovalMode mode;
    private final int trialDays;
    private final int maxPerIp;
    private final int maxPerEmail;
    private final Duration limitWindow;
    private final String sourceEnterCd;

    public TrialService(JdbcTemplate jdbc, EnterCompanyAdminService enters, TrialDemoData demo, OpsAudit audit,
            OpsNotifier notifier, TransactionTemplate tx,
            @Value("${glassehr.trial.approval-mode:MANUAL}") ApprovalMode mode,
            @Value("${glassehr.trial.days:14}") int trialDays,
            @Value("${glassehr.trial.max-per-ip:3}") int maxPerIp,
            @Value("${glassehr.trial.max-per-email:3}") int maxPerEmail,
            @Value("${glassehr.trial.limit-window:24h}") Duration limitWindow,
            @Value("${glassehr.trial.source-enter-cd:C001}") String sourceEnterCd) {
        if (trialDays < 1 || maxPerIp < 1 || maxPerEmail < 1 || limitWindow.isNegative() || limitWindow.isZero()) {
            throw new IllegalArgumentException("glassehr.trial.days·max-per-ip·max-per-email 는 1 이상, limit-window 는 0보다 커야 해요");
        }
        this.jdbc = jdbc;
        this.enters = enters;
        this.demo = demo;
        this.audit = audit;
        this.notifier = notifier;
        this.tx = tx;
        this.clock = Clock.system(ZoneId.of("Asia/Seoul"));
        this.mode = mode;
        this.trialDays = trialDays;
        this.maxPerIp = maxPerIp;
        this.maxPerEmail = maxPerEmail;
        this.limitWindow = limitWindow;
        this.sourceEnterCd = sourceEnterCd;
    }

    static String slugOf(long id) {
        return "trial-" + id;
    }

    static String tenantIdOf(long id) {
        return "TR" + id;
    }

    static String enterCdOf(long id) {
        return "TE" + id;
    }

    static String bizRegNoOf(long id) {
        return "99" + String.format("%08d", id % 100_000_000L);
    }

    /** 공개 신청. 즉시 생성(AUTO)이면 체험 고객사까지 만든다. */
    public ApplyResult apply(TrialForm raw, String clientIp) {
        TrialForm f = (raw == null ? new TrialForm(null, null, null, null, null, null, null, null) : raw).normalized();
        try {
            f.validate();
        } catch (TrialForm.InvalidException e) {
            throw new TrialException(400, e.getMessage());
        }
        long id = tx.execute(status -> insertWithinLimits(f, clientIp, LocalDateTime.now(clock)));
        if (mode == ApprovalMode.AUTO) {
            try {
                LocalDateTime ends = provision(id, OpsAudit.SYSTEM, clientIp);
                notifier.send("[무료체험] 신청 " + id + "번(" + f.companyName() + ") 체험 고객사 " + tenantIdOf(id)
                        + " 자동 생성");
                return new ApplyResult(id, "CREATED", slugOf(id), enterCdOf(id), ADMIN_LOGIN_ID, ends);
            } catch (RuntimeException e) {
                // 신청은 남기고(승인 대기) 운영자가 콘솔에서 다시 승인한다.
                notifier.send("[무료체험] 신청 " + id + "번 자동 생성 실패(" + e.getClass().getSimpleName()
                        + ") — 운영자 콘솔에서 확인해 주세요");
            }
        }
        notifier.send("[무료체험] 새 신청 " + id + "번(" + f.companyName() + ") 승인 대기 — 운영자 콘솔에서 확인해 주세요");
        return new ApplyResult(id, "PENDING", slugOf(id), enterCdOf(id), ADMIN_LOGIN_ID, null);
    }

    /** 여러 서버의 동시 신청도 한 트랜잭션씩 검사·삽입해서 IP/이메일 제한을 넘지 못하게 한다. */
    private long insertWithinLimits(TrialForm f, String clientIp, LocalDateTime now) {
        // 공개 신청은 빈도가 낮다. 테이블 잠금으로 Oracle 인스턴스 전체에서 검사와 사용량 반영을 직렬화한다.
        jdbc.execute("LOCK TABLE trial_application IN EXCLUSIVE MODE");
        Timestamp since = Timestamp.valueOf(now.minus(limitWindow));
        Integer byIp = jdbc.queryForObject("SELECT COUNT(*) FROM trial_application WHERE client_ip = ? AND created_at > ?",
                Integer.class, clientIp, since);
        Integer byEmail = jdbc.queryForObject("SELECT COUNT(*) FROM trial_application WHERE LOWER(email) = ?"
                + " AND created_at > ?", Integer.class, f.email(), since);
        if ((byIp != null && byIp >= maxPerIp) || (byEmail != null && byEmail >= maxPerEmail)) {
            throw new TrialException(429, "신청이 너무 많아요. 잠시 뒤 다시 시도해 주세요");
        }
        try {
            return insert(f, clientIp, now);
        } catch (DuplicateKeyException e) {
            // ux_trial_application_email: 같은 이메일로 처리 중·체험 중인 신청이 있다.
            throw new TrialException(409, "이미 무료체험을 신청한 이메일이에요");
        }
    }

    private long insert(TrialForm f, String clientIp, LocalDateTime now) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO trial_application (company_name, contact_name,"
                    + " email, phone, headcount_band, password_hash, consent_version, consented_at, client_ip)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"application_id"});
            ps.setString(1, f.companyName());
            ps.setString(2, f.contactName());
            ps.setString(3, f.email());
            ps.setString(4, f.phone());
            ps.setString(5, f.headcountBand());
            ps.setString(6, LoginService.hash(f.password()));
            ps.setString(7, f.consentVersion());
            ps.setTimestamp(8, Timestamp.valueOf(now));
            ps.setString(9, clientIp == null ? null : clientIp.length() > 45 ? clientIp.substring(0, 45) : clientIp);
            return ps;
        }, key);
        Number id = key.getKey();
        if (id == null) {
            throw new IllegalStateException("신청 번호를 받지 못했어요");
        }
        return id.longValue();
    }

    /** 운영자 목록(새 신청부터 200건). 조회도 감사 기록에 남긴다. */
    public List<Row> list(String opsLoginId, String clientIp) {
        List<Row> rows = jdbc.query("SELECT application_id, company_name, contact_name, email, phone, headcount_band,"
                + " status, tenant_id, decided_by, decided_at, reject_reason, created_at, purged_at FROM trial_application"
                + " ORDER BY application_id DESC FETCH FIRST 200 ROWS ONLY", (rs, i) -> new Row(
                        rs.getLong("application_id"), rs.getString("company_name"), rs.getString("contact_name"),
                        rs.getString("email"), rs.getString("phone"), rs.getString("headcount_band"),
                        rs.getString("status"), rs.getString("tenant_id"), rs.getString("decided_by"),
                        time(rs.getTimestamp("decided_at")), rs.getString("reject_reason"),
                        time(rs.getTimestamp("created_at")), rs.getTimestamp("purged_at") != null));
        audit.record(opsLoginId, null, OpsAudit.Action.TRIAL_LIST_VIEW, rows.size() + "건", clientIp);
        return rows;
    }

    /** 운영자 승인: 체험 고객사를 만든다. 체험 종료 시각을 돌려준다. */
    public LocalDateTime approve(long id, String opsLoginId, String clientIp) {
        return provision(id, opsLoginId, clientIp);
    }

    /** 운영자 거절. 사유 필수. 신청자가 정한 비밀번호(해시)는 바로 지운다. */
    @Transactional
    public void reject(long id, String reason, String opsLoginId, String clientIp) {
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty() || why.length() > MAX_REASON) {
            throw new TrialException(400, "거절 사유를 1~" + MAX_REASON + "자로 입력해 주세요");
        }
        lockPending(id);
        jdbc.update("UPDATE trial_application SET status = 'REJECTED', decided_by = ?, decided_at = ?, reject_reason = ?,"
                + " password_hash = NULL WHERE application_id = ?", opsLoginId, Timestamp.valueOf(LocalDateTime.now(clock)),
                why, id);
        audit.record(opsLoginId, null, OpsAudit.Action.TRIAL_REJECT, "신청 " + id + "번: " + why, clientIp);
    }

    /** 처리 대기 신청을 잠그고 회사 이름·구간·비밀번호 해시를 읽는다. 없으면 404, 이미 처리했으면 409. */
    private Map<String, Object> lockPending(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT company_name, headcount_band, password_hash, status"
                + " FROM trial_application WHERE application_id = ? FOR UPDATE", id);
        if (rows.isEmpty()) {
            throw new TrialException(404, "신청을 찾을 수 없어요");
        }
        if (!"PENDING".equals(rows.get(0).get("status"))) {
            throw new TrialException(409, "이미 처리한 신청이에요");
        }
        return rows.get(0);
    }

    /**
     * 체험 고객사 생성. 한 트랜잭션이라 중간에 실패하면(코드 겹침·기준 법인 없음 등) 신청은 PENDING 그대로 남는다.
     * 감사 기록·알림은 성공한 뒤에 남긴다.
     */
    LocalDateTime provision(long id, String by, String clientIp) {
        LocalDateTime ends = tx.execute(s -> provisionInTx(id, by));
        audit.record(by, tenantIdOf(id), OpsAudit.Action.TRIAL_APPROVE, "신청 " + id + "번 체험 고객사 생성(종료 "
                + ends.toLocalDate() + ")", clientIp);
        return ends;
    }

    private LocalDateTime provisionInTx(long id, String by) {
        Map<String, Object> app = lockPending(id);
        String tenantId = tenantIdOf(id);
        String enterCd = enterCdOf(id);
        String slug = slugOf(id);
        String bizRegNo = bizRegNoOf(id);
        Integer dup = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM tenant WHERE tenant_id = ? OR slug = ?)"
                + " + (SELECT COUNT(*) FROM enter_company WHERE enter_cd = ? OR biz_reg_no = ?) FROM dual",
                Integer.class, tenantId, slug, enterCd, bizRegNo);
        if (dup != null && dup > 0) {
            throw new TrialException(409, "체험 고객사 코드가 이미 쓰이고 있어요. 운영자가 직접 확인해 주세요");
        }
        Integer source = jdbc.queryForObject("SELECT COUNT(*) FROM enter_company WHERE enter_cd = ?", Integer.class,
                sourceEnterCd);
        if (source == null || source == 0) {
            throw new TrialException(409, "기준 데이터를 복사할 기준 법인(" + sourceEnterCd + ")이 없어요");
        }
        String hash = (String) app.get("password_hash");
        if (hash == null) {
            throw new TrialException(409, "신청자 비밀번호가 없어 만들 수 없어요");
        }
        String company = (String) app.get("company_name");
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime ends = now.plusDays(trialDays);
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status, trial_ends_at) VALUES (?, ?, ?, 'TRIAL', ?)",
                tenantId, company, slug, Timestamp.valueOf(ends));
        TenantRoleService.copyDefaults(jdbc, tenantId);
        Date today = Date.valueOf(now.toLocalDate());
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES (?, ?, 'Y', ?)",
                    tenantId, m, today);
        }
        // 체험 고객사는 모듈 하위 옵션도 모두 켠다(#283).
        for (String o : TenantModuleOptions.ALL) {
            jdbc.update("INSERT INTO tenant_module_option (tenant_id, option_key, enabled, started_at) VALUES (?, ?, 'Y', ?)",
                    tenantId, o, today);
        }
        int headcount = TrialForm.BAND_HEADCOUNT.get((String) app.get("headcount_band"));
        enters.createInTenant(tenantId, by, enterCd, company, bizRegNo, sourceEnterCd, ADMIN_LOGIN_ID, hash, headcount);
        // 새 고객사의 유일한 관리자가 역할·법인 관리를 이어 갈 수 있도록 최초 계정에는 그룹 관리자도 부여한다.
        jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, ?)", enterCd,
                ADMIN_LOGIN_ID, AuthUser.ROLE_GROUP_ADMIN);
        demo.load(enterCd, now.toLocalDate());
        jdbc.update("UPDATE trial_application SET status = 'CREATED', tenant_id = ?, decided_by = ?, decided_at = ?,"
                + " password_hash = NULL WHERE application_id = ?", tenantId, by, Timestamp.valueOf(now), id);
        return ends;
    }

    /**
     * 데모 데이터 지우기(정식 전환 때 운영자가 누름). 해지 고객사는 하지 않는다. 지운 사원 수.
     * 데모 사원·부서를 다른 데이터가 쓰고 있으면 409(아무것도 지우지 않음).
     */
    public int clearDemo(String tenantId, String opsLoginId, String clientIp) {
        Integer removed;
        try {
            removed = tx.execute(s -> {
                List<String> st = jdbc.queryForList("SELECT status FROM tenant WHERE tenant_id = ? FOR UPDATE",
                        String.class, tenantId);
                if (st.isEmpty()) {
                    throw new TrialException(404, "고객사를 찾을 수 없어요");
                }
                if ("TERMINATED".equals(st.get(0))) {
                    throw new TrialException(409, "해지된 고객사는 데이터 파기 절차로 정리해요");
                }
                if (!demo.present(tenantId)) {
                    throw new TrialException(409, "지울 데모 데이터가 없어요");
                }
                return demo.clear(tenantId);
            });
        } catch (DataIntegrityViolationException e) {
            throw new TrialException(409, "데모 사원·부서를 쓰는 데이터(발령·결재·계정 연결 등)가 있어 지울 수 없어요."
                    + " 그 데이터를 먼저 정리해 주세요");
        }
        int n = removed == null ? 0 : removed;
        audit.record(opsLoginId, tenantId, OpsAudit.Action.TRIAL_DEMO_CLEAR, "데모 사원 " + n + "명·부서 삭제", clientIp);
        return n;
    }

    public boolean demoPresent(String tenantId) {
        return demo.present(tenantId);
    }

    private static LocalDateTime time(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }
}
