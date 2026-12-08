package com.glassehr.workperiod;

import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 마감 잠금(409)은 근태·연장근로·결재 등 여러 모듈 API 에서 난다(설계 5.2: 쓰는 서비스마다 {@link WorkPeriodGuard}).
 * 그래서 컨트롤러를 가리지 않고 가장 먼저 {"error": "..."} 형식으로 응답한다.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class WorkPeriodErrorHandler {

    @ExceptionHandler(WorkPeriodException.class)
    ResponseEntity<Map<String, Object>> workPeriod(WorkPeriodException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }
}
