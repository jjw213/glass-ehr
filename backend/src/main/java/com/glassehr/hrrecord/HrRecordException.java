package com.glassehr.hrrecord;

import org.springframework.http.HttpStatus;

/** 가족·학력·자격 API 오류. 상태 코드와 화면에 보일 메시지. */
public class HrRecordException extends RuntimeException {

    private final HttpStatus status;

    public HrRecordException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    static HrRecordException notFound(String message) {
        return new HrRecordException(HttpStatus.NOT_FOUND, message);
    }

    static HrRecordException badRequest(String message) {
        return new HrRecordException(HttpStatus.BAD_REQUEST, message);
    }

    static HrRecordException forbidden(String message) {
        return new HrRecordException(HttpStatus.FORBIDDEN, message);
    }
}