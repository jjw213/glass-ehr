package com.glassehr.overtime;

import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.AgreementType;
import com.glassehr.attendance.DailyWorkSummaryRow;
import com.glassehr.attendance.LaborAgreementDtos;
import com.glassehr.attendance.LaborAgreementGuard;
import com.glassehr.attendance.WorkHoursCalculator;
import com.glassehr.attendance.WorkHoursLegalRules;
import com.glassehr.attendance.WorkHoursService;
import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeKey;
import com.glassehr.overtime.OvertimeDtos.ExpiredCompLeaveView;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연장·야간·휴일근로 보상 방식(#161).
 * <ul>
 *   <li>법인 기본 방식(OVERTIME_COMP_DEFAULT_METHOD)과 사원 선택 허용(OVERTIME_COMP_EMP_CHOICE)은 법인 설정.</li>
 *   <li>보상휴가: 근로기준법 제57조 — 근로자대표와의 서면합의(COMPENSATORY_LEAVE)가 그 근로일·사업장에 유효해야 한다.
 *       제56조 임금을 갈음하는 제도라 제56조가 적용되지 않는 규모(legal_scope OVERTIME_PREMIUM)면 고를 수 없다.</li>
 *   <li>휴일대체: 근로기준법 제55조 제2항 단서 — 휴일근로만, 서면합의(HOLIDAY_SUBSTITUTION)가 유효해야 한다.</li>
 *   <li>보상휴가로 처리한 근로는 가산수당 계산 대상({@link #premiumPayable})에서 빠진다.</li>
 *   <li>휴일대체는 신청에 방식·근거 합의서만 남긴다. 실제 휴일·근로일 바꾸기는 휴일 달력의 대체(HolidayService.substitute).</li>
 * </ul>
 */
@Service
public class OvertimeCompensationService {

    /** 보상휴가로 갈음한 제56조 수당 항목별 근로시간(분). */
    public record PayrollDeduction(LocalDate workDate, int overtimeMinutes, int nightMinutes,
            int holidayMinutes, int holidayExcessMinutes) {
    }

    /** 결정된 보상 방식과 근거 합의서(가산수당이면 null). */
    public record Decision(CompensationMethod method, Long agreementId) {
        static final Decision PREMIUM = new Decision(CompensationMethod.PREMIUM, null);
    }

    private final EnterSettingService settings;
    private final LaborAgreementGuard guard;
    private final LegalScope scope;
    private final WorkHoursLegalRules legalRules;
    private final CompLeaveGrantRepository grants;
    private final OvertimeRequestRepository requests;
    private final Clock clock;

    @Autowired
    public OvertimeCompensationService(EnterSettingService settings, LaborAgreementGuard guard, LegalScope scope,
            WorkHoursLegalRules legalRules, CompLeaveGrantRepository grants, OvertimeRequestRepository requests) {
        this(settings, guard, scope, legalRules, grants, requests, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    OvertimeCompensationService(EnterSettingService settings, LaborAgreementGuard guard, LegalScope scope,
            WorkHoursLegalRules legalRules, CompLeaveGrantRepository grants, OvertimeRequestRepository requests,
            Clock clock) {
        this.settings = settings;
        this.guard = guard;
        this.scope = scope;
        this.legalRules = legalRules;
        this.grants = grants;
        this.requests = requests;
        this.clock = clock;
    }

    /**
     * 신청의 보상 방식을 정한다. requested null = 법인 기본 방식.
     * 기본 방식이 보상휴가인데 그 근로일에 합의가 없거나 제56조 미적용 규모면 원칙(제56조 가산수당)으로 돌아간다.
     * 사원이 직접 고른 방식이 요건을 못 갖추면 422.
     */
    @Transactional(readOnly = true)
    public Decision decide(String enterCd, String siteCode, OvertimeRequest.Kind kind, LocalDate workDate,
            CompensationMethod requested) {
        CompensationMethod def = settings.value(enterCd, EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD, workDate) == 1
                ? CompensationMethod.COMP_LEAVE : CompensationMethod.PREMIUM;
        if (requested != null && requested != def
                && settings.value(enterCd, EnterSettingKey.OVERTIME_COMP_EMP_CHOICE, workDate) != 1) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, "회사 설정상 보상 방식을 직접 고를 수 없어요");
        }
        CompensationMethod method = requested == null ? def : requested;
        boolean explicit = requested != null;
        switch (method) {
            case PREMIUM:
                return Decision.PREMIUM;
            case HOLIDAY_SUBSTITUTION: {
                if (kind != OvertimeRequest.Kind.HOLIDAY) {
                    throw new ApprovalException(HttpStatus.BAD_REQUEST, "휴일대체는 휴일근로에만 고를 수 있어요");
                }
                LaborAgreementDtos.CheckResult c = guard.check(enterCd, AgreementType.HOLIDAY_SUBSTITUTION, workDate,
                        workDate, siteCode);
                if (!c.ok()) {
                    throw new ApprovalException(HttpStatus.UNPROCESSABLE_ENTITY, c.message());
                }
                return new Decision(method, c.agreementId());
            }
            case COMP_LEAVE: {
                // 근로기준법 제57조는 제56조 임금 지급을 갈음하므로, 제56조 미적용 규모(legal_scope)에는 쓸 수 없다.
                if (!scope.applies(LegalScopeKey.OVERTIME_PREMIUM, enterCd, workDate)) {
                    if (explicit) {
                        throw new ApprovalException(HttpStatus.UNPROCESSABLE_ENTITY,
                                "상시근로자 수 기준으로 가산임금(근로기준법 제56조)이 적용되지 않아 보상휴가를 고를 수 없어요");
                    }
                    return Decision.PREMIUM;
                }
                LaborAgreementDtos.CheckResult c = guard.check(enterCd, AgreementType.COMPENSATORY_LEAVE, workDate,
                        workDate, siteCode);
                if (!c.ok()) {
                    if (explicit) {
                        throw new ApprovalException(HttpStatus.UNPROCESSABLE_ENTITY, c.message());
                    }
                    return Decision.PREMIUM;
                }
                return new Decision(method, c.agreementId());
            }
            default:
                throw new IllegalStateException("알 수 없는 보상 방식: " + method);
        }
    }

    /**
     * 최종 승인 때 부른다(결재와 같은 트랜잭션). 보상휴가·휴일대체는 그 근로일에 합의가 아직 유효한지 다시 보고(아니면 422로
     * 승인을 되돌린다), 보상휴가면 발생 내역을 만든다.
     */
    @Transactional
    public CompLeaveGrant onApproved(String enterCd, OvertimeRequest r, String siteCode) {
        CompensationMethod m = r.getCompMethod();
        if (m == CompensationMethod.PREMIUM) {
            return null;
        }
        AgreementType type = m == CompensationMethod.COMP_LEAVE
                ? AgreementType.COMPENSATORY_LEAVE : AgreementType.HOLIDAY_SUBSTITUTION;
        guard.requireLinked(enterCd, r.getCompAgreementId(), type, r.getWorkDate(), r.getWorkDate(), siteCode);
        if (m != CompensationMethod.COMP_LEAVE || grants.existsByEnterCdAndRequestId(enterCd, r.getRequestId())) {
            return null;
        }
        int priorHolidayMinutes = r.getWorkKind() == OvertimeRequest.Kind.HOLIDAY
                ? requests.findByEnterCdAndEmpIdAndWorkDateAndWorkKindAndStatus(enterCd, r.getEmpId(),
                        r.getWorkDate(), OvertimeRequest.Kind.HOLIDAY, OvertimeRequest.Status.APPROVED).stream()
                        .filter(other -> !other.getRequestId().equals(r.getRequestId()))
                        .mapToInt(OvertimeRequest::getPlannedMinutes)
                        .sum()
                : 0;
        int minutes = CompLeaveCalculator.minutes(r.getWorkKind(), r.getStartAt(), r.getEndAt(),
                r.getPlannedMinutes(), priorHolidayMinutes, legalRules.asOf(r.getWorkDate()));
        int validDays = settings.value(enterCd, EnterSettingKey.COMP_LEAVE_VALID_DAYS, r.getWorkDate());
        return grants.save(new CompLeaveGrant(r, minutes, r.getWorkDate().plusDays(validDays),
                LocalDateTime.now(clock)));
    }

    /**
     * 사용기한이 asOf 전에 지났는데 남은 보상휴가. 기한 내 미사용분은 임금(제56조)으로 지급해야 하므로 수당 지급 대상 목록이다.
     * 급여 입력 원장이 생기면 이 목록을 원장으로 넘긴다(후속).
     */
    @Transactional(readOnly = true)
    public List<ExpiredCompLeaveView> expiredUnused(String enterCd, LocalDate asOf) {
        return grants.findExpiredUnused(enterCd, asOf).stream()
                .map(g -> new ExpiredCompLeaveView(g.getGrantId(), g.getEmpId(), g.getRequestId(), g.getWorkDate(),
                        g.getWorkMinutes(), g.getGrantedMinutes(), g.getUsedMinutes(), g.remainingMinutes(),
                        g.getExpiresOn()))
                .toList();
    }

    /** 기한 경과분의 귀속월 중복 검사를 하기 전에 발생 내역 공통 행을 잠근다. */
    @Transactional
    public void lockGrant(String enterCd, long grantId) {
        grants.findForUpdate(enterCd, grantId)
                .orElseThrow(() -> new IllegalArgumentException("보상휴가 발생 내역을 찾을 수 없어요: " + grantId));
    }

    /**
     * [from, to] 근로일의 가산수당 계산 대상 승인 신청. 보상휴가(제57조: 임금 지급을 갈음)로 처리한 신청은 빠진다.
     * 휴일대체 신청은 남긴다: 대체된 날은 휴일근로 가산이 붙지 않지만 연장·야간 가산(제56조 제1항·제3항)은 여전히 볼 수 있어
     * 급여 계산이 근로시간 집계와 함께 판정한다.
     */
    @Transactional(readOnly = true)
    public List<OvertimeRequest> premiumPayable(String enterCd, long empId, LocalDate from, LocalDate to) {
        return requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodNotOrderByWorkDateAscStartAtAsc(
                enterCd, empId, from, to, OvertimeRequest.Status.APPROVED, CompensationMethod.COMP_LEAVE);
    }

    /** [from, to] 근로일 중 제57조 보상휴가로 제56조 임금 지급을 갈음한 승인 신청. */
    @Transactional(readOnly = true)
    public List<OvertimeRequest> compLeaveReplaced(String enterCd, long empId, LocalDate from, LocalDate to) {
        return requests.findByEnterCdAndEmpIdAndWorkDateBetweenAndStatusAndCompMethodOrderByWorkDateAscStartAtAsc(
                enterCd, empId, from, to, OvertimeRequest.Status.APPROVED, CompensationMethod.COMP_LEAVE);
    }

    /**
     * 급여 원장에서 뺄 보상휴가 대체 구간을 제56조 수당 항목별로 나눈다. 승인된 신청 구간 중 근태 집계가 실근로로 본 구간
     * ({@code spans}의 work: 근무 정책을 적용한 출퇴근, 퇴근 누락을 종업 시각으로 인정한 경우 포함)과 겹치고 휴게가 아닌
     * 실근로만 대체된 근로로 본다. 실제로 근로하지 않은 예정 시간이나 같은 날의 다른 신청·미신청 실근로는 건드리지 않는다.
     * <p>
     * 신청은 시작 시각의 날짜를 근로일로 저장하지만 근태 집계는 자정을 넘긴 계속근로를 출근일 행에 붙인다. 그래서 신청 날짜가
     * 아니라 신청 구간과 실제로 겹친 근무일 행에 차감을 귀속하고, 월초·월말 야간근무를 위해 [from-1, to+1] 신청까지 읽는다.
     * {@code actual}에 없는 날(다른 달·재직 기간 밖)의 근무에는 귀속하지 않는다.
     * <p>
     * 근태 집계는 그 날의 연장·휴일 기준시간 초과를 분 수로만 남긴다. 기준시간(1일·1주, 휴일 기준시간)은 먼저 한 근로부터
     * 채우므로 그 분 수는 그 날 마지막 실근로에 해당한다. 그래서 신청 구간 뒤의 실근로를 뺀 나머지만큼만 초과분으로 나눈다.
     */
    @Transactional(readOnly = true)
    public List<PayrollDeduction> compLeavePayrollDeductions(String enterCd, long empId, LocalDate from,
            LocalDate to, Map<LocalDate, DailyWorkSummaryRow> actual, Map<LocalDate, WorkHoursService.WorkSpan> spans) {
        List<PayrollDeduction> out = new ArrayList<>();
        for (OvertimeRequest r : compLeaveReplaced(enterCd, empId, from.minusDays(1), to.plusDays(1))) {
            int left = r.getPlannedMinutes();
            // 한 근무는 출근일 다음 날 자정까지만 이어지므로(WorkHoursService.pairShift) 신청 시작 전날부터 보면 된다.
            for (LocalDate d = r.getStartAt().toLocalDate().minusDays(1);
                    left > 0 && !d.isAfter(r.getEndAt().toLocalDate()); d = d.plusDays(1)) {
                if (d.isBefore(from) || d.isAfter(to)) {
                    continue;
                }
                DailyWorkSummaryRow day = actual.get(d);
                WorkHoursService.WorkSpan span = spans.get(d);
                if (day == null || span == null || span.work() == null) {
                    continue; // 그 날 실근로가 없으면 갈음할 수당도 없다
                }
                LocalDateTime workStart = span.work().start();
                LocalDateTime workEnd = span.work().end();
                LocalDateTime s = r.getStartAt().isAfter(workStart) ? r.getStartAt() : workStart;
                LocalDateTime e = r.getEndAt().isBefore(workEnd) ? r.getEndAt() : workEnd;
                if (!e.isAfter(s)) {
                    continue; // 신청 구간에 이 근무로 실제 근로하지 않음
                }
                List<LocalDateTime[]> worked = minusBreaks(s, e, span.breaks());
                int work = Math.min(left, total(worked));
                if (work == 0) {
                    continue; // 신청 구간이 모두 휴게
                }
                left -= work;
                // 신청 구간 뒤(퇴근까지)의 실근로. 기준시간 초과분은 이 뒤 근로부터 채워진다.
                int after = e.isBefore(workEnd) ? total(minusBreaks(e, workEnd, span.breaks())) : 0;
                WorkHoursLegalRules.Applied applied = legalRules.asOf(d);
                // 근로기준법 제56조 제3항: 실제로 겹친 실근로 중 야간 시각만 야간 가산 대상
                int night = 0;
                for (LocalDateTime[] w : worked) {
                    night += CompLeaveCalculator.nightMinutes(w[0], w[1], applied.rules().nightStartMinute(),
                            applied.rules().nightEndMinute());
                }
                night = Math.min(work, night);
                if (r.getWorkKind() == OvertimeRequest.Kind.OVERTIME) {
                    // 근로기준법 제50조·제56조 제1항: 근태 집계가 1일·1주 기준시간을 넘겨 연장으로 분류한 분 중 신청 구간에 든
                    // 것만 제57조 보상휴가로 갈음한다. 기준시간 이내로 분류된 신청 구간은 연장 가산 대상이 아니므로 빼지 않는다.
                    int overtime = clamp(n(day.overtimeMinutes()) - after, work);
                    out.add(new PayrollDeduction(d, overtime, night, 0, 0));
                    continue;
                }
                // 근로기준법 제56조 제2항 제1호·제2호: 휴일 기준시간을 넘는 분(집계의 holidayExcess)은 그 날 마지막 실근로
                int excess = clamp(n(day.holidayExcessMinutes()) - after, work);
                out.add(new PayrollDeduction(d, 0, night, work - excess, excess));
            }
        }
        return out;
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }

    private static int n(Integer v) {
        return v == null ? 0 : v;
    }

    /** [s, e)에서 휴게 구간을 뺀 실근로 구간. */
    private static List<LocalDateTime[]> minusBreaks(LocalDateTime s, LocalDateTime e,
            List<WorkHoursCalculator.Interval> breaks) {
        List<LocalDateTime[]> cur = new ArrayList<>();
        cur.add(new LocalDateTime[] {s, e});
        for (WorkHoursCalculator.Interval b : breaks) {
            List<LocalDateTime[]> next = new ArrayList<>();
            for (LocalDateTime[] w : cur) {
                if (!b.end().isAfter(w[0]) || !b.start().isBefore(w[1])) {
                    next.add(w);
                    continue;
                }
                if (b.start().isAfter(w[0])) {
                    next.add(new LocalDateTime[] {w[0], b.start()});
                }
                if (b.end().isBefore(w[1])) {
                    next.add(new LocalDateTime[] {b.end(), w[1]});
                }
            }
            cur = next;
        }
        return cur;
    }

    private static int total(List<LocalDateTime[]> intervals) {
        long t = 0;
        for (LocalDateTime[] w : intervals) {
            t += Duration.between(w[0], w[1]).toMinutes();
        }
        return Math.toIntExact(t);
    }
}
