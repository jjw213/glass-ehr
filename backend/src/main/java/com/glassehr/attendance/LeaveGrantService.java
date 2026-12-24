package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveAllocator.Day;
import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.LeaveGrantMapper.EntryRow;
import com.glassehr.attendance.LeaveGrantMapper.RuleRow;
import com.glassehr.attendance.LeaveGrantMapper.StepRow;
import com.glassehr.attendance.LeaveGrantRules.Cycle;
import com.glassehr.attendance.LeaveGrantRules.Grant;
import com.glassehr.attendance.LeaveGrantRules.Rule;
import com.glassehr.attendance.LeaveGrantRules.Step;
import com.glassehr.attendance.LeaveGrantRules.Validity;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.CodeDtos.UsagePage;
import com.glassehr.code.CodeDtos.UsageSummary;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.dataimport.ImportCsv;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.setting.SettingReferences;
import com.glassehr.setting.SettingUsageService;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import com.glassehr.target.TargetRuleException;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.MonthDay;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 휴가 발생 규칙과 회사 휴가 원장(#160, V084).
 * <ul>
 *   <li>규칙: 근태코드(LEAVE_TYPE) 중 처리방식 COMPANY·UNPAID 에만 붙인다. 법정 연차(ANNUAL)는 연차 원장(#33)을 그대로 쓰고,
 *       법정보다 더 주는 가산 연차는 COMPANY 코드로 만들어 규칙을 붙인다.</li>
 *   <li>매일 배치({@link LeaveGrantDailyBatch})가 사원마다 {@link #sync}: 생길 발생분 GRANT, 유효기간이 지난 발생분 EXPIRE(+이월).</li>
 *   <li>휴가 신청은 원장 잔여(결재 중 포함)를 검사하고({@link #check}), 승인 때 USE 행을 남긴다({@link #recordUse}).</li>
 *   <li>수동 부여·CSV 일괄 부여·조정은 권한 LEAVE_GRANT_MANAGE.</li>
 * </ul>
 * 회사 약정 휴가라 법령 수치 계산이 없다. 원장 행은 고치거나 지우지 않는다.
 */
@Service
public class LeaveGrantService {

    static final Set<String> RULE_PROCESS_TYPES = Set.of("COMPANY", "UNPAID");
    static final int MAX_IMPORT_ROWS = 1000;
    static final List<String> IMPORT_HEADER = List.of("사번", "휴가코드", "일수", "시작일", "종료일", "메모");
    private static final BigDecimal MAX_DAYS = BigDecimal.valueOf(365);
    private static final int MAX_EXPIRE_ROUNDS = 20;

    private final LeaveGrantMapper mapper;
    private final AnnualLeaveLedgerMapper basis;
    private final EmployeeRepository employees;
    private final CommonCodeRepository codes;
    private final TargetEvaluator targets;
    private final LeaveRequestRepository requests;
    private final AnnualLeaveUsage annual;
    private final SettingUsageService usages;
    private final Clock clock;

    @Autowired
    public LeaveGrantService(LeaveGrantMapper mapper, AnnualLeaveLedgerMapper basis, EmployeeRepository employees,
            CommonCodeRepository codes, TargetEvaluator targets, LeaveRequestRepository requests,
            AnnualLeaveUsage annual, SettingUsageService usages) {
        this(mapper, basis, employees, codes, targets, requests, annual, usages, Clock.system(PunchDtos.SEOUL));
    }

    LeaveGrantService(LeaveGrantMapper mapper, AnnualLeaveLedgerMapper basis, EmployeeRepository employees,
            CommonCodeRepository codes, TargetEvaluator targets, LeaveRequestRepository requests,
            AnnualLeaveUsage annual, SettingUsageService usages, Clock clock) {
        this.usages = usages;
        this.mapper = mapper;
        this.basis = basis;
        this.employees = employees;
        this.codes = codes;
        this.targets = targets;
        this.requests = requests;
        this.annual = annual;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ 화면·API 형식

    public record StepView(int minServiceMonths, BigDecimal days) {
    }

    /** 규칙 저장 요청. periodStart·periodEnd 는 MMDD(PERIOD 만), target null = 모든 재직 사원. */
    public record RuleRequest(String leaveTypeCode, String ruleName, Cycle grantCycle, String periodStart,
            String periodEnd, Validity validityType, Integer validityMonths, TargetRule target, Boolean carryOver,
            BigDecimal carryOverLimitDays, LocalDate validFrom, LocalDate validTo, Boolean active,
            List<StepView> steps) {
    }

    public record RuleView(long ruleId, String leaveTypeCode, String ruleName, String grantCycle, String periodStart,
            String periodEnd, String validityType, Integer validityMonths, TargetRule target, boolean carryOver,
            BigDecimal carryOverLimitDays, LocalDate validFrom, LocalDate validTo, boolean active,
            List<StepView> steps) {
    }

    /** 수동 부여. validTo 필수(회사가 정한 사용 기한). */
    public record GrantRequest(Long empId, String leaveTypeCode, BigDecimal days, LocalDate validFrom,
            LocalDate validTo, String memo) {
    }

    /** 조정: 발생분 하나에 더하거나(양수) 빼는(음수) 일수, 사유 필수. */
    public record AdjustRequest(BigDecimal days, String memo) {
    }

    public record EntryView(long entryId, String leaveTypeCode, String entryType, String source, Long grantId,
            Long ruleId, Long requestId, LocalDate entryDate, String days, LocalDate validFrom, LocalDate validTo,
            String memo, String createdBy) {
    }

    /** 발생분 하나의 현재 상태. remaining 은 소멸분을 빼고 결재 중 신청을 빼기 전. */
    public record GrantBalance(long grantId, String leaveTypeCode, LocalDate validFrom, LocalDate validTo,
            String granted, String used, String remaining, boolean expired) {
    }

    public record LedgerView(long empId, List<GrantBalance> grants, List<EntryView> entries) {
    }

    public record ImportResult(int granted) {
    }

    /** 배치 한 사원 결과. */
    public record SyncResult(int granted, int expired, int carried) {
    }

    // ------------------------------------------------------------------ 규칙

    @Transactional(readOnly = true)
    public List<RuleView> rules(String enterCd) {
        Map<Long, List<StepView>> steps = stepsByRule(enterCd);
        return mapper.findRules(enterCd).stream()
                .map(r -> view(r, steps.getOrDefault(r.ruleId, List.of())))
                .toList();
    }

    @Transactional
    public RuleView create(AuthUser user, RuleRequest req) {
        String enterCd = user.enterCd();
        RuleRow row = toRow(enterCd, req, requireRuleCode(enterCd, req.leaveTypeCode()));
        row.actor = user.loginId();
        row.at = now();
        mapper.insertRule(enterCd, row);
        writeSteps(enterCd, row.ruleId, req.steps());
        return view(mapper.findRule(enterCd, row.ruleId), stepsByRule(enterCd).get(row.ruleId));
    }

    /** 규칙 수정. 휴가 종류는 바꾸지 않는다. 이미 원장에 들어간 발생분은 그대로 둔다. */
    @Transactional
    public RuleView update(AuthUser user, long ruleId, RuleRequest req) {
        String enterCd = user.enterCd();
        RuleRow existing = mapper.findRule(enterCd, ruleId);
        if (existing == null) {
            throw AttendanceException.notFound("휴가 발생 규칙이 없어요");
        }
        if (req.leaveTypeCode() != null && !req.leaveTypeCode().equals(existing.leaveTypeCode)) {
            throw AttendanceException.badRequest("규칙의 휴가 종류는 바꿀 수 없어요. 새 규칙을 만들어 주세요");
        }
        RuleRow row = toRow(enterCd, req, requireRuleCode(enterCd, existing.leaveTypeCode));
        row.ruleId = ruleId;
        row.actor = user.loginId();
        row.at = now();
        mapper.updateRule(enterCd, row);
        mapper.deleteSteps(enterCd, ruleId);
        writeSteps(enterCd, ruleId, req.steps());
        return view(mapper.findRule(enterCd, ruleId), stepsByRule(enterCd).get(ruleId));
    }

    /**
     * 규칙 삭제(docs/common-parts-design.md 7.1, #223). 원장에 이 규칙으로 생긴 행이 없을 때만 지운다.
     * 원장 행이 있으면 409 + 건수 — 사용 안 함으로 바꾸면 새 발생에서만 빠지고 지난 발생분은 그대로 남는다.
     */
    @Transactional
    public void deleteRule(AuthUser user, long ruleId) {
        String enterCd = user.enterCd();
        if (mapper.findRuleForUpdate(enterCd, ruleId) == null) {
            throw AttendanceException.notFound("휴가 발생 규칙이 없어요");
        }
        usages.inUseMessage(enterCd, SettingReferences.LEAVE_GRANT_RULE, ruleId).ifPresent(m -> {
            throw AttendanceException.conflict(m);
        });
        mapper.deleteRule(enterCd, ruleId);
    }

    /** 사용처 요약(테이블별 건수). 다른 법인 규칙은 404. */
    @Transactional(readOnly = true)
    public UsageSummary ruleUsages(AuthUser user, long ruleId) {
        requireRule(user.enterCd(), ruleId);
        return usages.summary(user.enterCd(), SettingReferences.LEAVE_GRANT_RULE, ruleId,
                user.has(Permission.EMP_READ_ALL));
    }

    /** 사용처 행 목록(사번·이름). 사원 조회 권한(EMP_READ_ALL)이 있어야 한다. */
    @Transactional(readOnly = true)
    public UsagePage ruleUsageRows(AuthUser user, long ruleId, String table, int page) {
        requireRule(user.enterCd(), ruleId);
        if (!user.has(Permission.EMP_READ_ALL)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN,
                    "사용처 사원 목록은 전체 사원 조회 권한이 있어야 볼 수 있어요. 건수만 볼 수 있어요", List.of());
        }
        try {
            return usages.rows(user.enterCd(), SettingReferences.LEAVE_GRANT_RULE, ruleId, table, page)
                    .orElseThrow(() -> AttendanceException.badRequest("휴가 발생 규칙을 참조하지 않는 테이블이에요: " + table));
        } catch (IllegalArgumentException e) {
            throw AttendanceException.badRequest(e.getMessage());
        }
    }

    private void requireRule(String enterCd, long ruleId) {
        if (mapper.findRule(enterCd, ruleId) == null) {
            throw AttendanceException.notFound("휴가 발생 규칙이 없어요");
        }
    }

    private RuleRow toRow(String enterCd, RuleRequest req, CommonCode code) {
        if (req.ruleName() == null || req.ruleName().isBlank() || req.ruleName().strip().length() > 100) {
            throw AttendanceException.badRequest("규칙 이름을 100자 이내로 넣어 주세요");
        }
        if (req.grantCycle() == null || req.validityType() == null) {
            throw AttendanceException.badRequest("발생 주기와 유효기간을 골라 주세요");
        }
        RuleRow row = new RuleRow();
        row.leaveTypeCode = code.getCode();
        row.ruleName = req.ruleName().strip();
        row.grantCycle = req.grantCycle().name();
        if (req.grantCycle() == Cycle.PERIOD) {
            row.periodStartMmdd = mmdd(req.periodStart(), "기간 시작");
            row.periodEndMmdd = mmdd(req.periodEnd(), "기간 끝");
        } else if (req.periodStart() != null || req.periodEnd() != null) {
            throw AttendanceException.badRequest("기간은 기간 한정 주기에만 넣어요");
        }
        row.validityType = req.validityType().name();
        if (req.validityType() == Validity.MONTHS) {
            if (req.validityMonths() == null || req.validityMonths() < 1 || req.validityMonths() > 120) {
                throw AttendanceException.badRequest("유효 개월 수는 1~120 사이로 넣어 주세요");
            }
            row.validityMonths = req.validityMonths();
        } else if (req.validityMonths() != null) {
            throw AttendanceException.badRequest("유효 개월 수는 '발생일부터 N개월'에만 넣어요");
        }
        if (req.validityType() == Validity.PERIOD_END && req.grantCycle() != Cycle.PERIOD) {
            throw AttendanceException.badRequest("'기간 끝까지' 유효기간은 기간 한정 주기에만 쓸 수 있어요");
        }
        if (req.target() != null) {
            try {
                row.targetRule = targets.toJson(enterCd, req.target());
            } catch (TargetRuleException e) {
                throw AttendanceException.badRequest(e.getMessage());
            }
        }
        boolean carry = Boolean.TRUE.equals(req.carryOver());
        row.carryOverYn = carry ? "Y" : "N";
        if (carry) {
            if (req.carryOverLimitDays() == null || req.carryOverLimitDays().signum() <= 0) {
                throw AttendanceException.badRequest("이월 한도 일수를 넣어 주세요");
            }
            days(req.carryOverLimitDays());
            row.carryOverLimitDays = req.carryOverLimitDays();
        } else if (req.carryOverLimitDays() != null) {
            throw AttendanceException.badRequest("이월하지 않으면 이월 한도를 넣지 않아요");
        }
        row.validFrom = req.validFrom() == null ? today() : req.validFrom();
        if (req.validTo() != null && req.validTo().isBefore(row.validFrom)) {
            throw AttendanceException.badRequest("규칙 종료일은 시작일과 같거나 뒤여야 해요");
        }
        row.validTo = req.validTo();
        row.useYn = Boolean.FALSE.equals(req.active()) ? "N" : "Y";
        checkSteps(req.steps());
        return row;
    }

    private static void checkSteps(List<StepView> steps) {
        if (steps == null || steps.isEmpty() || steps.size() > 50) {
            throw AttendanceException.badRequest("근속 구간을 1~50개 넣어 주세요");
        }
        Set<Integer> seen = new HashSet<>();
        boolean any = false;
        for (StepView s : steps) {
            if (s == null || s.days() == null || s.minServiceMonths() < 0 || s.minServiceMonths() > 1200) {
                throw AttendanceException.badRequest("근속월수는 0~1200, 일수는 꼭 넣어 주세요");
            }
            if (!seen.add(s.minServiceMonths())) {
                throw AttendanceException.badRequest("같은 근속월수 구간이 두 번 있어요: " + s.minServiceMonths());
            }
            if (s.days().signum() < 0) {
                throw AttendanceException.badRequest("일수는 0 이상이어야 해요");
            }
            if (s.days().signum() > 0) {
                days(s.days());
                any = true;
            }
        }
        if (!any) {
            throw AttendanceException.badRequest("일수가 있는 구간이 하나는 있어야 해요");
        }
    }

    private void writeSteps(String enterCd, long ruleId, List<StepView> steps) {
        for (StepView s : steps) {
            mapper.insertStep(enterCd, ruleId, new StepRow(ruleId, s.minServiceMonths(), s.days()));
        }
    }

    private Map<Long, List<StepView>> stepsByRule(String enterCd) {
        Map<Long, List<StepView>> out = new LinkedHashMap<>();
        for (StepRow s : mapper.findSteps(enterCd)) {
            out.computeIfAbsent(s.ruleId, k -> new ArrayList<>()).add(new StepView(s.minServiceMonths, s.days));
        }
        return out;
    }

    private RuleView view(RuleRow r, List<StepView> steps) {
        return new RuleView(r.ruleId, r.leaveTypeCode, r.ruleName, r.grantCycle, r.periodStartMmdd, r.periodEndMmdd,
                r.validityType, r.validityMonths, r.targetRule == null ? null : targets.fromJson(r.targetRule),
                "Y".equals(r.carryOverYn), r.carryOverLimitDays, r.validFrom, r.validTo, "Y".equals(r.useYn),
                steps == null ? List.of() : steps);
    }

    /** 규칙을 붙일 수 있는 휴가 종류: LEAVE_TYPE 의 COMPANY·UNPAID. */
    private CommonCode requireRuleCode(String enterCd, String leaveTypeCode) {
        if (leaveTypeCode == null || leaveTypeCode.isBlank()) {
            throw AttendanceException.badRequest("휴가 종류를 골라 주세요");
        }
        CommonCode code = codes.findByEnterCdAndGroupCodeAndCode(enterCd, CodeGroups.LEAVE_TYPE, leaveTypeCode)
                .orElseThrow(() -> AttendanceException.badRequest("없는 휴가 종류예요: " + leaveTypeCode));
        if (!RULE_PROCESS_TYPES.contains(code.getProcessType())) {
            throw AttendanceException.badRequest("발생 규칙·부여는 회사 휴가(COMPANY)·무급 휴가(UNPAID)에만 쓸 수 있어요. "
                    + "법정 연차는 연차 원장이 따로 계산해요");
        }
        return code;
    }

    private static String mmdd(String s, String label) {
        if (s == null || !s.matches("(0[1-9]|1[0-2])(0[1-9]|[12][0-9]|3[01])") || "0229".equals(s)) {
            throw AttendanceException.badRequest(label + " 월일을 MMDD 로 넣어 주세요(2월 29일 제외)");
        }
        try {
            MonthDay.of(Integer.parseInt(s.substring(0, 2)), Integer.parseInt(s.substring(2)));
        } catch (java.time.DateTimeException e) {
            throw AttendanceException.badRequest(label + " 월일이 없는 날짜예요: " + s);
        }
        return s;
    }

    private static MonthDay monthDay(String mmdd) {
        return MonthDay.of(Integer.parseInt(mmdd.substring(0, 2)), Integer.parseInt(mmdd.substring(2)));
    }

    private static LeaveDays days(BigDecimal d) {
        try {
            return LeaveGrantRules.halfDays(d);
        } catch (IllegalArgumentException | ArithmeticException e) {
            throw AttendanceException.badRequest("일수는 0.5일 단위로 넣어 주세요");
        }
    }

    // ------------------------------------------------------------------ 매일 배치

    /** 한 사원을 오늘 기준으로 맞춘다(발생·소멸·이월). 같은 날 여러 번 돌려도 한 번만 들어간다. */
    @Transactional
    public SyncResult sync(String enterCd, long empId, LocalDate today) {
        return sync(enterCd, empId, today, new HashMap<>());
    }

    /**
     * @param targetCache (규칙 ID|발생일) → 대상 사원 목록. 배치가 사원 사이에 같이 쓴다(대상자 조건 평가는 법인 전체를 본다).
     */
    @Transactional
    public SyncResult sync(String enterCd, long empId, LocalDate today, Map<String, List<Long>> targetCache) {
        Employee e = employees.findForUpdate(enterCd, empId)
                .orElseThrow(() -> new IllegalStateException("사원이 없어요: " + empId));
        Map<Long, RuleRow> rules = new HashMap<>();
        // 규칙 삭제도 같은 행 잠금을 잡으므로 사용처 확인과 원장 발생 사이에 규칙이 사라지지 않는다.
        mapper.findRulesForUpdate(enterCd).forEach(r -> rules.put(r.ruleId, r));
        Map<Long, List<StepView>> steps = stepsByRule(enterCd);
        Set<String> keys = new HashSet<>();
        for (EntryRow r : mapper.findEntries(enterCd, empId, null)) {
            if (r.grantKey != null) {
                keys.add(r.grantKey);
            }
        }
        int granted = 0;
        if (e.getHireDate() != null) {
            for (RuleRow row : rules.values()) {
                if (!"Y".equals(row.useYn)) {
                    continue;
                }
                Rule rule = rule(row, steps.getOrDefault(row.ruleId, List.of()));
                for (Grant g : LeaveGrantRules.due(rule, e.getHireDate(), e.getRetireDate(),
                        year -> fiscalStart(enterCd, year), today)) {
                    if (keys.contains(g.key()) || !isTarget(enterCd, empId, row, g.grantDate(), targetCache)) {
                        continue;
                    }
                    insertGrant(enterCd, empId, row.leaveTypeCode, "RULE", g.key(), row.ruleId, g.grantDate(),
                            g.days(), g.grantDate(), g.validTo(), null, "BATCH");
                    keys.add(g.key());
                    granted++;
                }
            }
        }
        int[] expired = expire(enterCd, empId, today, rules);
        return new SyncResult(granted, expired[0], expired[1]);
    }

    private boolean isTarget(String enterCd, long empId, RuleRow row, LocalDate date,
            Map<String, List<Long>> cache) {
        if (row.targetRule == null) {
            return true;
        }
        List<Long> ids = cache.computeIfAbsent(enterCd + "|" + row.ruleId + "|" + date,
                k -> targets.targets(enterCd, targets.fromJson(row.targetRule), date));
        return ids.contains(empId);
    }

    /** FISCAL_YEAR 주기의 시작 월일: 연차 산정 설정이 회계연도면 그 시작 월일, 아니면 1월 1일. */
    private MonthDay fiscalStart(String enterCd, int year) {
        LocalDate firstDay = LocalDate.of(year, 1, 1);
        AnnualLeaveLedgerMapper.BasisSetting s = basis.findSetting(enterCd, firstDay);
        if (s != null && AnnualLeaveLedgerService.FISCAL_YEAR.equals(s.leaveBasis())
                && s.fiscalYearStartMmdd() != null) {
            return monthDay(s.fiscalYearStartMmdd());
        }
        AnnualLeaveLedgerMapper.EffectiveBasisSetting first = basis.findFirstSetting(enterCd, firstDay,
                LocalDate.of(year, 12, 31));
        if (first != null && AnnualLeaveLedgerService.FISCAL_YEAR.equals(first.leaveBasis())
                && first.fiscalYearStartMmdd() != null) {
            MonthDay start = monthDay(first.fiscalYearStartMmdd());
            if (!start.atYear(year).isBefore(first.validFrom())) {
                return start;
            }
        }
        return MonthDay.of(1, 1);
    }

    static Rule rule(RuleRow r, List<StepView> steps) {
        return new Rule(r.ruleId, Cycle.valueOf(r.grantCycle),
                r.periodStartMmdd == null ? null : monthDay(r.periodStartMmdd),
                r.periodEndMmdd == null ? null : monthDay(r.periodEndMmdd), Validity.valueOf(r.validityType),
                r.validityMonths,
                steps.stream().map(s -> new Step(s.minServiceMonths(), LeaveGrantRules.halfDays(s.days()))).toList(),
                r.validFrom, r.validTo);
    }

    /**
     * 유효기간 끝이 지난 발생분을 소멸시킨다(소멸일 = 끝 다음 날, 일수 = 남은 일수). 규칙 발생분이고 규칙이 이월을 허용하면
     * 남은 일수를 한도까지 이월분(CARRY)으로 한 번 다시 준다. 이월분 유효기간은 원래 끝 다음 날 ~ 끝 + 1년.
     *
     * <p>유효기간 안의 날로 낸 신청이 아직 결재 중이면 그 몫은 소멸시키지 않고 남겨 둔다(늦게 승인돼도 원래 휴가일에 쓸 수
     * 있게). 나중에 그 신청이 승인되지 않아 남겨 둔 몫이 풀리면 그날 추가로 소멸(ADJUST -)시키고, 이월 한도가 남았으면
     * 그만큼 이월분에 더한다.
     *
     * @return [소멸 건수, 이월 건수]
     */
    private int[] expire(String enterCd, long empId, LocalDate today, Map<Long, RuleRow> rules) {
        int expired = 0;
        int carried = 0;
        for (int round = 0; round < MAX_EXPIRE_ROUNDS; round++) {
            List<EntryRow> entries = mapper.findEntries(enterCd, empId, null);
            Map<Long, Balance> balances = balances(entries);
            Map<String, Map<Long, LeaveDays>> reservedByType = new HashMap<>();
            boolean changed = false;
            for (Balance b : balances.values()) {
                if (!b.grant.validTo.isBefore(today) || (b.expired && b.usable().signum() <= 0)) {
                    continue;
                }
                LeaveDays held = reservedByType
                        .computeIfAbsent(b.grant.leaveTypeCode, t -> reserved(enterCd, empId, balances.values(), t))
                        .getOrDefault(b.grant.entryId, LeaveDays.ZERO);
                LeaveDays left = b.usable().minus(held);
                if (left.signum() < 0) {
                    left = LeaveDays.ZERO;
                }
                if (b.expired && left.signum() == 0) {
                    continue; // 남겨 둔 몫이 아직 결재 중이다.
                }
                LocalDate day = b.grant.validTo.plusDays(1);
                if (!b.expired) {
                    EntryRow x = entry(empId, b.grant.leaveTypeCode, "EXPIRE", "BATCH", b.grant.entryId, day, left,
                            null, "BATCH");
                    x.ruleId = b.grant.ruleId;
                    mapper.insertEntry(enterCd, x);
                    expired++;
                } else {
                    EntryRow x = entry(empId, b.grant.leaveTypeCode, "ADJUST", "BATCH", b.grant.entryId, today,
                            LeaveDays.ZERO.minus(left), "소멸(소멸 때 결재 중이던 신청이 승인되지 않은 몫)", "BATCH");
                    x.ruleId = b.grant.ruleId;
                    mapper.insertEntry(enterCd, x);
                }
                changed = true;
                RuleRow rule = b.grant.ruleId == null ? null : rules.get(b.grant.ruleId);
                if (rule != null && "RULE".equals(b.grant.source) && "Y".equals(rule.carryOverYn) && left.signum() > 0
                        && carry(enterCd, empId, b, rule, left, day, balances.values())) {
                    carried++;
                }
            }
            if (!changed) {
                break;
            }
        }
        return new int[] {expired, carried};
    }

    /** 소멸된 남은 일수를 이월 한도 안에서 이월분에 넣는다. 이월분이 이미 있으면 한도까지 더한다. */
    private boolean carry(String enterCd, long empId, Balance b, RuleRow rule, LeaveDays left, LocalDate day,
            Collection<Balance> balances) {
        LeaveDays limit = LeaveGrantRules.halfDays(rule.carryOverLimitDays);
        String key = "C" + b.grant.entryId;
        Balance existing = balances.stream().filter(c -> key.equals(c.grant.grantKey)).findFirst().orElse(null);
        LeaveDays room = existing == null ? limit : limit.minus(existing.granted());
        LeaveDays carry = left.minus(room).signum() > 0 ? room : left;
        if (carry.signum() <= 0) {
            return false;
        }
        if (existing == null) {
            insertGrant(enterCd, empId, b.grant.leaveTypeCode, "CARRY", key, rule.ruleId, day, carry, day,
                    b.grant.validTo.plusYears(1), "이월(" + b.grant.entryDate + " 발생분)", "BATCH");
            return true;
        }
        if (existing.expired) {
            return false;
        }
        EntryRow x = entry(empId, b.grant.leaveTypeCode, "ADJUST", "BATCH", existing.grant.entryId, today(), carry,
                "이월 추가(" + b.grant.entryDate + " 발생분, 결재 중이던 몫)", "BATCH");
        x.ruleId = rule.ruleId;
        mapper.insertEntry(enterCd, x);
        return true;
    }

    /** 결재 중 신청(신청 순)이 발생분마다 잡아 둔 일수. */
    private Map<Long, LeaveDays> reserved(String enterCd, long empId, Collection<Balance> balances, String type) {
        Map<Long, LeaveDays> out = new HashMap<>();
        List<Pool> pools = pools(balances, type);
        for (LeaveRequest r : pending(enterCd, empId, type)) {
            for (AnnualLeaveAllocator.Use u : AnnualLeaveAllocator.allocate(pools,
                    annual.daysOf(enterCd, r.getRequestId())).uses()) {
                out.merge(Long.parseLong(u.pool().accrualKind), u.days(), LeaveDays::plus);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ 사용(휴가 신청·승인)

    /** 원장으로 관리하는 휴가 종류인가(규칙이나 원장 행이 있다). 아니면 휴가 신청은 근태코드 연간 한도만 본다. */
    boolean managed(String enterCd, String leaveTypeCode) {
        return mapper.isManaged(enterCd, leaveTypeCode);
    }

    /**
     * 원장 발생분. Pool 의 accrualKind = 발생 행 ID. 소멸된 발생분은 소멸 때 결재 중 신청 몫으로 남겨 둔 일수만 넣는다
     * (유효기간 안의 날에만 쓸 수 있다).
     */
    List<Pool> pools(String enterCd, long empId, String leaveTypeCode) {
        return pools(balances(mapper.findEntries(enterCd, empId, leaveTypeCode)).values(), leaveTypeCode);
    }

    private static List<Pool> pools(Collection<Balance> balances, String leaveTypeCode) {
        List<Pool> pools = new ArrayList<>();
        for (Balance b : balances) {
            if (!leaveTypeCode.equals(b.grant.leaveTypeCode) || (b.expired && b.usable().signum() <= 0)) {
                continue;
            }
            LeaveDays cap = b.expired ? b.granted().minus(b.expiredDays) : b.granted();
            pools.add(new Pool(leaveTypeCode, String.valueOf(b.grant.entryId), b.grant.validFrom, b.grant.validTo,
                    cap, b.used));
        }
        return pools;
    }

    /** 원장 잔여에서 결재 중 같은 종류 신청(신청 순)이 잡아 둔 일수를 뺀 발생분(외부 근태 가져오기 잔여 검사도 쓴다, #357). */
    List<Pool> poolsAfterPending(String enterCd, long empId, String leaveTypeCode) {
        List<Pool> pools = pools(enterCd, empId, leaveTypeCode);
        for (LeaveRequest r : pending(enterCd, empId, leaveTypeCode)) {
            AnnualLeaveAllocator.allocate(pools, annual.daysOf(enterCd, r.getRequestId()));
        }
        return pools;
    }

    /** 휴가 신청 검사: 원장 잔여에서 결재 중 같은 종류 신청(신청 순)을 먼저 빼고 이번 신청일을 담는다. */
    void check(String enterCd, long empId, CommonCode code, List<Day> wanted) {
        List<Pool> pools = poolsAfterPending(enterCd, empId, code.getCode());
        AnnualLeaveAllocator.Result res = AnnualLeaveAllocator.allocate(pools, wanted);
        if (!res.ok()) {
            throw AttendanceException.conflict(code.getCodeName() + " 잔여일수가 부족해요: " + res.shortDate()
                    + "에 쓸 수 있는 일수가 " + res.shortage() + "일 모자라요(결재 중인 신청 포함)");
        }
    }

    /** 승인된 신청의 휴가일을 발생분에 나눠 USE 행으로 남긴다. 모자라면 아무것도 쓰지 않고 결과를 돌려준다. */
    AnnualLeaveAllocator.Result recordUse(LeaveRequest r, LocalDateTime now) {
        return recordUse(r, now, false);
    }

    /**
     * 가져온 휴가를 되돌릴 때(#357) 그 신청의 USE 행마다 같은 발생분·일수의 사용 취소(USE_CANCEL) 행을 더한다(추가만, V084).
     * 호출 측이 사원 행을 잠근다. 더한 행 수.
     */
    /**
     * 확정 전 잔여 검사(#357): 다시 가져오면 되돌릴 신청 r 의 USE 행을 같은 발생분(Pool.accrualKind = 발생 행 ID) 잔여에
     * 돌려놓는다({@link #cancelUse}와 같은 행을 쓴다). 원장은 바꾸지 않는다.
     */
    void restoreUse(LeaveRequest r, List<Pool> pools) {
        for (EntryRow u : mapper.findEntries(r.getEnterCd(), r.getEmpId(), r.getLeaveTypeCode())) {
            if ("USE".equals(u.entryType) && r.getRequestId().equals(u.requestId) && u.grantId != null) {
                for (Pool p : pools) {
                    if (p.accrualKind.equals(String.valueOf(u.grantId))) {
                        p.remaining = p.remaining.plus(new LeaveDays(u.daysNum, u.daysDen));
                        break;
                    }
                }
            }
        }
    }

    int cancelUse(LeaveRequest r, LocalDateTime now) {
        int n = 0;
        for (EntryRow u : mapper.findEntries(r.getEnterCd(), r.getEmpId(), r.getLeaveTypeCode())) {
            if ("USE".equals(u.entryType) && r.getRequestId().equals(u.requestId)) {
                EntryRow x = entry(r.getEmpId(), r.getLeaveTypeCode(), "USE_CANCEL", "LEAVE", u.grantId, u.entryDate,
                        new LeaveDays(u.daysNum, u.daysDen), "가져온 휴가 되돌리기", "LEAVE-" + r.getRequestId());
                x.requestId = r.getRequestId();
                x.createdAt = now;
                mapper.insertEntry(r.getEnterCd(), x);
                n++;
            }
        }
        return n;
    }

    /** allowShort 가 true 면 모자라도 담을 수 있는 만큼은 USE 행으로 남긴다(외부 근태 가져오기, #357). */
    AnnualLeaveAllocator.Result recordUse(LeaveRequest r, LocalDateTime now, boolean allowShort) {
        String enterCd = r.getEnterCd();
        List<Pool> pools = pools(enterCd, r.getEmpId(), r.getLeaveTypeCode());
        AnnualLeaveAllocator.Result result = null;
        for (LeaveRequest p : pending(enterCd, r.getEmpId(), r.getLeaveTypeCode())) {
            AnnualLeaveAllocator.Result allocated = AnnualLeaveAllocator.allocate(pools,
                    annual.daysOf(enterCd, p.getRequestId()));
            if (p.getRequestId().equals(r.getRequestId())) {
                result = allocated;
                break;
            }
        }
        if (result == null) {
            result = AnnualLeaveAllocator.allocate(pools, annual.daysOf(enterCd, r.getRequestId()));
        }
        if (!result.ok() && !allowShort) {
            return result;
        }
        for (AnnualLeaveAllocator.Use u : result.uses()) {
            EntryRow x = entry(r.getEmpId(), r.getLeaveTypeCode(), "USE", "LEAVE", Long.parseLong(u.pool().accrualKind),
                    u.date(), u.days(), null, "LEAVE-" + r.getRequestId());
            x.requestId = r.getRequestId();
            x.createdAt = now;
            mapper.insertEntry(enterCd, x);
        }
        return result;
    }

    private List<LeaveRequest> pending(String enterCd, long empId, String leaveTypeCode) {
        List<LeaveRequest> out = new ArrayList<>();
        for (LeaveRequest.ProcessType t : List.of(LeaveRequest.ProcessType.COMPANY, LeaveRequest.ProcessType.UNPAID)) {
            for (LeaveRequest r : requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(enterCd,
                    empId, t, LeaveRequest.Status.IN_PROGRESS)) {
                if (leaveTypeCode.equals(r.getLeaveTypeCode())) {
                    out.add(r);
                }
            }
        }
        out.sort((a, b) -> Long.compare(a.getRequestId(), b.getRequestId()));
        return out;
    }

    // ------------------------------------------------------------------ 수동 부여·일괄 부여·조정·조회

    @Transactional
    public EntryView grant(AuthUser user, GrantRequest req) {
        String enterCd = user.enterCd();
        if (req.empId() == null) {
            throw AttendanceException.badRequest("사원을 골라 주세요");
        }
        Employee e = employees.findForUpdate(enterCd, req.empId())
                .orElseThrow(() -> AttendanceException.notFound("사원이 없어요"));
        CommonCode code = requireRuleCode(enterCd, req.leaveTypeCode());
        LeaveDays d = grantDays(req.days());
        checkPeriod(req.validFrom(), req.validTo());
        EntryRow x = insertGrant(enterCd, e.getEmpId(), code.getCode(), "MANUAL", "M-" + UUID.randomUUID(), null,
                today(), d, req.validFrom(), req.validTo(), memo(req.memo()), user.loginId());
        return view(x);
    }

    /**
     * CSV 일괄 부여(엑셀에서 CSV 로 저장, 열: 사번·휴가코드·일수·시작일·종료일·메모). 한 행이라도 틀리면 아무것도 넣지 않고
     * 행 번호와 사유를 돌려준다.
     */
    @Transactional
    public ImportResult importGrants(AuthUser user, byte[] file) {
        String enterCd = user.enterCd();
        List<List<String>> rows;
        try {
            rows = ImportCsv.parse(ImportCsv.decode(file));
        } catch (ImportCsv.MalformedCsvException e) {
            throw AttendanceException.badRequest("CSV 형식이 올바르지 않아요: " + e.getMessage());
        }
        if (rows.isEmpty() || !rows.get(0).stream().map(String::strip).toList().subList(0,
                Math.min(rows.get(0).size(), IMPORT_HEADER.size())).equals(IMPORT_HEADER)) {
            throw AttendanceException.badRequest("첫 줄은 " + String.join(",", IMPORT_HEADER) + " 이어야 해요");
        }
        record Parsed(long empId, String code, LeaveDays days, LocalDate from, LocalDate to, String memo) {
        }
        List<Parsed> parsed = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> c = rows.get(i);
            if (c.stream().allMatch(String::isBlank) || c.get(0).strip().startsWith(ImportCsv.COMMENT)) {
                continue;
            }
            int line = i + 1;
            try {
                if (c.size() < 5) {
                    throw AttendanceException.badRequest("칸이 모자라요");
                }
                Employee e = employees.findByEnterCdAndEmpNo(enterCd, c.get(0).strip())
                        .orElseThrow(() -> AttendanceException.badRequest("없는 사번이에요"));
                CommonCode code = requireRuleCode(enterCd, c.get(1).strip());
                LeaveDays d;
                try {
                    d = grantDays(new BigDecimal(c.get(2).strip()));
                } catch (NumberFormatException ex) {
                    throw AttendanceException.badRequest("일수가 숫자가 아니에요");
                }
                LocalDate from = date(c.get(3));
                LocalDate to = date(c.get(4));
                checkPeriod(from, to);
                parsed.add(new Parsed(e.getEmpId(), code.getCode(), d, from, to,
                        memo(c.size() > 5 ? c.get(5) : null)));
            } catch (AttendanceException ex) {
                errors.add(line + "행: " + ex.getMessage());
            }
            if (parsed.size() + errors.size() > MAX_IMPORT_ROWS) {
                throw AttendanceException.badRequest("한 번에 " + MAX_IMPORT_ROWS + "행까지 올릴 수 있어요");
            }
        }
        if (!errors.isEmpty()) {
            throw new AttendanceException(HttpStatus.BAD_REQUEST,
                    "틀린 행이 " + errors.size() + "개 있어 하나도 넣지 않았어요. " + String.join(" / ",
                            errors.subList(0, Math.min(errors.size(), 20))), List.of());
        }
        if (parsed.isEmpty()) {
            throw AttendanceException.badRequest("넣을 행이 없어요");
        }
        LocalDate today = today();
        for (Parsed p : parsed) {
            insertGrant(enterCd, p.empId(), p.code(), "IMPORT", "I-" + UUID.randomUUID(), null, today, p.days(),
                    p.from(), p.to(), p.memo(), user.loginId());
        }
        return new ImportResult(parsed.size());
    }

    /** 발생분 하나 조정(사유 필수). 줄일 때 이미 쓴 일수 아래로는 못 줄인다. 소멸된 발생분은 조정하지 않는다. */
    @Transactional
    public EntryView adjust(AuthUser user, long grantId, AdjustRequest req) {
        String enterCd = user.enterCd();
        EntryRow g = mapper.findEntry(enterCd, grantId);
        if (g == null || !"GRANT".equals(g.entryType)) {
            throw AttendanceException.notFound("발생분이 없어요");
        }
        employees.findForUpdate(enterCd, g.empId).orElseThrow(() -> AttendanceException.notFound("사원이 없어요"));
        if (req.days() == null || req.days().signum() == 0 || req.days().abs().compareTo(MAX_DAYS) > 0) {
            throw AttendanceException.badRequest("조정 일수를 0이 아닌 값으로 넣어 주세요");
        }
        String memo = memo(req.memo());
        if (memo == null) {
            throw AttendanceException.badRequest("조정 사유를 넣어 주세요");
        }
        LeaveDays abs = days(req.days().abs());
        LeaveDays d = req.days().signum() > 0 ? abs : LeaveDays.ZERO.minus(abs);
        Balance b = balances(mapper.findEntries(enterCd, g.empId, g.leaveTypeCode)).get(grantId);
        if (b.expired) {
            throw AttendanceException.conflict("소멸된 발생분은 조정할 수 없어요");
        }
        if (b.remaining().plus(d).signum() < 0) {
            throw AttendanceException.conflict("남은 일수(" + b.remaining() + "일)보다 많이 줄일 수 없어요");
        }
        EntryRow x = entry(g.empId, g.leaveTypeCode, "ADJUST", "MANUAL", grantId, today(), d, memo, user.loginId());
        mapper.insertEntry(enterCd, x);
        return view(x);
    }

    /** 원장 조회: 관리자(LEAVE_GRANT_MANAGE) 또는 본인. 다른 법인 사원은 404. */
    @Transactional(readOnly = true)
    public LedgerView ledger(AuthUser user, long empId) {
        String enterCd = user.enterCd();
        employees.findByEnterCdAndEmpId(enterCd, empId).orElseThrow(() -> AttendanceException.notFound("사원이 없어요"));
        if (!user.has(Permission.LEAVE_GRANT_MANAGE) && !user.isSelf(empId)) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, "다른 사원의 휴가 원장은 볼 수 없어요", List.of());
        }
        List<EntryRow> entries = mapper.findEntries(enterCd, empId, null);
        List<GrantBalance> grants = balances(entries).values().stream()
                .map(b -> new GrantBalance(b.grant.entryId, b.grant.leaveTypeCode, b.grant.validFrom, b.grant.validTo,
                        b.granted().toString(), b.used.toString(), b.usable().toString(), b.expired))
                .toList();
        return new LedgerView(empId, grants, entries.stream().map(LeaveGrantService::view).toList());
    }

    private static LeaveDays grantDays(BigDecimal d) {
        if (d == null || d.signum() <= 0 || d.compareTo(MAX_DAYS) > 0) {
            throw AttendanceException.badRequest("부여 일수는 0보다 크고 365 이하로 넣어 주세요");
        }
        return days(d);
    }

    private static void checkPeriod(LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw AttendanceException.badRequest("사용 시작일과 종료일을 넣어 주세요");
        }
        if (to.isBefore(from)) {
            throw AttendanceException.badRequest("종료일은 시작일과 같거나 뒤여야 해요");
        }
    }

    private static LocalDate date(String s) {
        try {
            return LocalDate.parse(s.strip());
        } catch (DateTimeParseException e) {
            throw AttendanceException.badRequest("날짜는 YYYY-MM-DD 로 넣어 주세요: " + s.strip());
        }
    }

    private static String memo(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if (s.strip().length() > 300) {
            throw AttendanceException.badRequest("메모는 300자 이내로 넣어 주세요");
        }
        return s.strip();
    }

    // ------------------------------------------------------------------ 원장 계산

    /** 발생분 하나와 거기 붙은 사용·조정·소멸. */
    static final class Balance {
        final EntryRow grant;
        LeaveDays adjusted = LeaveDays.ZERO;
        LeaveDays used = LeaveDays.ZERO;
        LeaveDays expiredDays = LeaveDays.ZERO;
        boolean expired;

        Balance(EntryRow grant) {
            this.grant = grant;
        }

        LeaveDays granted() {
            return new LeaveDays(grant.daysNum, grant.daysDen).plus(adjusted);
        }

        LeaveDays remaining() {
            return granted().minus(used);
        }

        /** 아직 쓸 수 있는 일수. 소멸된 발생분은 소멸 때 결재 중 신청 몫으로 남겨 둔 일수. */
        LeaveDays usable() {
            return expired ? remaining().minus(expiredDays) : remaining();
        }
    }

    /** 원장 행 → 발생분별 상태(발생 순). */
    static Map<Long, Balance> balances(List<EntryRow> entries) {
        Map<Long, Balance> out = new LinkedHashMap<>();
        for (EntryRow r : entries) {
            if ("GRANT".equals(r.entryType)) {
                out.put(r.entryId, new Balance(r));
            }
        }
        for (EntryRow r : entries) {
            Balance b = r.grantId == null ? null : out.get(r.grantId);
            if (b == null) {
                continue;
            }
            LeaveDays d = new LeaveDays(r.daysNum, r.daysDen);
            switch (r.entryType) {
                case "USE" -> b.used = b.used.plus(d);
                case "USE_CANCEL" -> b.used = b.used.minus(d); // V119(#357): 가져온 휴가를 되돌린 사용 취소
                case "ADJUST" -> b.adjusted = b.adjusted.plus(d);
                case "EXPIRE" -> {
                    b.expired = true;
                    b.expiredDays = b.expiredDays.plus(d);
                }
                default -> { /* GRANT */ }
            }
        }
        return out;
    }

    private EntryRow insertGrant(String enterCd, long empId, String code, String source, String key, Long ruleId,
            LocalDate entryDate, LeaveDays days, LocalDate validFrom, LocalDate validTo, String memo, String actor) {
        EntryRow x = entry(empId, code, "GRANT", source, null, entryDate, days, memo, actor);
        x.grantKey = key;
        x.ruleId = ruleId;
        x.validFrom = validFrom;
        x.validTo = validTo;
        mapper.insertEntry(enterCd, x);
        return x;
    }

    private EntryRow entry(long empId, String code, String type, String source, Long grantId, LocalDate date,
            LeaveDays days, String memo, String actor) {
        EntryRow x = new EntryRow();
        x.empId = empId;
        x.leaveTypeCode = code;
        x.entryType = type;
        x.source = source;
        x.grantId = grantId;
        x.entryDate = date;
        x.daysNum = days.numerator();
        x.daysDen = days.denominator();
        x.memo = memo;
        x.createdBy = actor;
        x.createdAt = now();
        return x;
    }

    private static EntryView view(EntryRow r) {
        return new EntryView(r.entryId == null ? 0 : r.entryId, r.leaveTypeCode, r.entryType, r.source, r.grantId,
                r.ruleId, r.requestId, r.entryDate, new LeaveDays(r.daysNum, r.daysDen).toString(), r.validFrom,
                r.validTo, r.memo, r.createdBy);
    }

    private LocalDate today() {
        return LocalDate.now(clock.withZone(PunchDtos.SEOUL));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock.withZone(PunchDtos.SEOUL));
    }
}
