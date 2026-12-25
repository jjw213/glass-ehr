package com.glassehr.ops;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영자 콘솔 API(#176 조회, #177 고객사 상세·상태 변경·모듈 켜기/끄기, docs/saas-design.md 2장). 운영자는 고객사 밖에 있어 모든 고객사를 본다.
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
    private final OpsTenantService tenants;

    public OpsConsoleController(JdbcTemplate jdbc, OpsAudit audit, OpsTenantService tenants) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.tenants = tenants;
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

    /** 상태 변경 요청. trialEndsAt 은 TRIAL 일 때만. */
    public record StatusRequest(String status, LocalDateTime trialEndsAt, String reason) {
    }

    /** 모듈 켜기/끄기 요청. startedAt 이 없으면 기존 시작일, 처음이면 오늘. */
    public record ModuleRequest(Boolean enabled, LocalDate startedAt, LocalDate endsAt) {
    }

    /** 고객사 상세(#177): 법인·사원 수·최근 로그인·모듈. 조회도 감사 기록에 남긴다. 없는 고객사는 404. */
    @GetMapping("/api/ops/tenants/{tenantId}")
    public ResponseEntity<?> tenant(@PathVariable String tenantId, OpsUser user, HttpServletRequest req) {
        Optional<OpsTenantService.Detail> d = tenants.detail(tenantId);
        if (d.isEmpty()) {
            return error(HttpStatus.NOT_FOUND, "고객사를 찾을 수 없어요");
        }
        audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_DETAIL_VIEW, null, req.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(d.get());
    }

    /** 고객사 상태 변경(#177). 사유 필수, 해지(TERMINATED)는 이 API 로 하지 않는다. */
    @PutMapping("/api/ops/tenants/{tenantId}/status")
    public ResponseEntity<?> changeStatus(@PathVariable String tenantId,
            @RequestBody(required = false) StatusRequest body, OpsUser user, HttpServletRequest req) {
        if (body == null) {
            return error(HttpStatus.BAD_REQUEST, "바꿀 상태와 사유를 입력해 주세요");
        }
        try {
            tenants.changeStatus(tenantId, body.status(), body.trialEndsAt(), body.reason(), user,
                    req.getRemoteAddr());
        } catch (OpsTenantService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (OpsTenantService.InvalidException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        return ResponseEntity.noContent().build();
    }

    /** 모듈 켜기/끄기·기간(#177). 필수 모듈은 끌 수 없다. */
    @PutMapping("/api/ops/tenants/{tenantId}/modules/{moduleId}")
    public ResponseEntity<?> setModule(@PathVariable String tenantId, @PathVariable String moduleId,
            @RequestBody(required = false) ModuleRequest body, OpsUser user, HttpServletRequest req) {
        if (body == null || body.enabled() == null) {
            return error(HttpStatus.BAD_REQUEST, "켜기·끄기를 골라 주세요");
        }
        try {
            return ResponseEntity.ok(tenants.setModule(tenantId, moduleId, body.enabled(), body.startedAt(),
                    body.endsAt(), user, req.getRemoteAddr()));
        } catch (OpsTenantService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (OpsTenantService.InvalidException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** 모듈 하위 옵션 켜기/끄기·기간(#283). 요청 형식은 모듈과 같다. 없는 옵션·고객사는 404. */
    @PutMapping("/api/ops/tenants/{tenantId}/options/{optionKey}")
    public ResponseEntity<?> setOption(@PathVariable String tenantId, @PathVariable String optionKey,
            @RequestBody(required = false) ModuleRequest body, OpsUser user, HttpServletRequest req) {
        if (body == null || body.enabled() == null) {
            return error(HttpStatus.BAD_REQUEST, "켜기·끄기를 골라 주세요");
        }
        try {
            return ResponseEntity.ok(tenants.setOption(tenantId, optionKey, body.enabled(), body.startedAt(),
                    body.endsAt(), user, req.getRemoteAddr()));
        } catch (OpsTenantService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (OpsTenantService.InvalidException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** 해지 예약 요청(#429). acknowledged = 진행 중 작업이 있어도 알고 진행. */
    public record TerminationRequest(LocalDate endsAt, String reason, Boolean acknowledged) {
    }

    /** 해지 예약 취소 요청(#429). */
    public record CancelRequest(String reason) {
    }

    /** 모듈 해지 예약 확인(#429): 지금 종료일·읽기 전용 기간·진행 중 작업 건수. 조회도 감사 기록에 남긴다. */
    @GetMapping("/api/ops/tenants/{tenantId}/modules/{moduleId}/termination")
    public ResponseEntity<?> termination(@PathVariable String tenantId, @PathVariable String moduleId, OpsUser user,
            HttpServletRequest req) {
        try {
            OpsTenantService.Termination t = tenants.termination(tenantId, moduleId);
            audit.record(user.loginId(), tenantId, OpsAudit.Action.TENANT_DETAIL_VIEW, "해지 예약 확인 " + moduleId,
                    req.getRemoteAddr());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(t);
        } catch (OpsTenantService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (OpsTenantService.InvalidException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /**
     * 모듈 해지 예약·종료일 변경(#429). 사유 필수. 진행 중 작업이 있는데 acknowledged 가 없으면 409 와 건수
     * ({@code {error, pending}}). 필수 모듈 400.
     */
    @PutMapping("/api/ops/tenants/{tenantId}/modules/{moduleId}/termination")
    public ResponseEntity<?> scheduleTermination(@PathVariable String tenantId, @PathVariable String moduleId,
            @RequestBody(required = false) TerminationRequest body, OpsUser user, HttpServletRequest req) {
        if (body == null) {
            return error(HttpStatus.BAD_REQUEST, "종료일과 사유를 입력해 주세요");
        }
        try {
            return ResponseEntity.ok(tenants.scheduleEnd(tenantId, moduleId, body.endsAt(), body.reason(),
                    Boolean.TRUE.equals(body.acknowledged()), user, req.getRemoteAddr()));
        } catch (OpsTenantService.PendingWorkException e) {
            return ResponseEntity.status(HttpStatus.CONFLICT).cacheControl(CacheControl.noStore())
                    .body(Map.of("error", e.getMessage(), "pending", e.pending()));
        } catch (OpsTenantService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (OpsTenantService.InvalidException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /** 모듈 해지 예약 취소(#429). 종료일 전까지, 사유 필수. */
    @PostMapping("/api/ops/tenants/{tenantId}/modules/{moduleId}/termination/cancel")
    public ResponseEntity<?> cancelTermination(@PathVariable String tenantId, @PathVariable String moduleId,
            @RequestBody(required = false) CancelRequest body, OpsUser user, HttpServletRequest req) {
        try {
            return ResponseEntity.ok(tenants.cancelEnd(tenantId, moduleId, body == null ? null : body.reason(), user,
                    req.getRemoteAddr()));
        } catch (OpsTenantService.NotFoundException e) {
            return error(HttpStatus.NOT_FOUND, e.getMessage());
        } catch (OpsTenantService.InvalidException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String msg) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", msg));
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
