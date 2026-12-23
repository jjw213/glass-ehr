package com.glassehr.attendance;

import com.glassehr.attendance.PunchDtos.PunchRequest;
import com.glassehr.attendance.PunchDtos.PunchView;
import com.glassehr.attendance.PunchDtos.RetryView;
import com.glassehr.attendance.PunchDtos.TodayView;
import com.glassehr.employee.Employee;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.appointment.EmpStatus;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 출퇴근 기록(#28, docs/attendance-punch-design.md).
 *
 * <ul>
 *   <li>근로기준법 제48조(임금대장)·시행령 제27조: 임금대장에 근로시간수 등을 적어야 하므로, 그 근거가 되는 출퇴근
 *       원시 기록을 수집한다. 추가 전용·별도 정정 행은 #22·#28의 기록 정책이다.</li>
 *   <li>기록 시각은 서버 시각(Asia/Seoul)이다. 단말 시각은 참고로만 저장한다(단말 시계 조작 방지, #22 결정).</li>
 *   <li>중복 출근·출근 없는 퇴근은 막지 않고 저장하며 판정을 남긴다({@link PunchRules}).</li>
 *   <li>본인 기록만 남긴다. 사원은 서버가 확인한 로그인 사용자의 사원 ID로 정한다(요청 본문으로 받지 않음).</li>
 *   <li>휴대폰 GPS 출퇴근(#73): 위치 판정은 {@link MobileGpsService}. 기록에는 판정·거리·정확도만, 좌표 원문은 별도 테이블.</li>
 * </ul>
 */
@Service
public class PunchService {

    private final AttendancePunchRepository punches;
    private final EmployeeRepository employees;
    private final Clock clock;
    private final AppointmentService assignments;
    private final WorkPeriodGuard periods;
    /** null 이면 휴대폰 GPS 판정 없이 웹 기록만(#28 단위 테스트용 생성자). */
    private final MobileGpsService gps;
    /** 둘 다 있어야 오늘 간주 근무 구간(#333)을 돌려준다. null 이면 deemed 없음(기존 단위 테스트용 생성자). */
    private final WorkHoursService workHours;
    private final AttendanceRecordPolicyService recordPolicies;
    /** 연차 촉진 지정일 출근 통지(#291). null 이면 통지 없음(기존 단위 테스트용 생성자). */
    private final LeavePromoRefusalService refusals;
    /** 타각 즉시 집계(#313). null 이면 하지 않음(기존 단위 테스트용 생성자). */
    private final WorkSummaryBatchService summaryBatch;

    /** 기록 결과: punch(저장됨, 201) 또는 retry(정확도 미달로 저장하지 않고 재측정 안내, 202). */
    public record Outcome(PunchView punch, RetryView retry) {
    }

    @Autowired
    public PunchService(AttendancePunchRepository punches, EmployeeRepository employees, AppointmentService assignments,
            WorkPeriodGuard periods, MobileGpsService gps, WorkHoursService workHours,
            AttendanceRecordPolicyService recordPolicies, LeavePromoRefusalService refusals,
            WorkSummaryBatchService summaryBatch) {
        this(punches, employees, assignments, periods, gps, workHours, recordPolicies, refusals, summaryBatch,
                Clock.system(PunchDtos.SEOUL));
    }

    PunchService(AttendancePunchRepository punches, EmployeeRepository employees, AppointmentService assignments,
            WorkPeriodGuard periods, Clock clock) {
        this(punches, employees, assignments, periods, null, clock);
    }

    PunchService(AttendancePunchRepository punches, EmployeeRepository employees, AppointmentService assignments,
            WorkPeriodGuard periods, MobileGpsService gps, Clock clock) {
        this(punches, employees, assignments, periods, gps, null, null, clock);
    }

    PunchService(AttendancePunchRepository punches, EmployeeRepository employees, AppointmentService assignments,
            WorkPeriodGuard periods, MobileGpsService gps, WorkHoursService workHours,
            AttendanceRecordPolicyService recordPolicies, Clock clock) {
        this(punches, employees, assignments, periods, gps, workHours, recordPolicies, null, clock);
    }

    PunchService(AttendancePunchRepository punches, EmployeeRepository employees, AppointmentService assignments,
            WorkPeriodGuard periods, MobileGpsService gps, WorkHoursService workHours,
            AttendanceRecordPolicyService recordPolicies, LeavePromoRefusalService refusals, Clock clock) {
        this(punches, employees, assignments, periods, gps, workHours, recordPolicies, refusals, null, clock);
    }

    PunchService(AttendancePunchRepository punches, EmployeeRepository employees, AppointmentService assignments,
            WorkPeriodGuard periods, MobileGpsService gps, WorkHoursService workHours,
            AttendanceRecordPolicyService recordPolicies, LeavePromoRefusalService refusals,
            WorkSummaryBatchService summaryBatch, Clock clock) {
        this.summaryBatch = summaryBatch;
        this.refusals = refusals;
        this.workHours = workHours;
        this.recordPolicies = recordPolicies;
        this.punches = punches;
        this.employees = employees;
        this.clock = clock;
        this.assignments = assignments;
        this.periods = periods;
        this.gps = gps;
    }

    /** 서버 시각(Asia/Seoul). DB TIMESTAMP(6)에 맞춰 마이크로초까지. */
    LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL)).truncatedTo(ChronoUnit.MICROS);
    }

    /** 출근·퇴근 한 건 추가(웹 기록). 재측정 안내가 나오면 예외 대신 {@link #record}를 쓴다. */
    @Transactional
    public PunchView punch(String enterCd, Long empId, String loginId, PunchRequest req) {
        Outcome o = record(enterCd, empId, loginId, req);
        if (o.punch() == null) {
            throw AttendanceException.conflict(o.retry().message());
        }
        return o.punch();
    }

    /** 출근·퇴근 한 건 추가. 같은 사원의 기록은 사원 행 잠금으로 줄 세워 판정이 엇갈리지 않게 한다. */
    @Transactional
    public Outcome record(String enterCd, Long empId, String loginId, PunchRequest req) {
        long id = requireEmployee(empId);
        YearMonth observedMonth = YearMonth.from(now());
        // 근태 쓰기 경로는 기간 행 -> 사원 행 순서로 잠가 정정·연장근로 승인과의 교착을 피한다.
        // 잠금 대기 중 월 경계를 넘을 수 있으므로 다음 달까지 월순으로 잠근다.
        Set<YearMonth> lockedMonths = periods.lockPunchWindow(enterCd, observedMonth);
        // 세션 현재 법인 사원만(#126). 그룹 관리자가 다른 법인으로 전환한 세션은 본인 사원이 없어 404.
        Employee e = employees.findForUpdate(enterCd, id)
                .orElseThrow(() -> AttendanceException.notFound("사원을 찾을 수 없어요: " + id));
        // 실제 기록 시각은 사원 잠금 뒤 확정해 동시 요청의 저장 순서와 시각 순서를 일치시킨다.
        LocalDateTime now = now();
        LocalDate today = now.toLocalDate();
        periods.requirePunchMonthOpen(YearMonth.from(today), lockedMonths);
        requireEmployed(e, today);
        // #59의 오늘 기준 이력을 사용한다. 매일 반영 배치 전에도 미래 퇴직 발령이 적용된다.
        if (assignments.assignmentOn(e.getEnterCd(), id, today).empStatus() == EmpStatus.RETIRED) {
            throw AttendanceException.conflict("퇴직 처리된 사원은 출퇴근을 기록할 수 없어요");
        }
        MobileGpsService.Decision d = gps == null ? MobileGpsService.Decision.web() : gps.decide(enterCd, e, today, req);
        if (d.retry() != null) {
            return new Outcome(null, d.retry());
        }
        List<AttendancePunch> sameDay = punches.findByEnterCdAndEmpIdAndWorkDateOrderByPunchedAtAscPunchIdAsc(enterCd,
                id, today);
        AttendancePunch.Check check = PunchRules.check(sameDay, req.type());
        LocalDateTime client = req.clientTime() == null ? null
                : req.clientTime().atZoneSameInstant(PunchDtos.SEOUL).toLocalDateTime().truncatedTo(ChronoUnit.MICROS);
        AttendancePunch p = d.geo() == null
                ? new AttendancePunch(enterCd, id, req.type(), now, client, check, d.source(), loginId)
                : new AttendancePunch(enterCd, id, req.type(), now, client, check, d.source(), loginId, d.geo());
        AttendancePunch saved = punches.save(p);
        if (gps != null) {
            gps.keepLocation(enterCd, saved.getPunchId(), d, today);
        }
        // #291: 연차 촉진 지정일 출근이면 타각은 그대로 남기고 노무수령 거부 통지(근로기준법 제61조, 같은 날 한 번).
        if (refusals != null && req.type() == AttendancePunch.Type.IN) {
            refusals.onPunchIn(enterCd, id, loginId, today, now, saved.getPunchId());
        }
        // #313: 타각 즉시 집계(켠 타각 정책만, 커밋 뒤). 집계의 짝짓기(WorkHoursService.pairShift)와 같이, 오늘 앞선 출근이
        // 없는 퇴근은 전날 시작한 근무(다음 날 새벽 퇴근)로 보고 근무 시작일을 다시 집계한다.
        if (summaryBatch != null) {
            boolean overnightOut = req.type() == AttendancePunch.Type.OUT
                    && sameDay.stream().noneMatch(x -> x.getType() == AttendancePunch.Type.IN);
            summaryBatch.onPunch(enterCd, id, overnightOut ? today.minusDays(1) : today, loginId);
        }
        return new Outcome(PunchView.of(saved), null);
    }

    /** 오늘(서버 날짜) 내 기록과 요약. 세션 현재 법인 기록만 본다(#126). */
    @Transactional(readOnly = true)
    public TodayView today(String enterCd, Long empId) {
        long id = requireEmployee(empId);
        LocalDateTime now = now();
        List<AttendancePunch> list = punches.findByEnterCdAndEmpIdAndWorkDateOrderByPunchedAtAscPunchIdAsc(enterCd, id,
                now.toLocalDate());
        PunchRules.Summary s = PunchRules.summarize(list, now);
        // 다른 법인 사원은 빈 오늘 기록을 유지한다. 기록이 있으면 fk_punch_emp가 법인 소속을 보장한다.
        PunchDtos.MobileGpsView mobile = gps == null
                || (list.isEmpty() && employees.findByEnterCdAndEmpId(enterCd, id).isEmpty())
                ? new PunchDtos.MobileGpsView(false, false, MobileGpsService.CONSENT_VERSION, null, true)
                : gps.status(enterCd, id, now.toLocalDate());
        return new TodayView(PunchDtos.seoul(now), now.toLocalDate(), PunchDtos.seoul(s.firstInAt()),
                PunchDtos.seoul(s.lastOutAt()), s.working(), s.elapsedMinutes(),
                list.stream().map(PunchView::of).toList(), mobile, deemedToday(enterCd, id, now.toLocalDate()));
    }

    /**
     * 오늘 적용 실적 방식이 간주(SCHEDULE, #285)면 근태 집계와 같은 규칙({@link WorkHoursService#workSpansByDate},
     * 저장하지 않음)의 오늘 근무 구간(#333). 타각·정책 없음·다른 법인 사원이면 null(화면은 기존처럼 출퇴근 기록으로 센다).
     * 기준값(legal_rate)이 없어 계산하지 못하면 null.
     */
    private PunchDtos.DeemedView deemedToday(String enterCd, long empId, LocalDate today) {
        if (workHours == null || recordPolicies == null
                || employees.findByEnterCdAndEmpId(enterCd, empId).isEmpty()) {
            return null;
        }
        AttendanceRecordPolicyService.VersionView v = recordPolicies.versionsByDate(enterCd, empId, today, today)
                .get(today);
        if (v == null || v.recordMode() != AttendanceRecordPolicyService.RecordMode.SCHEDULE) {
            return null;
        }
        WorkHoursService.WorkSpan span;
        try {
            span = workHours.workSpansByDate(enterCd, empId, today, today).get(today);
        } catch (com.glassehr.legalrate.LegalRateException e) {
            return null;
        }
        WorkHoursService.ScheduledDay day = workHours.scheduledDays(enterCd, empId, today, today).get(0);
        List<PunchDtos.Span> works = span == null ? List.of() : spans(span.works());
        List<PunchDtos.Span> breaks = span == null ? List.of() : spans(span.breaks());
        boolean workday = !works.isEmpty();
        return new PunchDtos.DeemedView(workday, works, breaks, day.contractMinutes());
    }

    private static List<PunchDtos.Span> spans(List<WorkHoursCalculator.Interval> list) {
        return list.stream().map(i -> new PunchDtos.Span(PunchDtos.seoul(i.start()), PunchDtos.seoul(i.end())))
                .toList();
    }

    private static long requireEmployee(Long empId) {
        if (empId == null) {
            throw new AttendanceException(HttpStatus.FORBIDDEN,
                    "사원과 연결된 계정만 출퇴근을 기록할 수 있어요", List.of());
        }
        return empId;
    }

    /** 입사일 전이나 퇴직일 다음 날부터는 기록하지 않는다(퇴직일 당일까지 재직, 사원 테이블 규칙과 같음). */
    private static void requireEmployed(Employee e, LocalDate today) {
        if (e.getHireDate() != null && today.isBefore(e.getHireDate())) {
            throw AttendanceException.conflict("입사일(" + e.getHireDate() + ") 전에는 출퇴근을 기록할 수 없어요");
        }
        if (e.getRetireDate() != null && today.isAfter(e.getRetireDate())) {
            throw AttendanceException.conflict("퇴직 처리된 사원은 출퇴근을 기록할 수 없어요");
        }
    }
}
