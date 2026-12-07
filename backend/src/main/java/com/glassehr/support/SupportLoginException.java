package com.glassehr.support;

import org.springframework.http.HttpStatus;

/** 지원 전환 시작·검색 거부(상태 코드와 화면 문구). */
public class SupportLoginException extends RuntimeException {

    private final HttpStatus status;

    public SupportLoginException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
