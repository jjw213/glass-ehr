package com.glassehr.attendance;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 근태 예외 신청(결근·지각·조퇴·외출, #285·#286) API 요청·응답. */
public final class ExceptionRequestDtos {

    private ExceptionRequestDtos() {
    }

    /**
     * 신청. code 는 근태코드(ATTENDANCE_TYPE) 값이고 처리방식(결근·지각·조퇴·외출)으로 동작이 정해진다.
     * minutes 는 지각·조퇴만, outingStartMin·outingEndMin(근무일 0시부터 분, 각 시각이 다음 날이면 1440 이상)은 외출만.
     * empId 는 관리자 대리 등록(/proxy)에서만 쓰고 본인 신청에서는 무시한다(사원은 로그인 사용자).
     */
    public record CreateRequest(
            Long empId,
            @NotNull(message = "근무일을 입력해 주세요") LocalDate workDate,
            @NotBlank(message = "구분을 골라 주세요") @Size(max = 30, message = "구분 코드가 너무 길어요") String code,
            @Min(value = 1, message = "분은 1분 이상이어야 해요") @Max(value = 1440, message = "분이 너무 길어요")
            Integer minutes,
            @Min(value = 0, message = "외출 시작 시각이 잘못됐어요") @Max(value = 2878, message = "외출 시작 시각이 잘못됐어요")
            Integer outingStartMin,
            @Min(value = 1, message = "외출 끝 시각이 잘못됐어요") @Max(value = 2879, message = "외출 끝 시각이 잘못됐어요")
            Integer outingEndMin,
            @NotBlank(message = "사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자 이하로 입력해 주세요")
            String reason) {
    }

    /** 승인된 신청의 취소 요청. */
    public record CancelRequest(
            @NotBlank(message = "취소 사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자 이하로 입력해 주세요")
            String reason) {
    }

    /** 신청 화면에서 고를 수 있는 예외 근태코드(사용 중인 것만). kind 는 처리방식. */
    public record CodeOption(String code, String name, AttendanceExceptionRequest.Kind kind) {
    }

    /**
     * 신청 한 건. approvalId 는 결재 문서(결재함 상세에서는 null). cancelStatus 는 마지막 취소 요청 상태(없으면 null).
     */
    public record ExceptionView(long requestId, long empId, LocalDate workDate, String code,
            AttendanceExceptionRequest.Kind kind, Integer minutes, Integer outingStartMin, Integer outingEndMin,
            String reason, AttendanceExceptionRequest.Status status, LocalDateTime requestedAt,
            LocalDateTime decidedAt, Long approvalId, String registeredBy,
            AttendanceExceptionCancel.Status cancelStatus) {

        static ExceptionView of(AttendanceExceptionRequest r, Long approvalId) {
            return of(r, approvalId, null);
        }

        static ExceptionView of(AttendanceExceptionRequest r, Long approvalId,
                AttendanceExceptionCancel.Status cancelStatus) {
            return new ExceptionView(r.getRequestId(), r.getEmpId(), r.getWorkDate(), r.getCode(), r.getKind(),
                    r.getMinutes(), r.getOutingStartMin(), r.getOutingEndMin(), r.getReason(), r.getStatus(),
                    r.getRequestedAt(), r.getDecidedAt(), approvalId, r.getRegisteredBy(), cancelStatus);
        }
    }

    /** 취소 결재 문서 상세(결재함). request 는 취소할 원 신청. */
    public record CancelView(long cancelId, String reason, AttendanceExceptionCancel.Status status,
            String requestedBy, LocalDateTime requestedAt, LocalDateTime decidedAt, ExceptionView request) {
    }
}
