package com.glassehr.ops;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.RrnKeyMigration;
import com.glassehr.employee.TenantKeyRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 고객사 주민등록번호 키 관리(#179, docs/rrn-design.md 7장). 운영자만 쓴다. 키 값은 응답·감사 기록에 넣지 않는다.
 * <ul>
 *   <li>GET: 진행률(지금 키 버전, 전체·남은 행 수)</li>
 *   <li>POST rotate: DEK 교체 + 그 고객사 주민등록번호 재암호화</li>
 *   <li>POST reencrypt: 남은 행 재암호화 이어 하기(실패 행 재시도)</li>
 *   <li>DELETE: 계약 종료(TERMINATED) 고객사 키 파기 = 암호학적 파기. 되돌릴 수 없다.</li>
 * </ul>
 * 마스터 키 교체(다시 감싸기)는 새 키를 환경변수로 넣고 재기동할 때 기동 배치가 한다.
 */
@RestController
@OpsApi
public class OpsRrnKeyController {

    private final RrnKeyMigration migration;
    private final TenantKeyRepository store;
    private final OpsAudit audit;

    public OpsRrnKeyController(RrnKeyMigration migration, TenantKeyRepository store, OpsAudit audit) {
        this.migration = migration;
        this.store = store;
        this.audit = audit;
    }

    @GetMapping("/api/ops/tenants/{tenantId}/rrn-key")
    public ResponseEntity<?> progress(@PathVariable String tenantId, OpsUser user, HttpServletRequest req) {
        return run(tenantId, user, req, OpsAudit.Action.RRN_KEY_VIEW, () -> migration.progress(tenantId));
    }

    @PostMapping("/api/ops/tenants/{tenantId}/rrn-key/rotate")
    public ResponseEntity<?> rotate(@PathVariable String tenantId, OpsUser user, HttpServletRequest req) {
        return run(tenantId, user, req, OpsAudit.Action.RRN_KEY_ROTATE, () -> migration.rotate(tenantId));
    }

    @PostMapping("/api/ops/tenants/{tenantId}/rrn-key/reencrypt")
    public ResponseEntity<?> reencrypt(@PathVariable String tenantId, OpsUser user, HttpServletRequest req) {
        return run(tenantId, user, req, OpsAudit.Action.RRN_REENCRYPT, () -> migration.reencrypt(tenantId));
    }

    @DeleteMapping("/api/ops/tenants/{tenantId}/rrn-key")
    public ResponseEntity<?> destroy(@PathVariable String tenantId, OpsUser user, HttpServletRequest req) {
        return run(tenantId, user, req, OpsAudit.Action.RRN_KEY_DESTROY, () -> {
            migration.destroy(tenantId);
            return migration.progress(tenantId);
        });
    }

    private ResponseEntity<?> run(String tenantId, OpsUser user, HttpServletRequest req, OpsAudit.Action action,
            Supplier<RrnKeyMigration.Progress> work) {
        if (!store.tenantExists(tenantId)) {
            return error(HttpStatus.NOT_FOUND, "고객사를 찾을 수 없어요");
        }
        try {
            RrnKeyMigration.Progress p = work.get();
            audit.record(user.loginId(), tenantId, action,
                    "전체 " + p.total() + "건, 남은 " + p.pending() + "건, 실패 " + p.failed() + "건", req.getRemoteAddr());
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(p);
        } catch (RrnKeyMigration.Conflict e) {
            audit.record(user.loginId(), tenantId, action, "거부: " + e.getMessage(), req.getRemoteAddr());
            return error(HttpStatus.CONFLICT, e.getMessage());
        } catch (RrnCrypto.KeyNotConfiguredException e) {
            audit.record(user.loginId(), tenantId, action, "거부: 키 없음", req.getRemoteAddr());
            return error(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String msg) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(Map.of("error", msg));
    }
}
