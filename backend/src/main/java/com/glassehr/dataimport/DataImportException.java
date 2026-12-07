package com.glassehr.dataimport;

import org.springframework.http.HttpStatus;

/** 가져오기 오류. 메시지는 사용자에게 그대로 보여 준다(칸 값·고유식별정보는 넣지 않는다). */
public class DataImportException extends RuntimeException {

    private final HttpStatus status;

    public DataImportException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }
}
