package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.BasisSetting;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.AnnualLeaveRules.DateRange;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.MonthDay;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 원장 반영(#33). 사원 한 명의 입사일~오늘 발생을 순수 함수({@link AnnualLeaveRules}·{@link AnnualLeaveFiscalYear})로
 * 다시 계산해 원장에 없는 발생을 추가하고, 사용 기간이 지난 발생분의 소멸(제60조 제7항)과 회계연도 기준 퇴직 정산을 남긴다.
 * 원장은 추가만 한다. 이미 있는 발생과 다시 계산한 일수가 다르면 고치지 않고 {@link Outcome#conflicts()}로 알린다.
 *
 * <p>연차 사용 기록은 {@link ApprovedLeaveProvider} 기본 구현({@link NoApprovedLeaveProvider})뿐이라 아직 연결되지 않았다
 * (#34). 소멸 일수 = 발생 − 원장의 USE 행이고, 입력이 없다는 표시(USAGE_INPUT_UNLINKED)를 남긴다(값을 추정하지 않는다).
 */
@Service
public class AnnualLeaveLedgerService {

    static final String HIRE_DATE = "HIRE_DATE";
    static final String FISCAL_YEAR = "FISCAL_YEAR";
    static final String USAGE_INPUT_UNLINKED = "USAGE_INPUT_UNLINKED";
    static final String BATCH_ACTOR = "annual-leave-batch";
    /** 도입 시점 잔여 연차(#UI 2026-12-26). 자동 계산 시작일 전 몫을 담당자가 넣는 발생 종류. */
    static final String OPENING = "OPENING";
    private static final String EXPIRE_BASIS = "근로기준법 제60조 제7항";
    private static final String SETTLEMENT_BASIS = "근로기준법 제60조, 고용노동부 근로기준과-5802(2009.12.31.)";

    /** 반영 결과. status: SKIPPED(입사 전)·UNRESOLVED(입력 보류, 원장 안 씀)·DONE. */
    public record Outcome(String status, int accruals, int expirations, int settlements, List<String> conflicts,
            List<String> unresolved) {
    }

    private final AnnualLeaveLedgerMapper mapper;
    private final EmployeeRepository employees;
    private final AnnualLeaveAttendanceSource attendance;
    private final AnnualLeaveLegalRates rates;
    private final boolean usageLinked;
    private final Clock clock;
    private final AnnualLeaveCutover cutover;

    @Autowired
    public AnnualLeaveLedgerService(AnnualLeaveLedgerMapper mapper, EmployeeRepository employees,
            AnnualLeaveAttendanceSource attendance, AnnualLeaveLegalRates rates, ApprovedLeaveProvider leaves,
            AnnualLeaveCutover cutover) {
        this(mapper, employees, attendance, rates, leaves, Clock.system(ZoneId.of("Asia/Seoul")), cutover);
    }

    AnnualLeaveLedgerService(AnnualLeaveLedgerMapper mapper, EmployeeRepository employees,
            AnnualLeaveAttendanceSource attendance, AnnualLeaveLegalRates rates, ApprovedLeaveProvider leaves,
            Clock clock) {
        this(mapper, employees, attendance, rates, leaves, clock, AnnualLeaveCutover.NONE);
    }

    AnnualLeaveLedgerService(AnnualLeaveLedgerMapper mapper, EmployeeRepository employees,
            AnnualLeaveAttendanceSource attendance, AnnualLeaveLegalRates rates, ApprovedLeaveProvider leaves,
            Clock clock, AnnualLeaveCutover cutover) {
        this.mapper = mapper;
        this.employees = employees;
        this.attendance = attendance;
        this.rates = rates;
        this.usageLinked = !(leaves instanceof NoApprovedLeaveProvider);
        this.clock = clock;
        this.cutover = cutover;
    }

    /** 오늘(today) 기준으로 한 사원의 원장을 맞춘다. 사원마다 트랜잭션 하나. */
    @Transactional
    public Outcome sync(String enterCd, long empId, LocalDate today) {
        // 휴가 승인과 같은 사원 행을 잠가 USE와 발생·소멸 원장 쓰기를 직렬화한다.
        Employee emp = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> new IllegalArgumentException("사원이 없어요: " + empId));
        LocalDate hire = emp.getHireDate();
        LocalDate lastWork = emp.getRetireDate();
        if (today.isBefore(hire)) {
            return new Outcome("SKIPPED", 0, 0, 0, List.of(), List.of());
        }
        BasisSetting setting = mapper.findSetting(enterCd, today);
        String basis = setting == null ? HIRE_DATE : setting.leaveBasis();
        MonthDay fyStart = FISCAL_YEAR.equals(basis) ? MonthDay.of(
                Integer.parseInt(setting.fiscalYearStartMmdd().substring(0, 2)),
                Integer.parseInt(setting.fiscalYearStartMmdd().substring(2))) : null;
        List<LedgerRow> ledger = mapper.findEntries(enterCd, empId);
        if (ledger.stream().anyMatch(r -> !r.leaveBasis().equals(basis))) {
            // docs/annual-leave-basis-design.md §6: 방식 전환 연도 처리 규칙 미정.
            return unresolved("산정 방식이 바뀐 사원이에요(전환 처리 기준 미정): " + basis);
        }

        // 발생일은 판단 기간 끝 다음 날이라 어제까지의 자료면 된다. 회계연도 기준 비례분은 입사한 회계연도 처음부터 필요하다.
        LocalDate from = fyStart == null ? hire : hireFiscalYearStart(hire, fyStart);
        LocalDate to = min(today.minusDays(1), lastWork);
        // 연차 자동 계산 시작일(도입일) 전은 일별 집계가 없다 → 시작일부터만 읽고, 그 전 평일은 출근으로 본다(AnnualLeaveCutover).
        LocalDate cut = cutover.resolve(enterCd);
        boolean beforeCut = cut != null && cut.isAfter(from);
        LocalDate loadFrom = beforeCut ? cut : from;
        AnnualLeaveAttendanceSource.Input input = attendance.load(enterCd, empId, loadFrom, to);
        if (!input.unresolved().isEmpty()) {
            return new Outcome("UNRESOLVED", 0, 0, 0, List.of(), input.unresolved());
        }
        AnnualLeaveRules.Attendance att = beforeCut
                ? AnnualLeaveCutover.assumePresentBefore(input.attendance(), from, min(cut.minusDays(1), to))
                : input.attendance();
        Set<String> notes = new TreeSet<>(input.inputNotes());
        if (!usageLinked) {
            notes.add(USAGE_INPUT_UNLINKED);
        }
        String note = String.join(",", notes);
        LocalDateTime now = LocalDateTime.now(clock);

        List<LedgerRow> computed = new ArrayList<>();
        if (fyStart == null) {
            for (AnnualLeaveRules.Accrual a : AnnualLeaveRules.accruals(hire, today, lastWork, att, rates::asOf)) {
                computed.add(accrualRow(empId, basis, a.kind().name(), a.grantDate(), LeaveDays.of(a.days()), a.period(),
                        a.lastUsableDate(), a.legalBasis(), note, now));
            }
        } else {
            for (AnnualLeaveFiscalYear.Accrual a : AnnualLeaveFiscalYear.accruals(hire, fyStart, today, lastWork,
                    att, rates::asOf)) {
                computed.add(accrualRow(empId, basis, a.kind().name(), a.grantDate(), a.days(), a.period(),
                        a.lastUsableDate(), a.legalBasis(), note, now));
            }
        }

        Map<String, LedgerRow> accrued = new HashMap<>();
        Map<String, LeaveDays> used = new HashMap<>();
        Set<String> expired = new TreeSet<>();
        boolean settled = false;
        for (LedgerRow r : ledger) {
            switch (r.entryType()) {
                case "ACCRUAL" -> accrued.put(key(r), r);
                case "USE" -> used.merge(key(r), days(r), LeaveDays::plus);
                case "USE_CANCEL" -> used.merge(key(r), LeaveDays.ZERO.minus(days(r)), LeaveDays::plus); // V119
                case "EXPIRE" -> expired.add(key(r));
                case "SETTLEMENT" -> settled = true;
                default -> throw new IllegalStateException("원장 종류를 알 수 없어요: " + r.entryType());
            }
        }
        if (beforeCut) {
            // 시작일 전 발생분은 자동으로 만들지 않는다(도입 시점 잔여 연차 OPENING 이 그 몫).
            computed.removeIf(r -> r.grantDate().isBefore(cut));
        }
        List<String> conflicts = new ArrayList<>();
        Map<String, LedgerRow> computedByKey = new HashMap<>();
        Map<LocalDate, List<LedgerRow>> accruedByGrantDate = new HashMap<>();
        computed.forEach(r -> computedByKey.put(key(r), r));
        accrued.values().forEach(r -> accruedByGrantDate.computeIfAbsent(r.grantDate(), ignored -> new ArrayList<>()).add(r));
        for (LedgerRow existing : accrued.values()) {
            if (OPENING.equals(existing.accrualKind()) || (beforeCut && existing.grantDate().isBefore(cut))) {
                continue;   // 손으로 넣은 도입 시점 잔여·시작일 전 발생은 재계산 대상이 아니다
            }
            if (!computedByKey.containsKey(key(existing))) {
                conflicts.add(existing.accrualKind() + " " + existing.grantDate()
                        + ": 원장에만 있고 재계산에서는 발생하지 않아요");
            }
        }
        int added = 0;
        for (LedgerRow c : computed) {
            LedgerRow existing = accrued.get(key(c));
            if (existing == null) {
                LedgerRow sameDate = accruedByGrantDate.getOrDefault(c.grantDate(), List.of()).stream()
                        .filter(r -> !canCoexistOnSameDate(r.accrualKind(), c.accrualKind()))
                        .findFirst()
                        .orElse(null);
                if (sameDate != null) {
                    conflicts.add(c.grantDate() + ": 원장 발생 종류 " + sameDate.accrualKind()
                            + ", 재계산 발생 종류 " + c.accrualKind());
                    continue;
                }
                mapper.insert(enterCd, c);
                accrued.put(key(c), c);
                accruedByGrantDate.computeIfAbsent(c.grantDate(), ignored -> new ArrayList<>()).add(c);
                added++;
            } else if (!days(existing).equals(days(c))) {
                conflicts.add(c.accrualKind() + " " + c.grantDate() + ": 원장 " + fmt(days(existing)) + "일, 재계산 "
                        + fmt(days(c)) + "일");
            }
        }

        // 제60조 제7항: 사용 기간(마지막 사용일)이 지나면 남은 일수가 소멸한다. 마지막 사용일 전에 퇴직하면 남은 일수는
        // 퇴직 시 미사용 연차로 넘기므로(수당 계산은 급여 모듈) 소멸로 적지 않는다.
        int expirations = 0;
        for (LedgerRow a : accrued.values().stream()
                .sorted((x, y) -> x.grantDate().compareTo(y.grantDate())).toList()) {
            LocalDate expireOn = a.lastUsableDate().plusDays(1);
            boolean beforeRetire = lastWork == null || a.lastUsableDate().isBefore(lastWork);
            if (expireOn.isAfter(today) || !beforeRetire || expired.contains(key(a))) {
                continue;
            }
            LeaveDays remaining = days(a).minus(used.getOrDefault(key(a), LeaveDays.ZERO));
            if (remaining.signum() < 0) {
                conflicts.add(a.accrualKind() + " " + a.grantDate() + ": 사용이 발생보다 많아요");
                continue;
            }
            mapper.insert(enterCd, new LedgerRow(null, empId, "EXPIRE", basis, a.accrualKind(), a.grantDate(), expireOn,
                    remaining.numerator(), remaining.denominator(), a.periodFrom(), a.periodTo(), a.lastUsableDate(),
                    EXPIRE_BASIS, usageLinked ? null : USAGE_INPUT_UNLINKED, BATCH_ACTOR, now));
            expirations++;
        }

        int settlements = 0;
        if (fyStart != null && lastWork != null && lastWork.isBefore(today) && !settled
                && (cut == null || !lastWork.isBefore(cut))) {
            // 퇴직 정산: 입사일 기준 − 회계연도 기준. 양수면 부족분, 음수는 차감하지 않는다(AnnualLeaveFiscalYear#settlement).
            AnnualLeaveFiscalYear.Settlement s = AnnualLeaveFiscalYear.settlement(hire, fyStart, lastWork, lastWork,
                    att, rates::asOf);
            mapper.insert(enterCd, new LedgerRow(null, empId, "SETTLEMENT", basis, null, lastWork, lastWork,
                    s.additionalDays().numerator(), s.additionalDays().denominator(), hire, lastWork, null,
                    SETTLEMENT_BASIS, "입사일 기준 " + fmt(s.hireDateTotal()) + ", 회계연도 기준 " + fmt(s.fiscalYearTotal())
                            + ", 차이 " + fmt(s.difference()), BATCH_ACTOR, now));
            settlements++;
        }
        return new Outcome("DONE", added, expirations, settlements, List.copyOf(conflicts), List.of());
    }

    private static boolean canCoexistOnSameDate(String firstKind, String secondKind) {
        return ("MONTHLY_FIRST_YEAR".equals(firstKind) && "PRORATED".equals(secondKind))
                || ("PRORATED".equals(firstKind) && "MONTHLY_FIRST_YEAR".equals(secondKind));
    }

    private static Outcome unresolved(String reason) {
        return new Outcome("UNRESOLVED", 0, 0, 0, List.of(), List.of(reason));
    }

    private static LedgerRow accrualRow(long empId, String basis, String kind, LocalDate grant, LeaveDays days,
            DateRange period, LocalDate lastUsable, String legalBasis, String note, LocalDateTime now) {
        return new LedgerRow(null, empId, "ACCRUAL", basis, kind, grant, grant, days.numerator(), days.denominator(),
                period.from(), period.to(), lastUsable, legalBasis, note.isEmpty() ? null : note, BATCH_ACTOR, now);
    }

    /** 입사일이 속한 회계연도의 시작일. */
    static LocalDate hireFiscalYearStart(LocalDate hire, MonthDay fyStart) {
        LocalDate s = fyStart.atYear(hire.getYear());
        return s.isAfter(hire) ? fyStart.atYear(hire.getYear() - 1) : s;
    }

    private static String key(LedgerRow r) {
        return r.accrualKind() + "|" + r.grantDate();
    }

    private static LeaveDays days(LedgerRow r) {
        return new LeaveDays(r.daysNum(), r.daysDen());
    }

    private static String fmt(LeaveDays d) {
        return d.denominator() == 1 ? Long.toString(d.numerator()) : d.numerator() + "/" + d.denominator();
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        Objects.requireNonNull(a, "a");
        return b == null || a.isBefore(b) ? a : b;
    }
}
