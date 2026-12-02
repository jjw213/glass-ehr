package com.glassehr.trial;

import com.glassehr.auth.PublicApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 무료체험 신청(#178). 로그인 전 공개 API 라 고객사·법인 데이터는 돌려주지 않는다(신청 번호와 미리 정한 회사 코드·아이디만).
 * 같은 IP·이메일 횟수 제한과 중복 체험 거부는 {@link TrialService#apply}가 한다. IP 는 getRemoteAddr(프록시 뒤면
 * server.forward-headers-strategy 를 켠다, TenantCodeThrottle 과 같다).
 */
@RestController
public class TrialController {

    private final TrialService trials;

    public TrialController(TrialService trials) {
        this.trials = trials;
    }

    @PostMapping("/api/trial-applications")
    @PublicApi
    public ResponseEntity<?> apply(@RequestBody(required = false) TrialForm body, HttpServletRequest req) {
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(trials.apply(body, req.getRemoteAddr()));
        } catch (TrialService.TrialException e) {
            return ResponseEntity.status(e.status()).cacheControl(CacheControl.noStore())
                    .body(Map.of("error", e.getMessage()));
        }
    }
}
