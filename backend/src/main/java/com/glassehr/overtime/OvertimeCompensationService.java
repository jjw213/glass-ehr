package com.glassehr.overtime;

import com.glassehr.approval.ApprovalException;
import com.glassehr.attendance.AgreementType;
import com.glassehr.attendance.DailyWorkSummaryRow;
import com.glassehr.attendance.LaborAgreementDtos;
import com.glassehr.attendance.LaborAgreementGuard;
import com.glassehr.attendance.WorkHoursCalculator;
import com.glassehr.attendance.WorkHoursLegalRules;
import com.glassehr.attendance.WorkHoursService;
import com.glassehr.attendance.WorkPolicyRules;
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
import java.util.TreeMap;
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

    /** 보상휴가로 갈음한 제56조 수당 항목별 근로시간(분). 휴일 이내·초과는 인정 단위 보정이 옮겨 가면 한쪽이 음수일 수 있다. */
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
     * 이 구간 계산은 인정 단위·올림/내림을 적용하기 전 실제 분({@code span.raw()})으로 한다. 집계 행의 분은 인정 정책으로
     * 보정된 값이라 실근로 구간 길이로 쓸 수 없다. 날마다 갈음한 실제 분을 모은 뒤, 집계 행(인정 정책 적용) 값에서
     * 남은 실제 분에 같은 인정 정책을 적용한 값을 뺀 차이를 차감으로 낸다.
     */
    @Transactional(readOnly = true)
    public List<PayrollDeduction> compLeavePayrollDeductions(String enterCd, long empId, LocalDate from,
            LocalDate to, Map<LocalDate, DailyWorkSummaryRow> actual, Map<LocalDate, WorkHoursService.WorkSpan> spans) {
        // 날짜별로 보상휴가가 갈음한 인정 전 실제 분: [연장, 야간, 휴일 기준 이내, 휴일 기준 초과]
        Map<LocalDate, int[]> replaced = new TreeMap<>();
        for (OvertimeRequest r : compLeaveReplaced(enterCd, empId, from.minusDays(1), to.plusDays(1))) {
            int left = r.getPlannedMinutes();
            // 한 근무는 출근일 다음 날 자정까지만 이어지므로(WorkHoursService.pairShift) 신청 시작 전날부터 보면 된다.
            for (LocalDate d = r.getStartAt().toLocalDate().minusDays(1);
                    left > 0 && !d.isAfter(r.getEndAt().toLocalDate()); d = d.plusDays(1)) {
                if (d.isBefore(from) || d.isAfter(to)) {
                    continue;
                }
                WorkHoursService.WorkSpan span = spans.get(d);
                if (actual.get(d) == null || span == null || span.works().isEmpty() || span.raw() == null) {
                    continue; // 그 날 실근로가 없으면 갈음할 수당도 없다
                }
                List<WorkHoursCalculator.Interval> works = union(span.works());
                List<LocalDateTime[]> worked = new ArrayList<>();
                for (WorkHoursCalculator.Interval interval : works) {
                    LocalDateTime s = r.getStartAt().isAfter(interval.start()) ? r.getStartAt() : interval.start();
                    LocalDateTime e = r.getEndAt().isBefore(interval.end()) ? r.getEndAt() : interval.end();
                    if (e.isAfter(s)) {
                        worked.addAll(minusBreaks(s, e, span.breaks()));
                    }
                }
                int work = Math.min(left, total(worked));
                if (work == 0) {
                    continue; // 신청 구간이 모두 휴게
                }
                left -= work;
                // 신청 구간 뒤(퇴근까지)의 실근로. 기준시간 초과분은 이 뒤 근로부터 채워진다.
                int after = 0;
                for (WorkHoursCalculator.Interval interval : works) {
                    LocalDateTime s = r.getEndAt().isAfter(interval.start()) ? r.getEndAt() : interval.start();
                    if (interval.end().isAfter(s)) {
                        after += total(minusBreaks(s, interval.end(), span.breaks()));
                    }
                }
                WorkHoursLegalRules.Applied applied = legalRules.asOf(d);
                // 근로기준법 제56조 제3항: 실제로 겹친 실근로 중 야간 시각만 야간 가산 대상
                int night = 0;
                for (LocalDateTime[] w : worked) {
                    night += CompLeaveCalculator.nightMinutes(w[0], w[1], applied.rules().nightStartMinute(),
                            applied.rules().nightEndMinute());
                }
                night = Math.min(work, night);
                WorkHoursCalculator.DayResult raw = span.raw();
                int[] sum = replaced.computeIfAbsent(d, k -> new int[4]);
                sum[1] += night;
                // 차감 항목은 신청 종류가 아니라 교집합이 귀속된 근무일의 실제 분류로 정한다. 자정을 넘긴 계속근로는 출근일
                // 분류를 따르므로(WorkHoursCalculator) 휴일에 시작해 평일 새벽까지 이어진 근로를 연장으로 신청해도 휴일근로다.
                if (raw.dayKind() != WorkHoursCalculator.DayKind.HOLIDAY) {
                    // 근로기준법 제50조·제56조 제1항: 근태 집계가 1일·1주 기준시간을 넘겨 연장으로 분류한 분 중 신청 구간에 든
                    // 것만 제57조 보상휴가로 갈음한다. 기준시간 이내로 분류된 신청 구간은 연장 가산 대상이 아니므로 빼지 않는다.
                    sum[0] += clamp(rawOvertime(raw, span.policy()) - after, work);
                    continue;
                }
                // 근로기준법 제56조 제2항 제1호·제2호: 휴일 기준시간을 넘는 분(holidayExcess)은 그 날 마지막 실근로
                int excess = clamp(raw.holidayExcessMinutes() - after, work);
                sum[2] += work - excess;
                sum[3] += excess;
            }
        }
        List<PayrollDeduction> out = new ArrayList<>();
        replaced.forEach((d, cut) -> out.add(recognizedCut(d, spans.get(d), cut)));
        return out;
    }

    /** 집계 행의 연장 분류(인정 전). 법내 초과를 따로 두지 않는 정책이면 집계가 법내 초과도 연장에 합친다(recognizeDay). */
    private static int rawOvertime(WorkHoursCalculator.DayResult raw, WorkPolicyRules.Policy p) {
        return raw.overtimeMinutes() + (p.separateStatutoryExtra() ? 0 : raw.extraMinutes());
    }

    /**
     * 갈음한 실제 분(cut)을 급여 입력에서 뺄 인정 분으로 바꾼다. 집계 행 값(인정 전 전체에 인정 정책 적용)에서 남은 실제
     * 분에 같은 인정 정책을 적용한 값을 뺀다. 남은 휴일근로는 원래 분류(기준 이내·초과)를 유지한다(근로기준법 제56조 제2항).
     */
    private static PayrollDeduction recognizedCut(LocalDate d, WorkHoursService.WorkSpan span, int[] cut) {
        WorkHoursCalculator.DayResult raw = span.raw();
        WorkPolicyRules.Policy p = span.policy();
        int worked = raw.workedMinutes();
        int threshold = span.holidayThresholdMinutes();
        WorkHoursCalculator.DayResult full = WorkPolicyRules.recognizeDay(raw, p, threshold);

        int overtime = full.overtimeMinutes() - WorkPolicyRules.recognize(rawOvertime(raw, p) - cut[0], p);
        // 야간은 실근로를 넘지 않게 인정한다(recognizeDay 와 같은 규칙).
        int night = full.nightMinutes()
                - Math.min(WorkPolicyRules.recognize(raw.nightMinutes() - cut[1], p), worked);

        int keptWithin = Math.max(0, raw.holidayMinutes() - cut[2]);
        int keptExcess = Math.max(0, raw.holidayExcessMinutes() - cut[3]);
        int keptTotal = WorkPolicyRules.recognize(keptWithin + keptExcess, p);
        int restExcess;
        if (keptExcess > 0) {
            // 남은 초과분이 있으면 남은 기준 이내 실제 분은 그대로 이내, 인정 단위 보정은 마지막 근로(초과분)에 붙는다.
            restExcess = Math.max(0, keptTotal - keptWithin);
        } else {
            restExcess = Math.max(0, keptTotal - threshold);
        }
        int restWithin = keptTotal - restExcess;
        // 인정 단위 보정이 이내↔초과 사이로 옮겨 가면 한쪽 차이는 음수가 된다(예: 15분 올림, 487분 중 앞 5분 갈음 →
        // 원래 480·15, 남은 475·20). 음수를 0으로 자르면 남은 지급 대상이 줄어드므로 휴일 두 항목은 차이를 그대로 넘긴다.
        return new PayrollDeduction(d, Math.max(0, overtime), Math.max(0, night),
                full.holidayMinutes() - restWithin,
                full.holidayExcessMinutes() - restExcess);
    }

    private static int clamp(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }

    /** 겹치거나 맞닿은 실근로 구간을 합쳐 같은 시간을 두 번 세지 않는다. */
    private static List<WorkHoursCalculator.Interval> union(List<WorkHoursCalculator.Interval> intervals) {
        List<WorkHoursCalculator.Interval> sorted = new ArrayList<>(intervals);
        sorted.sort(java.util.Comparator.comparing(WorkHoursCalculator.Interval::start));
        List<WorkHoursCalculator.Interval> out = new ArrayList<>();
        for (WorkHoursCalculator.Interval interval : sorted) {
            if (out.isEmpty() || interval.start().isAfter(out.get(out.size() - 1).end())) {
                out.add(interval);
                continue;
            }
            WorkHoursCalculator.Interval previous = out.get(out.size() - 1);
            if (interval.end().isAfter(previous.end())) {
                out.set(out.size() - 1, new WorkHoursCalculator.Interval(previous.start(), interval.end()));
            }
        }
        return out;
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
