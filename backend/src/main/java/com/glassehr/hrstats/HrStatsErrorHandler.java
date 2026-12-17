package com.glassehr.hrstats;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 기본 인원현황 API 오류를 {"error": "..."} 형식으로 돌려준다. */
@RestControllerAdvice(assignableTypes = HrStatsController.class)
public class HrStatsErrorHandler {

    @ExceptionHandler(HrStatsException.class)
    ResponseEntity<Map<String, String>> hrStats(HrStatsException e) {
        return body(e.status(), e.getMessage());
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Map<String, String>> unreadable(MethodArgumentTypeMismatchException e) {
        return body(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요(기준일은 YYYY-MM-DD, 월은 YYYY-MM)");
    }

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}