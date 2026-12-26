package com.glassehr.appointment;

import com.glassehr.appointment.HrAppointment.Snapshot;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 인사발령 API 요청·응답 형식. 길이 제한은 V014 컬럼 길이와 같다. */
public final class AppointmentDtos {

    private AppointmentDtos() {
    }

    /**
     * 등록·수정 요청. 이후 값은 발령 유형이 바꾸는 항목만 보낸다(그 밖의 항목은 이전 값을 그대로 옮긴다).
     * 사유 필수 여부는 발령코드별 사유 규칙(#142)을 서비스가 검사한다. retireReasonCode 는 퇴직 처리방식 발령에만.
     */
    public record AppointmentRequest(
            @NotBlank(message = "발령 유형을 선택해 주세요")
            String apptTypeCode,
            @NotNull(message = "발령일을 입력해 주세요")
            LocalDate effectiveDate,
            Long afterDeptId,
            @Size(max = 30, message = "직급 코드는 30자 이내예요")
            String afterJobGradeCode,
            @Size(max = 30, message = "직책 코드는 30자 이내예요")
            String afterJobTitleCode,
            @Size(max = 1000, message = "발령 사유는 1000자 이내로 써 주세요")
            String reason,
            LocalDate leaveStartDate,
            LocalDate leaveEndDate,
            @Size(max = 30, message = "퇴직사유 코드는 30자 이내예요")
            String retireReasonCode,
            @Size(max = 30, message = "휴직 유형 코드는 30자 이내예요")
            String leaveTypeCode) {

        public AppointmentRequest(String apptTypeCode, LocalDate effectiveDate, Long afterDeptId,
                String afterJobGradeCode, String afterJobTitleCode, String reason, LocalDate leaveStartDate,
                LocalDate leaveEndDate) {
            this(apptTypeCode, effectiveDate, afterDeptId, afterJobGradeCode, afterJobTitleCode, reason,
                    leaveStartDate, leaveEndDate, null, null);
        }

        public AppointmentRequest(String apptTypeCode, LocalDate effectiveDate, Long afterDeptId,
                String afterJobGradeCode, String afterJobTitleCode, String reason, LocalDate leaveStartDate,
                LocalDate leaveEndDate, String retireReasonCode) {
            this(apptTypeCode, effectiveDate, afterDeptId, afterJobGradeCode, afterJobTitleCode, reason,
                    leaveStartDate, leaveEndDate, retireReasonCode, null);
        }
    }

    /**
     * 발령 응답. {@code cancelOfApptId}: 이 발령이 취소 발령이면 원 발령 ID.
     * {@code cancelledByApptId}: 이 발령을 되돌리는 취소 발령 ID(미확정 포함). 둘 다 없으면 null.
     */
    public record AppointmentView(long apptId, String apptNo, String apptTypeCode, long empId,
            LocalDate effectiveDate, Snapshot before, Snapshot after, String reason, LocalDate leaveStartDate,
            LocalDate leaveEndDate, boolean confirmed, LocalDateTime confirmedAt, LocalDateTime createdAt,
            LocalDateTime updatedAt, Long cancelOfApptId, Long cancelledByApptId, String retireReasonCode,
            String leaveTypeCode, boolean newHire) {

        public AppointmentView(long apptId, String apptNo, String apptTypeCode, long empId,
                LocalDate effectiveDate, Snapshot before, Snapshot after, String reason, LocalDate leaveStartDate,
                LocalDate leaveEndDate, boolean confirmed, LocalDateTime confirmedAt, LocalDateTime createdAt,
                LocalDateTime updatedAt, Long cancelOfApptId, Long cancelledByApptId, String retireReasonCode,
                String leaveTypeCode) {
            this(apptId, apptNo, apptTypeCode, empId, effectiveDate, before, after, reason, leaveStartDate,
                    leaveEndDate, confirmed, confirmedAt, createdAt, updatedAt, cancelOfApptId, cancelledByApptId,
                    retireReasonCode, leaveTypeCode, false);
        }

        public AppointmentView(long apptId, String apptNo, String apptTypeCode, long empId,
                LocalDate effectiveDate, Snapshot before, Snapshot after, String reason, LocalDate leaveStartDate,
                LocalDate leaveEndDate, boolean confirmed, LocalDateTime confirmedAt, LocalDateTime createdAt,
                LocalDateTime updatedAt, Long cancelOfApptId, Long cancelledByApptId, String retireReasonCode) {
            this(apptId, apptNo, apptTypeCode, empId, effectiveDate, before, after, reason, leaveStartDate,
                    leaveEndDate, confirmed, confirmedAt, createdAt, updatedAt, cancelOfApptId, cancelledByApptId,
                    retireReasonCode, null);
        }

        public AppointmentView(long apptId, String apptNo, String apptTypeCode, long empId,
                LocalDate effectiveDate, Snapshot before, Snapshot after, String reason, LocalDate leaveStartDate,
                LocalDate leaveEndDate, boolean confirmed, LocalDateTime confirmedAt, LocalDateTime createdAt,
                LocalDateTime updatedAt) {
            this(apptId, apptNo, apptTypeCode, empId, effectiveDate, before, after, reason, leaveStartDate,
                    leaveEndDate, confirmed, confirmedAt, createdAt, updatedAt, null, null, null);
        }

        public AppointmentView(long apptId, String apptNo, String apptTypeCode, long empId,
                LocalDate effectiveDate, Snapshot before, Snapshot after, String reason, LocalDate leaveStartDate,
                LocalDate leaveEndDate, boolean confirmed, LocalDateTime confirmedAt, LocalDateTime createdAt,
                LocalDateTime updatedAt, Long cancelOfApptId, Long cancelledByApptId) {
            this(apptId, apptNo, apptTypeCode, empId, effectiveDate, before, after, reason, leaveStartDate,
                    leaveEndDate, confirmed, confirmedAt, createdAt, updatedAt, cancelOfApptId, cancelledByApptId,
                    null);
        }

        static AppointmentView of(HrAppointment a, Long cancelOfApptId, Long cancelledByApptId) {
            return new AppointmentView(a.getApptId(), a.getApptNo(), a.getApptTypeCode(), a.getEmpId(),
                    a.getEffectiveDate(), a.before(), a.after(), a.getReason(), a.getLeaveStartDate(),
                    a.getLeaveEndDate(), a.isConfirmed(), a.getConfirmedAt(), a.getCreatedAt(), a.getUpdatedAt(),
                    cancelOfApptId, cancelledByApptId, a.getRetireReasonCode(), a.getLeaveTypeCode(), a.isNewHire());
        }
    }

