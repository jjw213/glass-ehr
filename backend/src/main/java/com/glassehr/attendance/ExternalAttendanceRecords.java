package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.WorkHoursCalculator.DayKind;
import com.glassehr.attendance.WorkHoursCalculator.LeaveKind;
import com.glassehr.code.AttendanceLeaveType;
import com.glassehr.code.AttendanceLeaveTypeRepository;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.code.WorkRecognition;
import com.glassehr.dataimport.DataImportException;
import com.glassehr.employee.EmployeeRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 외부 근태 가져오기 2(#357)의 휴가 기록. 가져온 휴가는 결재 없이 승인 상태로 넣고 묶음 번호를 남긴다(V119).
 * 유급·무급은 Glass HR 근태코드(attendance_leave_type)의 처리 방식·유급 여부를 휴가 신청과 같은 규칙으로 따른다
 * ({@link LeaveService#paid}). 잔여 차감은 승인 때와 같은 원장 사용(USE) 행, 되돌리기는 사용 취소(USE_CANCEL) 행이다
 * (원장은 추가만, V079·V084).
 */
@Component
public class ExternalAttendanceRecords {

    static final String REASON = "외부 근태 가져오기";

    /** 가져올 휴가 종류. ledger = 원장으로 잔여를 관리하는 종류(연차, 원장 관리 약정·무급휴가). */
    record LeaveSpec(String code, String name, LeaveRequest.ProcessType processType, boolean paid, boolean ledger) {
    }

    /** 그 날 휴가일: 종류·휴가 분·차감 일수. */
    record Planned(LeaveKind kind, int minutes, LeaveDays days) {
    }

    private final CommonCodeRepository codes;
    private final AttendanceLeaveTypeRepository leaveTypes;
    private final LeaveRequestRepository requests;
    private final LeaveRequestDayRepository days;
    private final EmployeeRepository employees;
    private final WorkHoursService workHours;
    private final LeaveService leaveService;
    private final AnnualLeaveUsage annual;
    private final LeaveGrantService grants;
    private final AttendanceRecordPolicyService recordPolicies;
    private final AttendanceTypeRequestService typeRequests;

    public ExternalAttendanceRecords(CommonCodeRepository codes, AttendanceLeaveTypeRepository leaveTypes,
            LeaveRequestRepository requests, LeaveRequestDayRepository days, EmployeeRepository employees,
            WorkHoursService workHours, LeaveService leaveService, AnnualLeaveUsage annual, LeaveGrantService grants,
            AttendanceRecordPolicyService recordPolicies, AttendanceTypeRequestService typeRequests) {
        this.codes = codes;
        this.leaveTypes = leaveTypes;
        this.requests = requests;
        this.days = days;
        this.employees = employees;
        this.workHours = workHours;
        this.leaveService = leaveService;
        this.annual = annual;
        this.grants = grants;
        this.recordPolicies = recordPolicies;
        this.typeRequests = typeRequests;
    }

    /** 휴가 종류 코드의 처리 방식. 쓸 수 없으면 {@link AttendanceException}(문구를 미리보기 오류로 쓴다). */
    LeaveSpec leaveSpec(String enterCd, String code, LeaveRequest.Unit unit) {
        CommonCode c = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.LEAVE_TYPE, code)
                .filter(CommonCode::isActive)
                .orElseThrow(() -> AttendanceException.badRequest("쓸 수 없는 휴가종류예요: " + code));
        LeaveRequest.ProcessType process = LeaveService.processType(c);
        if (process == LeaveRequest.ProcessType.STATUTORY) {
            // 법정휴가(출산전후휴가 등)는 유급 일수를 날마다 따로 정하므로(LeaveService) 신청 화면에서만 받는다.
            throw AttendanceException.badRequest(c.getCodeName() + "(법정휴가)은 가져올 수 없어요. Glass HR 에서 신청해 주세요");
        }
        AttendanceLeaveType setting = leaveTypes.findByEnterCdAndCode(enterCd, code)
                .orElseThrow(() -> AttendanceException.conflict("휴가 종류 상세 설정이 없어요: " + code));
        boolean allowed = switch (unit) {
            case DAY -> setting.isUnitDay();
            case HALF_AM, HALF_PM -> setting.isUnitHalfDay();
            case HOUR -> setting.isUnitHour();
        };
        if (!allowed) {
            throw AttendanceException.badRequest(c.getCodeName() + "은(는) 이 휴가단위로 쓸 수 없어요(근태코드 사용 단위)");
        }
        boolean ledger = process == LeaveRequest.ProcessType.ANNUAL || grants.managed(enterCd, code);
        return new LeaveSpec(code, c.getCodeName(), process, LeaveService.paid(process, setting, c), ledger);
    }

    /**
     * 그 날 휴가일. 종일·반차는 휴가 신청과 같은 계획({@link LeaveService#plan}), 시간 단위는 휴가 분과
     * 차감 일수 = 휴가 분 / 그 날 소정근로 분(docs/attendance-code-design.md 단위별 차감량). 근무유형이 없거나
     * 소정근로일이 아니면 {@link AttendanceException}.
     */
    Planned plan(String enterCd, long empId, LocalDate date, LeaveRequest.Unit unit, Integer minutes) {
        if (unit != LeaveRequest.Unit.HOUR) {
            LeaveService.PlannedDay p = leaveService.plan(enterCd, empId, date, date, unit).get(0);
            return new Planned(p.kind(), p.minutes(), p.days());
        }
        WorkHoursService.ScheduledDay s = workHours.scheduledDays(enterCd, empId, date, date).get(0);
        if (!s.patternAssigned()) {
            throw AttendanceException.conflict(date + "에 배정된 근무유형이 없어 휴가일을 정할 수 없어요");
        }
        if (s.kind() != DayKind.WORKDAY || s.contractMinutes() <= 0) {
            throw AttendanceException.badRequest("휴일·휴무일에는 휴가를 가져올 수 없어요");
        }
        if (minutes == null || minutes <= 0 || minutes >= s.contractMinutes()) {
            throw AttendanceException.badRequest("시간 단위 휴가는 1분 이상, 그 날 소정근로시간(" + s.contractMinutes()
                    + "분) 미만으로 써 주세요");
        }
        return new Planned(LeaveKind.HOURS, minutes, new LeaveDays(minutes, s.contractMinutes()));
    }

    /** 잔여 검사용 발생분(결재 중 신청 몫을 뺀 것). 원장으로 관리하지 않는 종류면 null. */
    List<Pool> pools(String enterCd, long empId, LeaveSpec spec) {
        if (!spec.ledger()) {
            return null;
        }
        return spec.processType() == LeaveRequest.ProcessType.ANNUAL ? annual.poolsAfterPending(enterCd, empId)
                : grants.poolsAfterPending(enterCd, empId, spec.code());
    }

    /** 그 날 근무일정 종업 시각(근무유형이 없거나 소정근로일이 아니면 null). */
    LocalDateTime scheduledEnd(String enterCd, long empId, LocalDate date) {
        return workHours.scheduledEnd(enterCd, empId, date);
    }

    /** 이 날 Glass HR 에서 신청한(가져오지 않은) 결재 중·승인 휴가가 있는가. */
    boolean hasOwnLeave(String enterCd, long empId, LocalDate date) {
        return requests.findOverlapping(enterCd, List.of(empId),
                Set.of(LeaveRequest.Status.IN_PROGRESS, LeaveRequest.Status.APPROVED), date, date).stream()
                .anyMatch(r -> r.getImportBatchId() == null);
    }

    /** 가져올 휴가가 Glass HR 에서 신청한 근태 구분과 겹치는 이유(없으면 null, #399 리뷰). */
    String leaveTypeOverlap(String enterCd, long empId, LocalDate date, LeaveKind leave) {
        return typeRequests.importLeaveOverlap(enterCd, empId, date, leave);
    }

    /** 가져올 근태 구분이 Glass HR 에서 신청한 휴가·근태 구분과 겹치는 이유(없으면 null, #399 리뷰). */
    String typeOverlap(String enterCd, long empId, LocalDate date, WorkRecognition.Unit unit,
            AttendanceTypeRequest.HalfPart half) {
        return typeRequests.importOverlap(enterCd, empId, date, unit, half);
    }

    /**
     * 그 날을 간주로 인정할 수 없는 이유(없으면 null). 근무유형이 배정된 소정근로일이어야 하고, requirePolicy 면
     * 그 날 근태 실적 기준이 간주(SCHEDULE)여야 한다(법인 설정 ATTENDANCE_IMPORT_DEEMED = 1).
     */
    String deemedProblem(String enterCd, long empId, LocalDate date, boolean requirePolicy) {
        WorkHoursService.ScheduledDay s = workHours.scheduledDays(enterCd, empId, date, date).get(0);
        if (!s.patternAssigned()) {
            return "간주인데 이 날 배정된 근무유형이 없어요";
        }
        if (s.kind() != DayKind.WORKDAY) {
            return "간주인데 이 날은 소정근로일이 아니에요(휴일·휴무일)";
        }
        if (requirePolicy) {
            AttendanceRecordPolicyService.VersionView v = recordPolicies.versionsByDate(enterCd, empId, date, date)
                    .get(date);
            if (v == null || v.recordMode() != AttendanceRecordPolicyService.RecordMode.SCHEDULE) {
                return "근무정책이 간주가 아닌 사원이에요(법인 설정: 간주 사원만 허용)";
            }
        }
        return null;
    }

    /**
     * 승인된 가져온 휴가 하나를 만든다(결재 없음). deduct 면 원장에 사용 행을 남기고, 모자라면 allowShort 일 때만
     * 담을 수 있는 만큼 남긴다(법인 설정 '경고 후 확정 허용').
     */
    void createLeave(String enterCd, long empId, LocalDate date, LeaveSpec spec, LeaveRequest.Unit unit,
            Integer minutes, long batchId, boolean deduct, boolean allowShort, String actor, LocalDateTime now) {
        Planned p = plan(enterCd, empId, date, unit, minutes);
        LeaveRequest r = new LeaveRequest(enterCd, empId, spec.code(), spec.processType(), spec.paid(), unit, date,
                date, p.days().numerator(), p.days().denominator(), REASON, null, actor, now);
        r.approveImported(batchId, now);
        r = requests.saveAndFlush(r);
        days.saveAndFlush(new LeaveRequestDay(enterCd, r.getRequestId(), date, p.kind(), p.minutes(),
                p.days().numerator(), p.days().denominator(), spec.paid()));
        if (deduct && spec.ledger()) {
            employees.findForUpdate(enterCd, empId); // 승인과 같이 사원 행을 잠그고 원장을 쓴다(LeaveApprovalHandler).
            AnnualLeaveAllocator.Result res = spec.processType() == LeaveRequest.ProcessType.ANNUAL
                    ? annual.recordUse(r, now, allowShort) : grants.recordUse(r, now, allowShort);
            if (!res.ok() && !allowShort) {
                throw new DataImportException(HttpStatus.CONFLICT, date + " " + spec.name() + " 잔여일수가 부족해요");
            }
        }
    }

    /** 같은 사원·날짜를 다시 가져올 때 이전에 가져온 휴가를 되돌린다. 되돌린 건수. */
    int cancelLeavesOn(String enterCd, long empId, LocalDate date, LocalDateTime now) {
        List<LeaveRequest> list = requests.findByEnterCdAndEmpIdAndStartDateAndStatusAndImportBatchIdIsNotNull(
                enterCd, empId, date, LeaveRequest.Status.APPROVED);
        list.forEach(r -> cancel(r, now));
        return list.size();
    }

    /**
     * 확정 전 잔여 검사용: 그 날 다시 가져오면 {@link #cancelLeavesOn}이 되돌릴 가져온 휴가(같은 종류)의 차감분을
     * pools 에 돌려놓는다. 원장은 바꾸지 않는다(#399 리뷰).
     */
    void restoreLeavesOn(String enterCd, long empId, LocalDate date, LeaveSpec spec, List<Pool> pools) {
        for (LeaveRequest r : requests.findByEnterCdAndEmpIdAndStartDateAndStatusAndImportBatchIdIsNotNull(
                enterCd, empId, date, LeaveRequest.Status.APPROVED)) {
            if (!spec.code().equals(r.getLeaveTypeCode())) {
                continue;
            }
            if (r.getProcessType() == LeaveRequest.ProcessType.ANNUAL) {
                annual.restoreUse(r, pools);
            } else {
                grants.restoreUse(r, pools);
            }
        }
    }

    /** 묶음 되돌리기: 그 묶음이 넣고 아직 남아 있는 가져온 휴가를 되돌린다. */
    int cancelLeavesOfBatch(String enterCd, long batchId, LocalDateTime now) {
        List<LeaveRequest> list = requests.findByEnterCdAndImportBatchIdAndStatus(enterCd, batchId,
                LeaveRequest.Status.APPROVED);
        list.forEach(r -> cancel(r, now));
        return list.size();
    }

    /** 잔여 복원 = 그 신청의 사용 행마다 사용 취소 행(차감하지 않았으면 원장 행이 없어 아무것도 더하지 않는다). */
    private void cancel(LeaveRequest r, LocalDateTime now) {
        employees.findForUpdate(r.getEnterCd(), r.getEmpId());
        if (r.getProcessType() == LeaveRequest.ProcessType.ANNUAL) {
            annual.cancelUse(r, now);
        } else {
            grants.cancelUse(r, now);
        }
        r.cancelImported();
        requests.saveAndFlush(r);
    }
}
