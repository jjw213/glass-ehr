package com.glassehr.attendance;

import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeCsv;
import com.glassehr.employee.EmployeeRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 외부 근태 가져오기 3 (#358): 근무 집계 대조표.
 *
 * <p>가져오기 묶음의 대조용 값(att_import_row: 외부 시스템이 계산한 소정·기본·연장·야간·휴일 분)과 지금 저장된 Glass HR
 * 일별 집계(attendance_daily_summary, 담당자 수정 값이 있으면 그 값 — 근무 집계 화면과 같은 유효 값 #315)를 비교한다.
 * 대조표는 저장하지 않고 볼 때마다 계산한다(집계를 다시 계산하면 바로 반영).
 *
 * <p>항목 대응: 소정 = contract, 기본 = regular, 연장 = extra(소정 초과 법정 내) + overtime, 야간 = night,
 * 휴일 = holiday + holiday_excess(근무 집계 화면의 휴일 합계와 같다). 외부 값이 빈 칸인 항목은 비교하지 않는다.
 * 같은 묶음에 같은 사원·날짜 행이 여러 개면 항목별로 더한다.
 *
 * <p>원인은 추정이다(정답이 아니라 확인할 곳을 알려 주는 안내). 앞에서부터 처음 맞는 것 하나를 붙인다.
 */
@Service
public class ExternalAttendanceReconService {

    /** 대조 항목. */
    public enum Item {
        CONTRACT("소정"), BASIC("기본"), OVERTIME("연장"), NIGHT("야간"), HOLIDAY("휴일");

        private final String label;

        Item(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 추정 원인. */
    public enum Cause {
        NO_SUMMARY("Glass HR 집계가 없어요(다시 계산해 보세요)"),
        SUPERSEDED("나중 묶음이 같은 날을 다시 가져왔어요"),
        HOLIDAY_KIND("휴일 여부가 달라요(휴일 달력·근무유형)"),
        OVERTIME_NOT_APPROVED("연장 미승인"),
        ROUNDING("인정 단위·올림/내림 차이(근무정책)"),
        BREAK("휴게 시간 차이"),
        WEEK_BOUNDARY("주 경계(1주 연장) 차이"),
        UNKNOWN("확인 필요");

        private final String label;

        Cause(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** 다른 칸 하나. diffMinutes = 외부 - Glass HR. glassMinutes 가 null 이면 그날 집계가 없다. */
    public record Diff(long empId, String empNo, String name, LocalDate date, Item item, String itemLabel,
            int externalMinutes, Integer glassMinutes, int diffMinutes, Cause cause, String causeLabel) {
    }

    /** 사원별 항목 합계(외부 값이 있는 날만 더한다). */
    public record ItemSum(Item item, String itemLabel, int externalMinutes, int glassMinutes, int diffMinutes) {
    }

    /** 사원별 합계 차이. diffDays = 다른 칸이 있는 날 수, items = 합계가 다른 항목만. */
    public record EmpTotal(long empId, String empNo, String name, int diffDays, List<ItemSum> items) {
    }

    /** comparedDays = 비교한 사원·날짜 수. */
    public record Recon(long batchId, int comparedDays, List<Diff> diffs, List<EmpTotal> totals) {
    }

    public record Export(String fileName, String csv, List<Long> empIds) {
    }

    /** 같은 사원·날짜의 외부 값(항목별 합, 빈 칸이면 null). holidayWork = 외부가 휴일근무·휴무로 본 날. */
    /** holidayWork = 근무구분 HOLIDAY_WORK(휴일근무), offDay = 근무구분 OFF(휴무). */
    record External(long empId, LocalDate date, boolean holidayWork, boolean offDay, Map<Item, Integer> values) {
    }

    /** 원인 추정에 쓰는 Glass HR 쪽 사실. unitMinutes = 근무정책 인정 단위(분). */
    record Glass(DailyWorkSummaryRow row, int unitMinutes, Long laterBatchId) {
    }

    private final ExternalAttendanceStore store;
    private final DailyWorkSummaryMapper summaries;
    private final WorkSummaryOverrideService overrides;
    private final WorkPolicyService policies;
    private final EmployeeRepository employees;

    public ExternalAttendanceReconService(ExternalAttendanceStore store, DailyWorkSummaryMapper summaries,
            WorkSummaryOverrideService overrides, WorkPolicyService policies, EmployeeRepository employees) {
        this.store = store;
        this.summaries = summaries;
        this.overrides = overrides;
        this.policies = policies;
        this.employees = employees;
    }

    @Transactional(readOnly = true)
    public Recon recon(String enterCd, long batchId) {
        String status = store.batchStatus(enterCd, batchId)
                .orElseThrow(() -> AttendanceException.notFound("가져오기 묶음이 없어요: " + batchId));
        if (!"APPLIED".equals(status)) {
            throw AttendanceException.conflict("되돌린 묶음은 대조할 수 없어요: " + batchId);
        }
        List<External> externals = merge(store.reconRows(enterCd, batchId));
        if (externals.isEmpty()) {
            return new Recon(batchId, 0, List.of(), List.of());
        }
        LocalDate from = externals.stream().map(External::date).min(Comparator.naturalOrder()).orElseThrow();
        LocalDate to = externals.stream().map(External::date).max(Comparator.naturalOrder()).orElseThrow();
        List<Long> empIds = externals.stream().map(External::empId).distinct().toList();
        List<DailyWorkSummaryRow> calc = summaries.findRangeForEmps(enterCd, empIds, from, to);
        Map<WorkSummaryOverrideService.Key, Map<WorkSummaryOverrideItem, WorkSummaryOverrideStore.Entry>> active =
                overrides.active(enterCd, calc);
        WorkPolicyService.Resolved resolved = policies.resolved(enterCd);
        Map<ExternalAttendanceStore.EmpDate, Long> later = store.laterBatches(enterCd, batchId);
        Map<ExternalAttendanceStore.EmpDate, DailyWorkSummaryRow> byDay = new HashMap<>();
        for (DailyWorkSummaryRow c : calc) {
            Map<WorkSummaryOverrideItem, WorkSummaryOverrideStore.Entry> m =
                    active.get(new WorkSummaryOverrideService.Key(c.empId(), c.workDate()));
            byDay.put(new ExternalAttendanceStore.EmpDate(c.empId(), c.workDate()),
                    m == null ? c : WorkSummaryOverrideService.apply(c, m));
        }
        Map<Long, Employee> emps = new HashMap<>();
        for (Employee e : employees.findByEnterCdAndEmpIdIn(enterCd, empIds)) {
            emps.put(e.getEmpId(), e);
        }
        List<Diff> diffs = new ArrayList<>();
        Map<Long, Map<Item, int[]>> sums = new LinkedHashMap<>();
        Map<Long, Set<LocalDate>> diffDays = new HashMap<>();
        for (External x : externals) {
            ExternalAttendanceStore.EmpDate key = new ExternalAttendanceStore.EmpDate(x.empId(), x.date());
            DailyWorkSummaryRow row = byDay.get(key);
            int unit = row == null ? 1 : resolved.forPattern(row.patternId()).unitMinutes();
            Glass g = new Glass(row, unit, later.get(key));
            Employee e = emps.get(x.empId());
            String empNo = e == null ? "" : e.getEmpNo();
            String name = e == null ? "" : e.getName();
            Map<Item, int[]> empSum = sums.computeIfAbsent(x.empId(), k -> new LinkedHashMap<>());
            for (Item item : Item.values()) {
                Integer ext = x.values().get(item);
                if (ext == null) {
                    continue;
                }
                Integer glass = glassValue(row, item);
                int[] s = empSum.computeIfAbsent(item, k -> new int[2]);
                s[0] += ext;
                s[1] += glass == null ? 0 : glass;
                if (glass != null && glass.intValue() == ext.intValue()) {
                    continue;
                }
                Cause cause = cause(x, g, item);
                diffs.add(new Diff(x.empId(), empNo, name, x.date(), item, item.label(), ext, glass,
                        ext - (glass == null ? 0 : glass), cause, cause.label()));
                diffDays.computeIfAbsent(x.empId(), k -> new java.util.HashSet<>()).add(x.date());
            }
        }
        diffs.sort(Comparator.comparing(Diff::empNo).thenComparing(Diff::date).thenComparing(Diff::item));
        List<EmpTotal> totals = new ArrayList<>();
        for (Map.Entry<Long, Map<Item, int[]>> en : sums.entrySet()) {
            Set<LocalDate> days = diffDays.get(en.getKey());
            if (days == null) {
                continue;
            }
            List<ItemSum> items = new ArrayList<>();
            for (Map.Entry<Item, int[]> s : en.getValue().entrySet()) {
                int[] v = s.getValue();
                if (v[0] != v[1]) {
                    items.add(new ItemSum(s.getKey(), s.getKey().label(), v[0], v[1], v[0] - v[1]));
                }
            }
            Employee e = emps.get(en.getKey());
            totals.add(new EmpTotal(en.getKey(), e == null ? "" : e.getEmpNo(), e == null ? "" : e.getName(),
                    days.size(), items));
        }
        totals.sort(Comparator.comparing(EmpTotal::empNo));
        return new Recon(batchId, externals.size(), diffs, totals);
    }

    /** 대조표 CSV(다른 칸만). 사원별 합계는 화면에서 본다. */
    @Transactional(readOnly = true)
    public Export export(String enterCd, long batchId) {
        Recon r = recon(enterCd, batchId);
        StringBuilder sb = new StringBuilder("﻿");
        line(sb, List.of("사번", "이름", "날짜", "항목", "외부(분)", "Glass HR(분)", "차이(분)", "추정 원인"));
        for (Diff d : r.diffs()) {
            line(sb, Arrays.asList(d.empNo(), d.name(), d.date().toString(), d.itemLabel(),
                    String.valueOf(d.externalMinutes()), d.glassMinutes() == null ? "" : String.valueOf(d.glassMinutes()),
                    String.valueOf(d.diffMinutes()), d.causeLabel()));
        }
        List<Long> empIds = r.diffs().stream().map(Diff::empId).distinct().toList();
        return new Export("external-attendance-recon-" + batchId + ".csv", sb.toString(), empIds);
    }

    private static void line(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(EmployeeCsv.cell(cells.get(i)));
        }
        sb.append("\r\n");
    }

    // ---------------------------------------------------------------- 계산(테스트 대상)

    /** 같은 사원·날짜 행을 합친다(날짜·사원 순서는 처음 나온 순서). */
    static List<External> merge(List<ExternalAttendanceStore.ReconRow> rows) {
        Map<ExternalAttendanceStore.EmpDate, External> out = new LinkedHashMap<>();
        for (ExternalAttendanceStore.ReconRow r : rows) {
            ExternalAttendanceStore.EmpDate key = new ExternalAttendanceStore.EmpDate(r.empId(), r.workDate());
            External prev = out.get(key);
            Map<Item, Integer> values = prev == null ? new TreeMap<>() : prev.values();
            add(values, Item.CONTRACT, r.contractMinutes());
            add(values, Item.BASIC, r.basicMinutes());
            add(values, Item.OVERTIME, r.overtimeMinutes());
            add(values, Item.NIGHT, r.nightMinutes());
            add(values, Item.HOLIDAY, r.holidayMinutes());
            boolean holidayWork = (prev != null && prev.holidayWork()) || "HOLIDAY_WORK".equals(r.workType());
            boolean offDay = (prev != null && prev.offDay()) || "OFF".equals(r.workType());
            out.put(key, new External(r.empId(), r.workDate(), holidayWork, offDay, values));
        }
        return new ArrayList<>(out.values());
    }

    private static void add(Map<Item, Integer> values, Item item, Integer v) {
        if (v != null) {
            values.merge(item, v, Integer::sum);
        }
    }

    /** Glass HR 쪽 항목 값(유효 값). 집계가 없으면 null. */
    static Integer glassValue(DailyWorkSummaryRow r, Item item) {
        if (r == null) {
            return null;
        }
        return switch (item) {
            case CONTRACT -> n(r.contractMinutes());
            case BASIC -> n(r.regularMinutes());
            case OVERTIME -> n(r.extraMinutes()) + n(r.overtimeMinutes());
            case NIGHT -> n(r.nightMinutes());
            case HOLIDAY -> n(r.holidayMinutes()) + n(r.holidayExcessMinutes());
        };
    }

    /**
     * 다른 칸의 추정 원인. 앞에서부터 처음 맞는 것 하나.
     * <ol>
     *   <li>집계 없음 → 나중 묶음이 같은 날을 덮어씀</li>
     *   <li>휴일 여부(야간 제외): 외부 휴일근무(또는 휴일 분이 있음)와 Glass HR day_kind=HOLIDAY 가 다르거나,
     *       외부가 휴무(OFF)로 본 날이 Glass HR 휴무일(OFFDAY)이 아님. Glass HR 휴무일(OFFDAY)은 휴일이 아니어서
     *       그날 근로는 평일 근로로 집계된다(WorkHoursCalculator.DayKind) — 외부 WORK 와 같은 분류로 본다.</li>
     *   <li>연장 미승인: 외부 연장·휴일 분이 더 많고 Glass HR 집계에 연장 미승인(OVERTIME_NOT_APPROVED) 표시</li>
     *   <li>인정 단위: 근무정책 인정 단위가 1분보다 크고 차이가 그 단위보다 작음</li>
     *   <li>휴게: 기본·연장·휴일 합(근로시간)이 다르고 그 차이가 Glass HR 휴게 분 이내</li>
     *   <li>주 경계: 근로시간 합은 같은데 기본·연장으로 나뉜 몫만 다름(1주 40시간 초과분이 연장이 되는 날)</li>
     * </ol>
     */
    static Cause cause(External x, Glass g, Item item) {
        DailyWorkSummaryRow r = g.row();
        if (r == null) {
            return Cause.NO_SUMMARY;
        }
        if (g.laterBatchId() != null) {
            return Cause.SUPERSEDED;
        }
        boolean extHoliday = x.holidayWork() || n(x.values().get(Item.HOLIDAY)) > 0;
        boolean glassHoliday = "HOLIDAY".equals(r.dayKind());
        boolean offDayMismatch = x.offDay() && !extHoliday && !"OFFDAY".equals(r.dayKind());
        if (item != Item.NIGHT && (extHoliday != glassHoliday || offDayMismatch)) {
            return Cause.HOLIDAY_KIND;
        }
        int ext = n(x.values().get(item));
        int glass = n(glassValue(r, item));
        if ((item == Item.OVERTIME || item == Item.HOLIDAY) && ext > glass
                && hasIssue(r.issues(), WorkHoursService.ISSUE_OVERTIME_NOT_APPROVED)) {
            return Cause.OVERTIME_NOT_APPROVED;
        }
        if (item != Item.CONTRACT && g.unitMinutes() > 1 && Math.abs(ext - glass) < g.unitMinutes()) {
            return Cause.ROUNDING;
        }
        if (item == Item.BASIC || item == Item.OVERTIME || item == Item.HOLIDAY) {
            Integer extWorked = worked(x);
            if (extWorked != null) {
                int glassWorked = glassValue(r, Item.BASIC) + glassValue(r, Item.OVERTIME) + glassValue(r, Item.HOLIDAY);
                int workedDiff = extWorked - glassWorked;
                if (workedDiff != 0 && n(r.breakMinutes()) > 0 && Math.abs(workedDiff) <= n(r.breakMinutes())) {
                    return Cause.BREAK;
                }
                if (workedDiff == 0 && item != Item.HOLIDAY) {
                    return Cause.WEEK_BOUNDARY;
                }
            }
        }
        return Cause.UNKNOWN;
    }

    /** 외부 근로시간 합(기본 + 연장 + 휴일). 기본·연장이 모두 빈 칸이면 판단하지 않는다. */
    private static Integer worked(External x) {
        Integer basic = x.values().get(Item.BASIC);
        Integer overtime = x.values().get(Item.OVERTIME);
        if (basic == null || overtime == null) {
            return null;
        }
        return basic + overtime + n(x.values().get(Item.HOLIDAY));
    }

    private static boolean hasIssue(String issues, String code) {
        return issues != null && Arrays.asList(issues.split(",")).contains(code);
    }

    private static int n(Integer v) {
        return v == null ? 0 : v;
    }
}
