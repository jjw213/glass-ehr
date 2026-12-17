package com.glassehr.hrstats;

import org.springframework.http.HttpStatus;

/** 기본 인원현황 API 오류. 상태 코드와 화면에 보일 메시지. */
public class HrStatsException extends RuntimeException {

    private final HttpStatus status;

    public HrStatsException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    static HrStatsException notFound(String message) {
        return new HrStatsException(HttpStatus.NOT_FOUND, message);
    }

    static HrStatsException badRequest(String message) {
        return new HrStatsException(HttpStatus.BAD_REQUEST, message);
    }

    static HrStatsException forbidden(String message) {
        return new HrStatsException(HttpStatus.FORBIDDEN, message);
    }
}