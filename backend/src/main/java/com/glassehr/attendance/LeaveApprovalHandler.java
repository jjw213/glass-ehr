package com.glassehr.attendance;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.approval.ApprovalDocRepository;
import com.glassehr.approval.ApprovalDocStep;
import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.LeaveDtos.LeaveView;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 결재 결과를 휴가 신청(#34)에 반영한다. 결재 처리와 같은 트랜잭션에서 돈다.
 *
 * <ul>
 *   <li>승인: 연차면 원장(#33)에 USE 행을 남긴다(잔여가 모자라면 409로 승인을 되돌린다). 이미 지난 휴가일이 있으면
 *       그 기간 일별 집계를 다시 계산한다(승인된 휴가가 근로시간 집계에 반영, {@link LeaveRequestLeaveProvider}).</li>
 *   <li>반려: 결재 반려 의견(공통 결재가 필수로 받는다)을 반려 사유로 복사한다. 연차 반려는 사용자의 시기변경권 행사
 *       기록이다(근로기준법 제60조 제5항 단서: 청구한 시기에 주는 것이 사업 운영에 막대한 지장이 있으면 시기를 바꿀 수 있다).</li>
 *   <li>회수: 상태만 바꾼다.</li>
 * </ul>
 */
@Component
public class LeaveApprovalHandler implements ApprovalCompletionHandler {

    public static final String REQUEST_TYPE = "LEAVE";
    private static final int RECALCULATION_CHUNK_DAYS = 93;

    private final LeaveRequestRepository requests;
    private final LeaveRequestDayRepository days;
    private final AnnualLeaveUsage annual;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final ApprovalDocRepository docs;
    private final WorkHoursService workHours;
    private final WorkPeriodGuard periods;
    private final StatutoryLeaveLegalRates statutoryRates;
    private final LeaveGrantService grants;
    private final LeaveService leaveService;
    private final Clock clock;

    @Autowired
    public LeaveApprovalHandler(LeaveRequestRepository requests, LeaveRequestDayRepository days,
            AnnualLeaveUsage annual, EmployeeRepository employees, CommonCodeRepository codes,
            ApprovalDocRepository docs, WorkHoursService workHours, WorkPeriodGuard periods,
            StatutoryLeaveLegalRates statutoryRates, LeaveGrantService grants, @Lazy LeaveService leaveService) {
        this(requests, days, annual, employees, codes, docs, workHours, periods, statutoryRates, grants, leaveService,
                Clock.system(PunchDtos.SEOUL));
    }

    LeaveApprovalHandler(LeaveRequestRepository requests, LeaveRequestDayRepository days, AnnualLeaveUsage annual,
            EmployeeRepository employees, CommonCodeRepository codes, ApprovalDocRepository docs,
            WorkHoursService workHours, WorkPeriodGuard periods, StatutoryLeaveLegalRates statutoryRates,
            LeaveGrantService grants, LeaveService leaveService, Clock clock) {
        this.grants = grants;
        this.leaveService = leaveService;
        this.requests = requests;
        this.days = days;
        this.annual = annual;
        this.employees = employees;
        this.codes = codes;
        this.docs = docs;
        this.workHours = workHours;
        this.periods = periods;
        this.statutoryRates = statutoryRates;
        this.clock = clock;
    }

    @Override
    public String requestType() {
        return REQUEST_TYPE;
    }

    /** 근태 모듈 결재(#287). 근태가 꺼진 고객사에서는 진행 중 문서를 조회만 한다. */
    @Override
    public String module() {
        return com.glassehr.tenant.TenantModules.ATTENDANCE;
    }

    @Override
    public String label() {
        return "휴가";
    }

    @Override
    public LeaveView requestDetail(String enterCd, long requestRef) {
        LeaveRequest r = requests.findByEnterCdAndRequestId(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("휴가 신청이 없어요: " + requestRef));
        String name = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.LEAVE_TYPE, r.getLeaveTypeCode())
                .map(CommonCode::getCodeName).orElse(r.getLeaveTypeCode());
        return LeaveService.view(r, name, null, days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(enterCd, requestRef));
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        LeaveRequest r = lock(enterCd, requestRef);
        LocalDateTime now = now();
        LocalDate today = now.toLocalDate();
        LocalDate recalcTo = r.getEndDate().isAfter(today) ? today : r.getEndDate();
        // 근태 월이 마감되면 그 월 휴가를 승인하지 않는다(근태 정정과 같은 규칙). 미래 휴가일도 신청 기간의
        // 모든 월을 월순으로 잠가 검사하고, 다시 계산만 오늘까지로 제한한다.
        LocalDate recalcFrom = null;
        YearMonth firstUnchecked = YearMonth.from(r.getStartDate());
        if (!r.getStartDate().isAfter(today)) {
            recalcFrom = periods.lockAttendanceRecalculation(enterCd, r.getStartDate());
            firstUnchecked = firstUnchecked.plusMonths(1);
        }
        for (YearMonth m = firstUnchecked; !m.isAfter(YearMonth.from(r.getEndDate())); m = m.plusMonths(1)) {
            periods.requireOpen(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m);
        }
        // 신청 경로와 같게 근태 월 행을 먼저 잠그고 사원 행을 잠가, 같은 사원의 신청·승인이
        // 월 행과 사원 행을 서로 반대 순서로 기다리는 교착 상태를 막는다. 신청 행은 승인 대상을 고정하기 위해 가장 먼저 잠근다.
        lockEmployee(r);
        validateConsecutive(r);
        if (r.getProcessType() == LeaveRequest.ProcessType.ANNUAL) {
            AnnualLeaveAllocator.Result result = annual.recordUse(r, now);
            if (!result.ok()) {
                throw new ApprovalException(HttpStatus.CONFLICT, "연차 잔여일수가 부족해 승인할 수 없어요: "
                        + result.shortDate() + "에 " + result.shortage() + "일 모자라요");
            }
        } else if ((r.getProcessType() == LeaveRequest.ProcessType.COMPANY
                || r.getProcessType() == LeaveRequest.ProcessType.UNPAID)
                && grants.managed(enterCd, r.getLeaveTypeCode())) {
            // 발생 규칙·부여가 있는 회사 휴가는 회사 휴가 원장(#160)에 USE 행을 남긴다(모자라면 409로 승인을 되돌린다).
            AnnualLeaveAllocator.Result result = grants.recordUse(r, now);
            if (!result.ok()) {
                throw new ApprovalException(HttpStatus.CONFLICT, "휴가 잔여일수가 부족해 승인할 수 없어요: "
                        + result.shortDate() + "에 " + result.shortage() + "일 모자라요");
            }
        }
        redistributeMaternityPaidDays(r);
        r.decide(LeaveRequest.Status.APPROVED, null, now);
        // 집계 SQL·휴가 공급원이 승인 상태를 보도록 먼저 DB에 쓴다.
        requests.saveAndFlush(r);
        if (recalcFrom != null) {
            try {
                recalculateInChunks(enterCd, r.getEmpId(), recalcFrom, recalcTo,
                        "LEAVE-" + r.getRequestId());
            } catch (LegalRateException e) {
                throw new ApprovalException(HttpStatus.CONFLICT, "법령 기준값(" + e.itemCode() + ", " + e.asOfDate()
                        + " 적용)을 찾지 못해 근로시간을 다시 계산할 수 없어요. 관리자에게 기준값 입력을 요청해 주세요");
            }
        }
    }

    /**
     * 근로기준법 제74조 제4항: 출산전후휴가 최초 유급 일수(legal_rate)를 현재 유효한 신청에 배분한다.
     * 선행 신청이 반려·회수된 뒤에도 승인하는 신청의 유급 구간이 비어 있지 않게 확정한다.
     */
    private void redistributeMaternityPaidDays(LeaveRequest current) {
        if (!LeaveService.MATERNITY.equals(current.getLeaveTypeCode())) {
            return;
        }
        LocalDate base = current.getBirthDate() != null ? current.getBirthDate() : current.getDueDate();
        LeaveRequest.BirthInfo birth = current.getBirthInfo();
        int paidLimit = statutoryRates.maternityPaidDays(base, Boolean.TRUE.equals(birth.multipleBirth()));
        Set<LeaveRequest.Status> active = Set.of(LeaveRequest.Status.IN_PROGRESS, LeaveRequest.Status.APPROVED);
        List<LeaveRequest> sameBirth = requests.findByTypeOverlapping(current.getEnterCd(), current.getEmpId(),
                LeaveService.MATERNITY, active, base.minusYears(2), base.plusYears(2));
        long priorDays = sameBirth.stream()
                .filter(r -> !r.getRequestId().equals(current.getRequestId()))
                .filter(r -> current.getDueDate().equals(r.getDueDate()))
                .filter(r -> r.getEndDate().isBefore(current.getStartDate()))
                .mapToLong(r -> ChronoUnit.DAYS.between(r.getStartDate(), r.getEndDate()) + 1)
                .sum();
        for (LeaveRequestDay day : days.findByEnterCdAndRequestIdOrderByLeaveDateAsc(
                current.getEnterCd(), current.getRequestId())) {
            day.setPaid(priorDays + ChronoUnit.DAYS.between(current.getStartDate(), day.getLeaveDate()) < paidLimit);
        }
    }

    /** WorkHoursService의 한 번 호출 상한을 지키면서 장기 법정휴가의 지난 기간 전체를 다시 계산한다. */
    private void recalculateInChunks(String enterCd, long empId, LocalDate from, LocalDate to, String actor) {
        for (LocalDate chunkFrom = from; !chunkFrom.isAfter(to); chunkFrom = chunkFrom.plusDays(RECALCULATION_CHUNK_DAYS)) {
            LocalDate chunkTo = chunkFrom.plusDays(RECALCULATION_CHUNK_DAYS - 1L);
            workHours.recalculate(enterCd, empId, chunkFrom, chunkTo.isAfter(to) ? to : chunkTo, actor);
        }
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        String comment = docs.findByEnterCdAndRequestTypeAndRequestRef(enterCd, REQUEST_TYPE, requestRef)
                .flatMap(d -> d.getSteps().stream()
                        .filter(s -> s.getStepStatus() == ApprovalDocStep.Status.REJECTED)
                        .map(ApprovalDocStep::getStepComment)
                        .filter(c -> c != null && !c.isBlank())
                        .findFirst())
                .orElseThrow(() -> new ApprovalException(HttpStatus.BAD_REQUEST, "반려 사유를 적어 주세요"));
        LeaveRequest r = lock(enterCd, requestRef);
        // 같은 사원의 다른 신청을 동시에 반려·회수해도 서로를 활성으로 읽고 연속 일수 검사를 함께 통과하지 않게
        // 사원 행 잠금으로 상태 변경과 재검증을 줄 세운다.
        lockEmployee(r);
        r.decide(LeaveRequest.Status.REJECTED, comment, now());
        requests.saveAndFlush(r);
        validateAfterRemoval(r);
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        LeaveRequest r = lock(enterCd, requestRef);
        lockEmployee(r); // 반려와 같은 이유로 사원 단위로 줄 세운다.
        r.decide(LeaveRequest.Status.WITHDRAWN, null, now());
        requests.saveAndFlush(r);
        validateAfterRemoval(r);
    }

    private void validateConsecutive(LeaveRequest request) {
        try {
            leaveService.checkConsecutive(request);
        } catch (AttendanceException e) {
            throw new ApprovalException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    private void validateAfterRemoval(LeaveRequest request) {
        try {
            leaveService.checkConsecutiveAfterRemoval(request);
        } catch (AttendanceException e) {
            throw new ApprovalException(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    private void lockEmployee(LeaveRequest r) {
        employees.findForUpdate(r.getEnterCd(), r.getEmpId())
                .orElseThrow(() -> new IllegalStateException("사원이 없어요: " + r.getEmpId()));
    }

    private LeaveRequest lock(String enterCd, long id) {
        return requests.findForUpdate(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("휴가 신청이 없어요: " + id));
    }
}
