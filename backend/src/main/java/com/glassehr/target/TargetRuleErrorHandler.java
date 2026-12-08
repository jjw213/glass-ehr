package com.glassehr.target;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 대상자 조건 API 오류를 {"error": "..."}로 돌려준다(공통코드·조직 API와 같은 형식). */
@RestControllerAdvice(assignableTypes = TargetRuleController.class)
public class TargetRuleErrorHandler {

    @ExceptionHandler(TargetRuleException.class)
    ResponseEntity<Map<String, String>> rule(TargetRuleException e) {
        return body(e.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Map<String, String>> invalid(MethodArgumentNotValidException e) {
        return body("페이지·크기(1~200)를 확인해 주세요");
    }

    /** 알 수 없는 field·op·unit 값, 날짜 형식 오류. */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException e) {
        return body("대상자 조건 형식이 올바르지 않아요(알 수 없는 항목·연산이거나 날짜가 YYYY-MM-DD 가 아님)");
    }

    private static ResponseEntity<Map<String, String>> body(String msg) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(Map.of("error", msg));
    }
}
