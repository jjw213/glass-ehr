package com.glassehr.hrcard;

import org.springframework.http.HttpStatus;

/** 인사기록카드 출력 오류(#295). 상태 코드와 화면에 보여 줄 메시지를 함께 든다. */
public class HrCardException extends RuntimeException {

    private final HttpStatus status;

    public HrCardException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    static HrCardException badRequest(String message) {
        return new HrCardException(HttpStatus.BAD_REQUEST, message);
    }

    static HrCardException notFound(String message) {
        return new HrCardException(HttpStatus.NOT_FOUND, message);
    }
}
