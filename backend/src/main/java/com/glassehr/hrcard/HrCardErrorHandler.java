package com.glassehr.hrcard;

import com.glassehr.document.DocumentException;
import com.glassehr.employee.EmployeeException;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 인사기록카드 API 오류를 {"error": "..."} 형식으로 돌려준다. */
@RestControllerAdvice(assignableTypes = HrCardController.class)
public class HrCardErrorHandler {

    @ExceptionHandler(HrCardException.class)
    ResponseEntity<Map<String, String>> card(HrCardException e) {
        return body(e.status(), e.getMessage());
    }

    /** 양식 문제(사용 안 함·버전 없음·치환 실패). */
    @ExceptionHandler(DocumentException.class)
    ResponseEntity<Map<String, String>> document(DocumentException e) {
        return body(e.status(), e.getMessage());
    }

    /** 주민등록번호 원문 권한 없음(403) 등. */
    @ExceptionHandler(EmployeeException.class)
    ResponseEntity<Map<String, String>> employee(EmployeeException e) {
        return body(e.status(), e.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, String>> unreadable(Exception e) {
        return body(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요");
    }

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
