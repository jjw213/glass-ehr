package com.glassehr.attendance;

import com.glassehr.code.WorkRecognition;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 근태 구분 신청(출장·외근·재택·교육 등, #374) API 요청·응답. */
public final class AttendanceTypeRequestDtos {

    private AttendanceTypeRequestDtos() {
    }

    /**
     * 신청. code 는 처리방식 WORK 이고 결재 필요로 표시된 근태코드. unit 은 코드 속성이 허용한 단위. half 는 반일만,
     * startMin·endMin(근무일 0시부터 분, 다음 날이면 1440 이상)은 시간 단위만(하루만). empId 는 대리 등록(/proxy)에서만.
     */
    public record CreateRequest(
            Long empId,
            @NotBlank(message = "구분을 골라 주세요") @Size(max = 30, message = "구분 코드가 너무 길어요") String code,
            @NotNull(message = "시작일을 입력해 주세요") LocalDate fromDate,
            @NotNull(message = "종료일을 입력해 주세요") LocalDate toDate,
            @NotNull(message = "단위를 골라 주세요") WorkRecognition.Unit unit,
            AttendanceTypeRequest.HalfPart half,
            @Min(value = 0, message = "시작 시각이 잘못됐어요") @Max(value = 2878, message = "시작 시각이 잘못됐어요")
            Integer startMin,
            @Min(value = 1, message = "끝 시각이 잘못됐어요") @Max(value = 2879, message = "끝 시각이 잘못됐어요")
            Integer endMin,
            @Size(max = 200, message = "장소는 200자 이하로 입력해 주세요") String place,
            @NotBlank(message = "사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자 이하로 입력해 주세요")
            String reason,
            @Valid LeaveDtos.ProofUpload proof) {
    }

    /** 승인된 신청의 취소 요청. */
    public record CancelRequest(
            @NotBlank(message = "취소 사유를 입력해 주세요") @Size(max = 500, message = "사유는 500자 이하로 입력해 주세요")
            String reason) {
    }

    /** 신청 화면에서 고를 수 있는 근태 구분(사용 중, 처리방식 WORK, 결재 필요). */
    public record CodeOption(String code, String name, WorkRecognition recognition, List<WorkRecognition.Unit> units,
            boolean recordExempt, boolean placeRequired, boolean proofRequired) {
    }

    /** 신청 한 건. approvalId 는 결재 문서(결재함 상세에서는 null). cancelStatus 는 마지막 취소 요청 상태. */
    public record TypeRequestView(long requestId, long empId, String code, LocalDate fromDate, LocalDate toDate,
            WorkRecognition.Unit unit, AttendanceTypeRequest.HalfPart half, Integer startMin, Integer endMin,
            String place, String reason, boolean hasProof, String proofFileName,
            AttendanceTypeRequest.Status status, LocalDateTime requestedAt, LocalDateTime decidedAt, Long approvalId,
            String registeredBy, AttendanceTypeCancel.Status cancelStatus) {

        static TypeRequestView of(AttendanceTypeRequest r, Long approvalId, AttendanceTypeCancel.Status cancel) {
            return new TypeRequestView(r.getRequestId(), r.getEmpId(), r.getCode(), r.getFromDate(), r.getToDate(),
                    r.getUnit(), r.getHalfPart(), r.getStartMin(), r.getEndMin(), r.getPlace(), r.getReason(),
                    r.hasProof(), r.getProofFileName(), r.getStatus(), r.getRequestedAt(), r.getDecidedAt(),
                    approvalId, r.getRegisteredBy(), cancel);
        }
    }

    /** 취소 결재 문서 상세(결재함). request 는 취소할 원 신청. */
    public record CancelView(long cancelId, String reason, AttendanceTypeCancel.Status status, String requestedBy,
            LocalDateTime requestedAt, LocalDateTime decidedAt, TypeRequestView request) {
    }
}
