package com.glassehr.attendance;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 휴가 신청 API(#34) 요청·응답. 일수는 분수(분자·분모)와 화면용 문자열(예: "1/2")을 함께 준다. */
public final class LeaveDtos {

    private LeaveDtos() {
    }

    /** 증빙 파일. 내용은 Base64. 형식은 파일 앞부분으로 판정한다(PDF·PNG·JPG). */
    public record ProofUpload(@NotBlank @Size(max = 255) String fileName, @NotBlank String contentBase64) {
    }

    public record CreateRequest(
            @NotBlank @Size(max = 30) String leaveTypeCode,
            @NotNull LeaveRequest.Unit unit,
            @NotNull @JsonFormat(pattern = "yyyy-MM-dd") LocalDate startDate,
            @NotNull @JsonFormat(pattern = "yyyy-MM-dd") LocalDate endDate,
            @Size(max = 500) String reason,
            @Valid ProofUpload proof,
            BirthInput birth) {

        public CreateRequest(String leaveTypeCode, LeaveRequest.Unit unit, LocalDate startDate, LocalDate endDate,
                String reason, ProofUpload proof) {
            this(leaveTypeCode, unit, startDate, endDate, reason, proof, null);
        }
    }

    /**
     * 출산 정보(출산전후휴가·배우자 출산휴가, #36). 임신·출산 민감정보라 신청자·결재자·전체 조회 권한자만 본다.
     * multipleBirth·premature·prenatalSplitReason 은 출산전후휴가만 쓴다.
     */
    public record BirthInput(
            @JsonFormat(pattern = "yyyy-MM-dd") LocalDate dueDate,
            @JsonFormat(pattern = "yyyy-MM-dd") LocalDate birthDate,
            Boolean multipleBirth,
            Boolean premature,
            LeaveRequest.SplitReason prenatalSplitReason) {
    }

    /** paid = 그날 유급 여부(법정휴가는 legal_rate 유급 일수까지만 유급). */
    public record DayView(LocalDate date, String leaveKind, int leaveMinutes, String days, boolean paid) {
    }

    /**
     * 휴가 신청 한 건. 반려 사유는 연차면 사용자의 시기변경권(근로기준법 제60조 제5항 단서) 행사 기록이다.
     * birth = 출산 정보(법정휴가만, 없으면 null). 신청자·결재자·전체 조회 권한자에게만 주는 응답이다.
     */
    public record LeaveView(long requestId, long empId, String leaveTypeCode, String leaveTypeName,
            String processType, boolean paid, String unit, LocalDate startDate, LocalDate endDate, long daysNum,
            long daysDen, String days, String reason, String status, String rejectReason, boolean hasProof,
            String proofFileName, LocalDateTime requestedAt, LocalDateTime decidedAt, Long approvalId,
            List<DayView> leaveDays, LeaveRequest.BirthInfo birth) {
    }

    /** 연차 발생분 하나의 잔여. pending = 결재 중 신청이 잡아 둔 일수. */
    public record AnnualGrantView(String accrualKind, LocalDate grantDate, LocalDate lastUsableDate, String accrued,
            String used, String pending, String remaining, boolean usableToday) {
    }

    /** 약정·무급 휴가 종류별 올해 사용(승인+결재 중)과 연간 한도(없으면 null). */
    public record TypeUsageView(String leaveTypeCode, String leaveTypeName, String processType, int year,
            String used, String limit, String remaining) {
    }

    /** 잔여 조회. annualRemainingToday = 오늘 쓸 수 있는 발생분의 남은 일수 합(결재 중 차감 후). */
    public record BalanceView(long empId, LocalDate asOf, String annualRemainingToday, List<AnnualGrantView> grants,
            List<TypeUsageView> types) {
    }

    /**
     * 팀 휴가 현황의 한 건. 증빙은 보이지 않는다(#162): leaveTypeName 은 본인·결재선·인사담당자에게는 실제 이름, 다른 팀원에게는
     * 종류별 '팀원에게 보일 이름'. reason 은 본인·결재선·인사담당자이거나 사유 숨김이 꺼진 종류일 때만 있고 그 밖은 null.
     */
    public record TeamLeaveView(long requestId, long empId, String empName, String leaveTypeName, String unit,
            LocalDate startDate, LocalDate endDate, String status, List<LocalDate> leaveDates, String reason) {

        public TeamLeaveView(long requestId, long empId, String empName, String leaveTypeName, String unit,
                LocalDate startDate, LocalDate endDate, String status, List<LocalDate> leaveDates) {
            this(requestId, empId, empName, leaveTypeName, unit, startDate, endDate, status, leaveDates, null);
        }
    }

    public record TeamView(Long deptId, LocalDate from, LocalDate to, List<TeamLeaveView> leaves) {
    }
}
