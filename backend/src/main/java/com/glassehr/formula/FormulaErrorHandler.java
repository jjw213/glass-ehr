package com.glassehr.formula;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 계산식 API 오류를 400 {"error", "code", "line", "column"}으로 돌려준다(설계 2.4 — 줄·칸, 위치 없으면 0). */
@RestControllerAdvice(assignableTypes = FormulaController.class)
public class FormulaErrorHandler {

    @ExceptionHandler(FormulaException.class)
    ResponseEntity<Map<String, Object>> formula(FormulaException e) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getMessage());
        body.put("code", e.code().name());
        body.put("line", e.line());
        body.put("column", e.column());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(body);
    }

    /** 알 수 없는 단위, 숫자가 아닌 예시 값. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, Object>> unreadable(HttpMessageNotReadableException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", "요청 형식이 올바르지 않아요(알 수 없는 단위이거나 예시 값이 숫자가 아님)"));
    }
}
