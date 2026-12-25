package com.glassehr.payroll;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 급여 입력 원장 오류. 근태 마감 등 다른 모듈 API 에서 원장 쓰기가 실패해도 {"error": "..."}로 응답한다. */
public class PayrollInputException extends RuntimeException {

    private final HttpStatus status;

    public PayrollInputException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    static PayrollInputException badRequest(String message) {
        return new PayrollInputException(HttpStatus.BAD_REQUEST, message);
    }

    static PayrollInputException notFound(String message) {
        return new PayrollInputException(HttpStatus.NOT_FOUND, message);
    }

    static PayrollInputException forbidden(String message) {
        return new PayrollInputException(HttpStatus.FORBIDDEN, message);
    }

    static PayrollInputException conflict(String message) {
        return new PayrollInputException(HttpStatus.CONFLICT, message);
    }

    @RestControllerAdvice
    static class Handler {
        @ExceptionHandler(PayrollInputException.class)
        ResponseEntity<Map<String, Object>> handle(PayrollInputException e) {
            return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
        }
    }
}
