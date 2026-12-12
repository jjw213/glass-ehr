package com.glassehr.attendance;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 근태 예외 신청(결근·지각·조퇴, #285) API 요청·응답. */
public final class ExceptionRequestDtos {

    private ExceptionRequestDtos() {
    }

    /** 사원 본인 신청. 사원은 로그인 사용자로 정한다. minutes 는 지각·조퇴만(결근이면 비움). */
    public record CreateRequest(
            @NotNull(message = "근무일을 입력해 주세요") LocalDate workDate,
            @NotNull(message = "구분을 골라 주세요") AttendanceExceptionRequest.Kind kind,
            @Min(value = 1, message = "분은 1분 이상이어야 해요") @Max(value = 1440, message = "분이 너무 길어요")
            Integer minutes,
            @NotBlank(message = "사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자 이하로 입력해 주세요")
            String reason) {
    }

    /** 신청 한 건. approvalId 는 결재 문서(결재함 상세에서는 null). */
    public record ExceptionView(long requestId, long empId, LocalDate workDate, AttendanceExceptionRequest.Kind kind,
            Integer minutes, String reason, AttendanceExceptionRequest.Status status, LocalDateTime requestedAt,
            LocalDateTime decidedAt, Long approvalId) {

        static ExceptionView of(AttendanceExceptionRequest r, Long approvalId) {
            return new ExceptionView(r.getRequestId(), r.getEmpId(), r.getWorkDate(), r.getKind(), r.getMinutes(),
                    r.getReason(), r.getStatus(), r.getRequestedAt(), r.getDecidedAt(), approvalId);
        }
    }
}
