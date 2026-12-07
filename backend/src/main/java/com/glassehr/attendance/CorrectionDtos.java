package com.glassehr.attendance;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 근태 정정(#32) API 요청·응답. 시각은 서울 지역 시각(분 단위로 자름). */
public final class CorrectionDtos {

    private CorrectionDtos() {
    }

    /** 사원 본인 정정 요청. 사원은 로그인 사용자로 정한다. */
    public record CreateRequest(
            @NotNull(message = "근무일을 입력해 주세요") LocalDate workDate,
            @NotNull(message = "출근 시각을 입력해 주세요") LocalDateTime inAt,
            @NotNull(message = "퇴근 시각을 입력해 주세요") LocalDateTime outAt,
            @NotBlank(message = "정정 사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자 이하로 입력해 주세요")
            String reason) {
    }

    /** 인사담당 직권 정정. 결재 없이 바로 반영하고 이력에 남긴다. */
    public record DirectRequest(
            @NotNull(message = "사원을 선택해 주세요") Long empId,
            @NotNull(message = "근무일을 입력해 주세요") LocalDate workDate,
            @NotNull(message = "출근 시각을 입력해 주세요") LocalDateTime inAt,
            @NotNull(message = "퇴근 시각을 입력해 주세요") LocalDateTime outAt,
            @NotBlank(message = "정정 사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자 이하로 입력해 주세요")
            String reason) {
    }

    /** 정정 한 건(변경 이력 한 줄). approvalId 는 사원 요청의 결재 문서(직권 정정이면 null). */
    public record CorrectionView(long correctionId, long empId, LocalDate workDate, LocalDateTime beforeInAt,
            LocalDateTime beforeOutAt, LocalDateTime inAt, LocalDateTime outAt, String reason,
            AttendanceCorrection.Origin origin, AttendanceCorrection.Status status, String requestedBy,
            LocalDateTime requestedAt, LocalDateTime decidedAt, Long approvalId) {

        static CorrectionView of(AttendanceCorrection c, Long approvalId) {
            return new CorrectionView(c.getCorrectionId(), c.getEmpId(), c.getWorkDate(), c.getBeforeInAt(),
                    c.getBeforeOutAt(), c.getInAt(), c.getOutAt(), c.getReason(), c.getOrigin(), c.getStatus(),
                    c.getRequestedBy(), c.getRequestedAt(), c.getDecidedAt(), approvalId);
        }
    }
}
