package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.AverageWageCalculator.Bonus;
import com.glassehr.payroll.AverageWageCalculator.Exclusion;
import com.glassehr.payroll.AverageWageCalculator.ExclusionReason;
import com.glassehr.payroll.AverageWageCalculator.Input;
import com.glassehr.payroll.AverageWageCalculator.Issue;
import com.glassehr.payroll.AverageWageCalculator.LeavePay;
import com.glassehr.payroll.AverageWageCalculator.Period;
import com.glassehr.payroll.AverageWageCalculator.Result;
import com.glassehr.payroll.AverageWageCalculator.Source;
import com.glassehr.payroll.AverageWageCalculator.WageSegment;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 평균임금 계산 서비스(#463). 퇴직금(#425)·연차 미사용 수당(#426)이 같이 쓴다(화면·API 없음, 법인은 호출자가 세션에서 넘김).
 *
 * <p>산정 기간 임금은 출처를 구분해 합친다.
 * <ul>
 *   <li>{@link Source#CALC}·{@link Source#EXTERNAL}: 확정(CONFIRMED)·지급(PAID) 급여 차수 결과 중 평균임금 산입 항목
 *       (pay_item.average_wage_yn) 금액 합계.
 *       외부 결과도 확정 때 pay_result 로 옮기므로 차수 calc_mode 로 나눈다(설계 6.4). 상여(BONUS) 차수는 기간별 임금이
 *       아니라 상여금 후보로 돌린다(README: 가산액은 기간별 임금에 중복 입력하지 않음). 귀속월 = 그 달 근로분으로 보아
 *       한 달 행을 [그 달 1일(입사일이 늦으면 입사일), 말일(퇴직일이 빠르면 퇴직일)]로 만든다.</li>
 *   <li>{@link Source#OPENING}: 중간 구독 최근 임금(pay_opening_wage, #422) 기간 그대로.</li>
 * </ul>
 * 겹치는 달 규칙: 같은 귀속월·같은 출처의 차수 여러 개(정기 + 기타)는 한 행으로 더한다. 서로 다른 출처가 같은 날을 덮으면
 * 어느 쪽도 고르지 않고 '확인 필요'(OVERLAP)로 돌려 호출자가 직접 입력(manualWages)하게 한다 — 기초 데이터는 가져오기에서
 * 우리 차수가 있는 달을 이미 거부하므로(#422) 정상 흐름에서는 겹치지 않는다.
 *
 * <p>제외 기간(근로기준법 시행령 제2조제1항)은 발령 휴직 이력으로 제안만 하고({@link #propose}), 계산은 호출자가 확정한
 * 목록으로 한다. 제안: 휴직 유형 코드의 처리방식(공통코드 process_type)이 PARENTAL_LEAVE → 제5호 육아휴직,
 * WORK_INJURY(업무상 재해 휴업) → 제4호. 수습·사용자 귀책
 * 휴업·출산전후휴가는 지금 읽을 자료가 없어 호출자가 직접 넣는다.
 * 통상임금 일급은 아직 급여 계산에 일급 값이 없어 호출자가 넘긴다(없으면 제2조제2항 비교를 '확인 필요'로 둠).
 */
@Service
public class AverageWageService {

    /** legal_rate: 평균임금 산정 기간 개월 수(근로기준법 제2조제1항제6호 '이전 3개월'). */
    static final String PERIOD_MONTHS_KEY = "AVG_WAGE_PERIOD_MONTHS";
    private static final DateTimeFormatter YYYYMM = DateTimeFormatter.ofPattern("yyyyMM");

    /**
     * 계산 요청. exclusions 는 호출자가 확정한 제외 기간. manualWages 가 null 이 아니면 출처 대신 그 목록을 쓴다(근태·급여
     * 미구독, 확인 필요 행 바로잡기). bonuses 가 null 이면 상여 차수가 있을 때 '확인 필요'(지급대상기간 확정 전).
     */
    public record Request(LocalDate occurrenceDate, List<Exclusion> exclusions, List<WageSegment> manualWages,
            List<Bonus> bonuses, List<LeavePay> leavePays, BigDecimal ordinaryDaily) {
    }

    /** 발령 휴직으로 제안하는 제외 기간. */
    public record SuggestedExclusion(Exclusion exclusion, long leaveApptId, String leaveTypeCode) {
    }

    /** 계산 전 제안: 제안 제외 기간을 적용한 산정 기간, 출처별 기간 임금, 상여금 후보(지급대상기간 미정). */
    public record Proposal(Period period, List<WageSegment> wages, List<Bonus> bonusCandidates,
            List<SuggestedExclusion> exclusions, List<Issue> issues) {
    }

    private final PayEmpInfoStore empInfo;
    private final PayCalcStore results;
    private final PayOpeningStore opening;
    private final AppointmentService appointments;
    private final LegalRateService legalRates;
    private final CommonCodeRepository codes;

    public AverageWageService(PayEmpInfoStore empInfo, PayCalcStore results, PayOpeningStore opening,
            AppointmentService appointments, LegalRateService legalRates, CommonCodeRepository codes) {
        this.empInfo = empInfo;
        this.results = results;
        this.opening = opening;
        this.appointments = appointments;
        this.legalRates = legalRates;
        this.codes = codes;
    }

    @Transactional(readOnly = true, noRollbackFor = RuntimeException.class)
    public Proposal propose(String enterCd, long empId, LocalDate occurrenceDate) {
        PayEmpInfoStore.Emp emp = employee(enterCd, empId);
        List<SuggestedExclusion> suggested = suggestExclusions(enterCd, emp, occurrenceDate);
        Optional<Integer> months = periodMonths(occurrenceDate);
        if (months.isEmpty()) {
            return new Proposal(null, List.of(), List.of(), suggested, List.of(rateMissing(occurrenceDate)));
        }
        Period p = AverageWageCalculator.period(occurrenceDate, emp.hireDate(), months.get(),
                suggested.stream().map(SuggestedExclusion::exclusion).toList());
        if (p == null) {
            return new Proposal(null, List.of(), List.of(), suggested,
                    List.of(new Issue("NO_PERIOD", "사유 발생일 전에 산정할 근로 기간이 없습니다.")));
        }
        List<Issue> issues = new ArrayList<>();
        List<WageSegment> wages = gather(enterCd, emp, p, issues, null);
        List<Bonus> bonuses = bonusCandidates(enterCd, empId, p, issues);
        return new Proposal(p, wages, bonuses, suggested, List.copyOf(issues));
    }

    @Transactional(readOnly = true, noRollbackFor = RuntimeException.class)
    public Result calculate(String enterCd, long empId, Request req) {
        return calculate(enterCd, empId, req, null);
    }

    Result calculate(String enterCd, long empId, Request req, PayCalcStore.WageResultRow current) {
        PayEmpInfoStore.Emp emp = employee(enterCd, empId);
        List<Exclusion> exclusions = req.exclusions() == null ? List.of() : req.exclusions();
        Optional<Integer> months = periodMonths(req.occurrenceDate());
        if (months.isEmpty()) {
            return Result.unavailable(null, List.of(rateMissing(req.occurrenceDate())), exclusions);
        }
        Period p = AverageWageCalculator.period(req.occurrenceDate(), emp.hireDate(), months.get(), exclusions);
        List<Issue> extra = new ArrayList<>();
        List<WageSegment> wages = req.manualWages();
        List<Bonus> bonuses = req.bonuses();
        if (p != null) {
            if (wages == null) {
                wages = gather(enterCd, emp, p, extra, current);
            }
            // 상여 항목 확인 문제는 호출자가 상여금 목록을 확정해 넘기면 해소되므로 여기서는 버린다.
            if (bonuses == null && !bonusCandidates(enterCd, empId, p, new ArrayList<>()).isEmpty()) {
                extra.add(new Issue("BONUS_UNCONFIRMED",
                        "직전 12개월에 상여 차수가 있습니다. 지급대상기간을 확정해 상여금 목록으로 넘겨 주세요."));
            }
        }
        Result r = AverageWageCalculator.calculate(new Input(req.occurrenceDate(), emp.hireDate(), months.get(),
                wages, bonuses, req.leavePays(), exclusions, req.ordinaryDaily()));
        if (extra.isEmpty()) {
            return r;
        }
        List<Issue> issues = new ArrayList<>(extra);
        issues.addAll(r.issues());
        return new Result(true, List.copyOf(issues), r.period(), r.calendarDays(), r.excludedDays(), r.totalDays(),
                r.periodWage(), r.bonusAddition(), r.leaveAddition(), r.wageTotal(), r.averageDaily(),
                r.ordinaryDaily(), r.ordinaryApplied(), r.finalDaily(), r.wages(), r.bonuses(), r.leavePays(),
                r.exclusions());
    }

    private PayEmpInfoStore.Emp employee(String enterCd, long empId) {
        return empInfo.employee(enterCd, empId)
                .orElseThrow(() -> PayrollInputException.notFound("사원을 찾을 수 없습니다."));
    }

    /** 사유 발생일 기준 legal_rate 산정 기간 개월 수(단위 MONTHS 정수만). */
    private Optional<Integer> periodMonths(LocalDate day) {
        return legalRates.findEffective(PERIOD_MONTHS_KEY, day)
                .filter(r -> "MONTHS".equals(r.unit()))
                .map(LegalRateRow::rateValue)
                .filter(v -> v.signum() > 0 && v.stripTrailingZeros().scale() <= 0)
                .map(BigDecimal::intValueExact);
    }

    private static Issue rateMissing(LocalDate day) {
        return new Issue("RATE_MISSING", day + " 에 적용할 기준값 " + PERIOD_MONTHS_KEY + " 이 없습니다.");
    }

    /**
     * 확정·지급 차수(같은 달·같은 출처는 합침)와 기초 데이터 최근 임금을 기간별 임금 행으로. 차수 결과는 평균임금 산입
     * 항목만 더한 금액이다(PayCalcStore.WageResultRow). 산입 여부를 모르는 항목, 입력 일수와 달력 일수가 다른 기초
     * 데이터는 issues 에 '확인 필요'로 남긴다.
     */
    List<WageSegment> gather(String enterCd, PayEmpInfoStore.Emp emp, Period p, List<Issue> issues,
            PayCalcStore.WageResultRow current) {
        Map<String, long[]> sums = new LinkedHashMap<>();
        Map<String, StringBuilder> refs = new LinkedHashMap<>();
        String first = p.from().format(YYYYMM);
        String last = p.to().format(YYYYMM);
        var rows = new ArrayList<>(results.wageResults(enterCd, emp.empId(), first, last));
        if (current != null && current.payMonth().compareTo(first) >= 0 && current.payMonth().compareTo(last) <= 0) {
            rows.add(current);
        }
        for (PayCalcStore.WageResultRow row : rows) {
            Source s = "EXTERNAL".equals(row.calcMode()) ? Source.EXTERNAL : Source.CALC;
            String key = row.payMonth() + ":" + s;
            sums.computeIfAbsent(key, k -> new long[1])[0] += row.wage();
            addUnmatched(row, issues);
            refs.computeIfAbsent(key, k -> new StringBuilder("차수")).append(' ').append(row.runId());
        }
        List<WageSegment> out = new ArrayList<>();
        for (Map.Entry<String, long[]> e : sums.entrySet()) {
            String[] k = e.getKey().split(":");
            YearMonth ym = YearMonth.parse(k[0], YYYYMM);
            LocalDate from = ym.atDay(1);
            LocalDate to = ym.atEndOfMonth();
            if (emp.hireDate() != null && emp.hireDate().isAfter(from)) {
                from = emp.hireDate();
            }
            if (emp.retireDate() != null && emp.retireDate().isBefore(to)) {
                to = emp.retireDate();
            }
            if (!from.isAfter(to)) {
                out.add(new WageSegment(from, to, e.getValue()[0], Source.valueOf(k[1]),
                        refs.get(e.getKey()).toString()));
            }
        }
        for (PayOpeningStore.Wage w : opening.wagesOverlapping(enterCd, emp.empId(), p.from(), p.to())) {
            out.add(new WageSegment(w.from(), w.to(), w.amount(), Source.OPENING, "기초 데이터"));
            long calendar = ChronoUnit.DAYS.between(w.from(), w.to()) + 1;
            if (w.days() != calendar) {
                // 입력 일수가 짧으면 그 차이가 제외 기간(시행령 제2조제1항)일 수 있어 분모를 달력 일수로 확정하지 않는다.
                issues.add(new Issue("OPENING_DAYS_MISMATCH", "기초 데이터 최근 임금 " + w.from() + "~" + w.to()
                        + " 의 입력 일수(" + w.days() + "일)가 달력 일수(" + calendar
                        + "일)와 다릅니다. 차이 나는 기간을 제외 기간으로 넣거나 기간별 임금을 직접 입력해 주세요."));
            }
        }
        return out;
    }

    /** 직전 12개월(고용노동부예규 제96호 계약)에 지급된 상여 차수 결과. 지급대상기간은 호출자가 확정한다. */
    private List<Bonus> bonusCandidates(String enterCd, long empId, Period p, List<Issue> issues) {
        LocalDate from = p.occurrenceUsed().minusMonths(AverageWageCalculator.LOOKBACK_MONTHS);
        List<Bonus> out = new ArrayList<>();
        for (PayCalcStore.WageResultRow r : results.bonusResults(enterCd, empId, from, p.to())) {
            out.add(new Bonus(r.payDate(), r.wage(), null, null));
            addUnmatched(r, issues);
        }
        return out;
    }

    private static void addUnmatched(PayCalcStore.WageResultRow row, List<Issue> issues) {
        if (row.unmatchedItems() > 0) {
            issues.add(new Issue("ITEM_UNMATCHED", "차수 " + row.runId() + " 결과에 귀속월 " + row.payMonth()
                    + " 에 적용되는 지급 항목 설정이 없는 항목이 " + row.unmatchedItems()
                    + "개 있어 평균임금 산입 여부를 알 수 없습니다. 급여항목 설정을 확인하거나 기간별 임금을 직접 입력해 주세요."));
        }
    }

    /** 발령 휴직 중 시행령 제2조제1항 제4호·제5호에 맞는 유형만 [입사일, 사유 발생일 전날]로 잘라 제안. */
    private List<SuggestedExclusion> suggestExclusions(String enterCd, PayEmpInfoStore.Emp emp, LocalDate occ) {
        LocalDate last = occ.minusDays(1);
        LocalDate first = emp.hireDate() == null ? occ.minusMonths(AverageWageCalculator.LOOKBACK_MONTHS)
                : emp.hireDate();
        if (first.isAfter(last)) {
            return List.of();
        }
        List<LeavePeriodView> leaves = appointments.leavePeriods(enterCd, emp.empId(), first, last);
        if (leaves.isEmpty()) {
            return List.of();
        }
        // 법인이 만든 휴직 유형 코드(예: CHILDCARE_A)도 처리방식(process_type)으로 분류한다(AppointmentLeavePeriodSource 와 같음).
        // 지금은 사용 안 함인 코드도 과거 발령에 남아 있을 수 있어 전부 읽는다.
        Map<String, String> processTypes = new HashMap<>();
        for (CommonCode c : codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd,
                CodeGroups.LEAVE_OF_ABSENCE_TYPE)) {
            if (c.getProcessType() != null) {
                processTypes.put(c.getCode(), c.getProcessType());
            }
        }
        List<SuggestedExclusion> out = new ArrayList<>();
        for (LeavePeriodView v : leaves) {
            String processType = v.leaveTypeCode() == null ? null : processTypes.get(v.leaveTypeCode());
            ExclusionReason reason = switch (processType == null ? "" : processType) {
                case "PARENTAL_LEAVE" -> ExclusionReason.CHILDCARE_LEAVE;
                case "WORK_INJURY" -> ExclusionReason.OCCUPATIONAL_INJURY;
                default -> null;
            };
            if (reason == null) {
                continue;
            }
            LocalDate from = v.startDate().isBefore(first) ? first : v.startDate();
            LocalDate to = v.endDate() == null || v.endDate().isAfter(last) ? last : v.endDate();
            if (!from.isAfter(to)) {
                out.add(new SuggestedExclusion(new Exclusion(from, to, reason), v.leaveApptId(), v.leaveTypeCode()));
            }
        }
        return out;
    }
}
