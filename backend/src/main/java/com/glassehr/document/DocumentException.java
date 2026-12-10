package com.glassehr.document;

import org.springframework.http.HttpStatus;

/** 문서 양식 API 오류. 상태 코드와 화면에 보일 메시지. */
public class DocumentException extends RuntimeException {

    private final HttpStatus status;

    public DocumentException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    static DocumentException notFound(String message) {
        return new DocumentException(HttpStatus.NOT_FOUND, message);
    }

    static DocumentException badRequest(String message) {
        return new DocumentException(HttpStatus.BAD_REQUEST, message);
    }

    static DocumentException conflict(String message) {
        return new DocumentException(HttpStatus.CONFLICT, message);
    }
}
