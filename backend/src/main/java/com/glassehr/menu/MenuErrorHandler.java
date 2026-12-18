package com.glassehr.menu;

import com.glassehr.menu.MenuService.MenuException;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** 메뉴 API 오류를 {"error": "..."} 형식으로 돌려준다. */
@RestControllerAdvice(assignableTypes = {MenuController.class, MenuAdminController.class})
public class MenuErrorHandler {

    @ExceptionHandler(MenuException.class)
    ResponseEntity<Map<String, String>> menu(MenuException e) {
        return body(e.status(), e.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    ResponseEntity<Map<String, String>> unreadable(Exception e) {
        return body(HttpStatus.BAD_REQUEST, "요청 형식이 올바르지 않아요");
    }

    /** 같은 이름의 대메뉴를 동시에 만들면 UNIQUE 충돌 — 트랜잭션은 되돌려진다. */
    @ExceptionHandler(DuplicateKeyException.class)
    ResponseEntity<Map<String, String>> conflict(DuplicateKeyException e) {
        return body(HttpStatus.CONFLICT, "같은 이름의 대메뉴가 이미 있어요. 다시 시도해 주세요");
    }

    private static ResponseEntity<Map<String, String>> body(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Map.of("error", message));
    }
}
