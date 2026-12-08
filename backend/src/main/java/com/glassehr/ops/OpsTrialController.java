package com.glassehr.ops;

import com.glassehr.trial.TrialService;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 운영자 콘솔의 무료체험 관리(#178): 신청 목록·승인(체험 고객사 생성)·거절, 정식 전환 때 데모 데이터 지우기.
 * 모든 작업을 운영자 감사 기록에 남긴다(TrialService).
 */
@RestController
@OpsApi
public class OpsTrialController {

    public record RejectRequest(String reason) {
    }

    public record ApproveResult(String tenantId, LocalDateTime trialEndsAt) {
    }

    public record DemoState(boolean present) {
    }

    private final TrialService trials;

    public OpsTrialController(TrialService trials) {
        this.trials = trials;
    }

    @GetMapping("/api/ops/trial-applications")
    public ResponseEntity<List<TrialService.Row>> list(OpsUser user, HttpServletRequest req) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(trials.list(user.loginId(), req.getRemoteAddr()));
    }

    @PostMapping("/api/ops/trial-applications/{id}/approve")
    public ResponseEntity<?> approve(@PathVariable long id, OpsUser user, HttpServletRequest req) {
        return run(() -> new ApproveResult("TR" + id, trials.approve(id, user.loginId(), req.getRemoteAddr())));
    }

    @PostMapping("/api/ops/trial-applications/{id}/reject")
    public ResponseEntity<?> reject(@PathVariable long id, @RequestBody(required = false) RejectRequest body,
            OpsUser user, HttpServletRequest req) {
        return run(() -> {
            trials.reject(id, body == null ? null : body.reason(), user.loginId(), req.getRemoteAddr());
            return Map.of("status", "REJECTED");
        });
    }

    /** 데모 데이터가 남아 있는가(콘솔이 지우기 버튼을 보여 줄지 정한다). */
    @GetMapping("/api/ops/tenants/{tenantId}/demo-data")
    public ResponseEntity<DemoState> demoData(@PathVariable String tenantId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new DemoState(trials.demoPresent(tenantId)));
    }

    @DeleteMapping("/api/ops/tenants/{tenantId}/demo-data")
    public ResponseEntity<?> clearDemo(@PathVariable String tenantId, OpsUser user, HttpServletRequest req) {
        return run(() -> Map.of("removedEmployees", trials.clearDemo(tenantId, user.loginId(), req.getRemoteAddr())));
    }

    private static ResponseEntity<?> run(Supplier<Object> work) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(work.get());
        } catch (TrialService.TrialException e) {
            return ResponseEntity.status(e.status()).cacheControl(CacheControl.noStore())
                    .body(Map.of("error", e.getMessage()));
        }
    }
}