    /**
     * 신규 입사자 입사 발령(#446). 사원 정보(근로자 명부 항목, {@link EmployeeCreateRequest})와 입사 발령을 한 묶음으로 저장한다.
     * 사원의 입사일은 발령일과 같아야 하고, 소속·직급·직책은 발령 칸(appointment)에만 넣는다(확정 때 사원에 반영).
     * 주민등록번호는 받지 않는다(인사정보의 보호 흐름에서 입력).
     */
    public record NewHireRequest(
            @Valid @NotNull(message = "신규 입사자 정보를 입력해 주세요")
            EmployeeCreateRequest employee,
            @Valid @NotNull(message = "입사 발령 내용을 입력해 주세요")
            AppointmentRequest appointment) {
    }

    /** 취소 발령 등록 요청. 사유 필수 여부는 법인 설정 APPOINTMENT_CANCEL_REASON_REQUIRED(기본 필수, 감사 기록용). */
    public record CancelRequest(
            @Size(max = 1000, message = "발령 사유는 1000자 이내로 써 주세요")
            String reason) {
    }

    /**
     * 일괄 발령 요청(#60). 선택한 사원 모두에게 같은 발령 내용을 등록하고, {@code confirm}이면 바로 확정한다.
     * 한 번에 200명까지(한 요청이 너무 오래 걸리지 않게).
     */
    public record BulkAppointmentRequest(
            @NotEmpty(message = "발령할 사원을 선택해 주세요")
            @Size(max = 200, message = "한 번에 200명까지 발령할 수 있어요")
            List<Long> empIds,
            @NotNull(message = "발령 내용을 입력해 주세요")
            @Valid
            AppointmentRequest appointment,
            boolean confirm) {
    }

    /** 사원 한 명의 일괄 발령 결과. 성공이면 발령, 실패면 화면에 보일 오류 문구. */
    public record BulkItemResult(long empId, boolean ok, AppointmentView appointment, String error) {
    }

    /** 일괄 발령 결과. 실패한 사원은 등록·확정 모두 되돌려져 있다. */
    public record BulkAppointmentResult(int succeeded, int failed, List<BulkItemResult> items) {
    }

    /** 기준일의 사원 소속·직급·직책·재직상태(확정 발령 이력 기준). */
    public record AssignmentView(long empId, LocalDate date, Long deptId, String jobGradeCode, String jobTitleCode,
            EmpStatus empStatus) {
    }

    /**
     * 휴직 기간(양끝 포함). {@code endDate}는 복직·퇴직 발령으로 앞당겨졌으면 그 발령일 전날, 아니면 종료 예정일.
     * 근태(연차·육아휴직)가 쓴다.
     */
    public record LeavePeriodView(long empId, long leaveApptId, LocalDate startDate, LocalDate plannedEndDate,
            LocalDate endDate, Long endedByApptId, String reason, String leaveTypeCode) {

        public LeavePeriodView(long empId, long leaveApptId, LocalDate startDate, LocalDate plannedEndDate,
                LocalDate endDate, Long endedByApptId, String reason) {
            this(empId, leaveApptId, startDate, plannedEndDate, endDate, endedByApptId, reason, null);
        }

        static LeavePeriodView of(AppointmentHistory.LeavePeriod p) {
            return new LeavePeriodView(p.empId(), p.leaveApptId(), p.startDate(), p.plannedEndDate(), p.endDate(),
                    p.endedByApptId(), p.reason(), p.leaveTypeCode());
        }
    }
}
