package com.glassehr.workperiod;

import org.springframework.http.HttpStatus;

/** 작업 흐름·마감 오류. 잠긴 월 수정은 409({@link #locked}). 어느 API 에서 나도 {@link WorkPeriodErrorHandler}가 응답한다. */
public class WorkPeriodException extends RuntimeException {

    private final HttpStatus status;

    public WorkPeriodException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() {
        return status;
    }

    static WorkPeriodException locked(String message) {
        return new WorkPeriodException(HttpStatus.CONFLICT, message);
    }

    static WorkPeriodException conflict(String message) {
        return new WorkPeriodException(HttpStatus.CONFLICT, message);
    }

    static WorkPeriodException badRequest(String message) {
        return new WorkPeriodException(HttpStatus.BAD_REQUEST, message);
    }

    static WorkPeriodException forbidden(String message) {
        return new WorkPeriodException(HttpStatus.FORBIDDEN, message);
    }

    static WorkPeriodException notFound(String message) {
        return new WorkPeriodException(HttpStatus.NOT_FOUND, message);
    }
}
