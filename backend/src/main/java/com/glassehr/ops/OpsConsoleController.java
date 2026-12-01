package com.glassehr.ops;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영자 콘솔 조회 API(#176, docs/saas-design.md 2장). 읽기 전용이다. 운영자는 고객사 밖에 있어 모든 고객사를 본다.
 * 조회할 때마다 감사 기록을 남긴다.
 */
@RestController
@OpsApi
public class OpsConsoleController {

    /**
     * 고객사 목록 한 줄. 사원 수는 퇴직(RETIRED)을 뺀 재직·휴직 사원 수, 체험 만료일은 TRIAL 일 때만 있다.
     */
    public record TenantRow(String tenantId, String tenantName, String status, long enterCount, long employeeCount,
            LocalDateTime trialEndsAt) {
    }

    private final JdbcTemplate jdbc;
    private final OpsAudit audit;

    public OpsConsoleController(JdbcTemplate jdbc, OpsAudit audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @GetMapping("/api/ops/tenants")
    public ResponseEntity<List<TenantRow>> tenants(OpsUser user, HttpServletRequest req) {
        List<TenantRow> rows = jdbc.query("SELECT t.tenant_id, t.tenant_name, t.status, t.trial_ends_at,"
                + " (SELECT COUNT(*) FROM enter_company c WHERE c.tenant_id = t.tenant_id) AS enter_count,"
                + " (SELECT COUNT(*) FROM employee e JOIN enter_company c ON c.enter_cd = e.enter_cd"
                + "   WHERE c.tenant_id = t.tenant_id AND NVL(e.emp_status, 'ACTIVE') <> 'RETIRED') AS emp_count"
                + " FROM tenant t ORDER BY t.tenant_id", (rs, i) -> {
                    Timestamp trial = rs.getTimestamp("trial_ends_at");
                    return new TenantRow(rs.getString("tenant_id"), rs.getString("tenant_name"),
                            rs.getString("status"), rs.getLong("enter_count"), rs.getLong("emp_count"),
                            trial == null ? null : trial.toLocalDateTime());
                });
        audit.record(user.loginId(), null, OpsAudit.Action.TENANT_LIST_VIEW, rows.size() + "건", req.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    /** 운영자 작업 감사 기록(최근 200건). {@code tenantId}를 주면 그 고객사 기록만. */
    @GetMapping("/api/ops/audit-logs")
    public ResponseEntity<List<OpsAudit.Entry>> auditLogs(@RequestParam(required = false) String tenantId,
            OpsUser user, HttpServletRequest req) {
        List<OpsAudit.Entry> rows = audit.recent(tenantId);
        audit.record(user.loginId(), null, OpsAudit.Action.AUDIT_LOG_VIEW,
                tenantId == null || tenantId.isBlank() ? null : "고객사 " + tenantId.strip(), req.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }
}
