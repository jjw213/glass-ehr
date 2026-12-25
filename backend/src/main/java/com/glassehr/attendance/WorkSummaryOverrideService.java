package com.glassehr.attendance;

import com.glassehr.attendance.WorkSummaryOverrideStore.Entry;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 근무 집계 담당자 수정(#315, 저장소 주인 결정 2026-12-11). 계산값(attendance_daily_summary)은 그대로 두고 수정 기록
 * (work_summary_override)을 따로 쌓는다. 조회·월 마감 확정본·급여 입력 원장 적재는 {@link #effective}로
 * "수정 값이 있으면 그 값, 없으면 계산값"을 쓴다. 다시 계산은 집계 테이블만 바꾸므로 수정 값은 남고, 계산값이 수정 당시와
 * 달라졌으면 {@link Cell#calcChanged()}로 알린다. 마감된 근태 월은 직접 고칠 수 없다(마감 후 수정 요청 #219).
 * 법령 수치 계산 없음 — 시간 분류를 담당자가 확인해 바꾸는 기록이다.
 */
@Service
public class WorkSummaryOverrideService {

    public static final String MANUAL = "MANUAL";
    public static final String EXCEL = "EXCEL";
    /** 하루 한 항목에 넣을 수 있는 최대 분(24시간). 입력 실수 방지용 운영 값이며 법정 수치가 아니다. */
    static final int MAX_MINUTES = 1440;
    static final int MAX_REASON = 500;

    private final WorkSummaryOverrideStore store;
    private final DailyWorkSummaryMapper summaries;
    private final EmployeeRepository employees;
    private final WorkPeriodGuard periods;

    public WorkSummaryOverrideService(WorkSummaryOverrideStore store, DailyWorkSummaryMapper summaries,
            EmployeeRepository employees, WorkPeriodGuard periods) {
        this.store = store;
        this.summaries = summaries;
        this.employees = employees;
        this.periods = periods;
    }

    /**
     * 한 칸. valueMinutes 가 null 이면 수정 없음(계산값 그대로). calcChanged = 수정한 뒤 다시 계산해 계산값이 수정 당시
     * 계산값과 달라졌다.
     */
    public record Cell(WorkSummaryOverrideItem item, int calcMinutes, Integer valueMinutes, String reason,
            String source, String by, LocalDateTime at, boolean calcChanged) {
        public int effectiveMinutes() {
            return valueMinutes == null ? calcMinutes : valueMinutes;
        }
    }

    /** 사원·날짜 키. */
    record Key(long empId, LocalDate date) {
    }

    // ---------------------------------------------------------------- 유효 값

    /** 사원·날짜별 유효한 수정 기록. */
    Map<Key, Map<WorkSummaryOverrideItem, Entry>> active(String enterCd, List<DailyWorkSummaryRow> rows) {
        Map<Key, Map<WorkSummaryOverrideItem, Entry>> out = new HashMap<>();
        if (rows.isEmpty()) {
            return out;
        }
        Set<Long> empIds = new LinkedHashSet<>();
        LocalDate from = null;
        LocalDate to = null;
        for (DailyWorkSummaryRow r : rows) {
            empIds.add(r.empId());
            from = from == null || r.workDate().isBefore(from) ? r.workDate() : from;
            to = to == null || r.workDate().isAfter(to) ? r.workDate() : to;
        }
        for (Entry e : store.active(enterCd, empIds, from, to)) {
            out.computeIfAbsent(new Key(e.empId(), e.workDate()), k -> new EnumMap<>(WorkSummaryOverrideItem.class))
                    .put(e.item(), e);
        }
        return out;
    }

    /** 유효한(취소되지 않은) 담당자 수정이 하나라도 있는 사원·날짜. */
    Set<Key> overriddenDays(String enterCd, Collection<Long> empIds, LocalDate from, LocalDate to) {
        Set<Key> out = new HashSet<>();
        if (empIds.isEmpty()) {
            return out;
        }
        for (Entry e : store.active(enterCd, empIds, from, to)) {
            out.add(new Key(e.empId(), e.workDate()));
        }
        return out;
    }

    /** 계산값 행들에 수정 값을 입힌 유효 값 행들(같은 순서). 수정이 없는 행은 그대로. */
    public List<DailyWorkSummaryRow> effective(String enterCd, List<DailyWorkSummaryRow> rows) {
        Map<Key, Map<WorkSummaryOverrideItem, Entry>> active = active(enterCd, rows);
        if (active.isEmpty()) {
            return rows;
        }
        List<DailyWorkSummaryRow> out = new ArrayList<>(rows.size());
        for (DailyWorkSummaryRow r : rows) {
            Map<WorkSummaryOverrideItem, Entry> m = active.get(new Key(r.empId(), r.workDate()));
            out.add(m == null ? r : apply(r, m));
        }
        return out;
    }

    /** 한 행의 칸들(항목 순서). */
    static List<Cell> cells(DailyWorkSummaryRow r, Map<WorkSummaryOverrideItem, Entry> active) {
        List<Cell> out = new ArrayList<>();
        for (WorkSummaryOverrideItem item : WorkSummaryOverrideItem.values()) {
            int calc = item.calcOf(r);
            Entry e = active == null ? null : active.get(item);
            out.add(e == null ? new Cell(item, calc, null, null, null, null, null, false)
                    : new Cell(item, calc, e.valueMinutes(), e.reason(), e.source(), e.createdBy(), e.createdAt(),
                            e.calcMinutes() == null || e.calcMinutes() != calc));
        }
        return out;
    }

    static DailyWorkSummaryRow apply(DailyWorkSummaryRow r, Map<WorkSummaryOverrideItem, Entry> m) {
        int worked = pick(r, m, WorkSummaryOverrideItem.WORKED);
        int regular = pick(r, m, WorkSummaryOverrideItem.REGULAR);
        int extra = pick(r, m, WorkSummaryOverrideItem.EXTRA);
        int overtime = pick(r, m, WorkSummaryOverrideItem.OVERTIME);
        int night = pick(r, m, WorkSummaryOverrideItem.NIGHT);
        int holiday = pick(r, m, WorkSummaryOverrideItem.HOLIDAY);
        int holidayExcess = pick(r, m, WorkSummaryOverrideItem.HOLIDAY_EXCESS);
        boolean classified = m.containsKey(WorkSummaryOverrideItem.REGULAR)
                || m.containsKey(WorkSummaryOverrideItem.EXTRA) || m.containsKey(WorkSummaryOverrideItem.OVERTIME)
                || m.containsKey(WorkSummaryOverrideItem.HOLIDAY)
                || m.containsKey(WorkSummaryOverrideItem.HOLIDAY_EXCESS);
        // 인정 근로시간은 시간 분류의 합(V048). 분류를 고쳤으면 고친 분류로 다시 더한다.
        Integer recognized = classified ? regular + extra + overtime + holiday + holidayExcess
                : r.recognizedMinutes();
        return new DailyWorkSummaryRow(r.empId(), r.workDate(), r.dayKind(), r.patternId(), r.contractMinutes(),
                r.leaveKind(), r.leaveMinutes(), r.workStart(), r.workEnd(), r.breakMinutes(), worked, recognized,
                regular, extra, overtime, night, holiday, holidayExcess, r.overtimeRate(), r.nightRate(),
                r.holidayRate(), r.holidayExcessRate(), r.issues(), r.calculatedBy(), r.calculatedAt(),
                r.recordMode());
    }

    private static int pick(DailyWorkSummaryRow r, Map<WorkSummaryOverrideItem, Entry> m,
            WorkSummaryOverrideItem item) {
        Entry e = m.get(item);
        return e == null ? item.calcOf(r) : e.valueMinutes();
    }

    // ---------------------------------------------------------------- 수정·취소

    /** 수정 값 저장. 법인 밖 사원 404, 마감 월 409, 집계가 없는 날·값·사유 오류 400. */
    @Transactional
    public Cell set(String enterCd, long empId, LocalDate date, WorkSummaryOverrideItem item, Integer minutes,
            String reason, String source, String actor) {
        DailyWorkSummaryRow row = check(enterCd, empId, date, item, reason);
        if (minutes == null || minutes < 0 || minutes > MAX_MINUTES) {
            throw AttendanceException.badRequest("값은 0~" + MAX_MINUTES + "분 사이 정수로 써 주세요");
        }
        int calc = item.calcOf(row);
        String r = reason.strip();
        store.insert(enterCd, empId, date, item, minutes, calc, false, r, source, actor);
        return new Cell(item, calc, minutes, r, source, actor, LocalDateTime.now(), false);
    }

    /** 수정 취소(계산값으로 되돌림). 사유 필수, 지금 수정 값이 없으면 409. */
    @Transactional
    public Cell cancel(String enterCd, long empId, LocalDate date, WorkSummaryOverrideItem item, String reason,
            String actor) {
        DailyWorkSummaryRow row = check(enterCd, empId, date, item, reason);
        boolean has = store.active(enterCd, List.of(empId), date, date).stream().anyMatch(e -> e.item() == item);
        if (!has) {
            throw AttendanceException.conflict("이 칸에는 되돌릴 수정 값이 없어요");
        }
        int calc = item.calcOf(row);
        store.insert(enterCd, empId, date, item, null, calc, true, reason.strip(), MANUAL, actor);
        return new Cell(item, calc, null, null, null, null, null, false);
    }

    /** 한 사원·근무일의 수정·취소 이력(최근 것부터). 법인 밖 사원 404. */
    @Transactional(readOnly = true)
    public List<Entry> history(String enterCd, long empId, LocalDate date) {
        requireEmployee(enterCd, empId);
        return store.history(enterCd, empId, date);
    }

    /** 엑셀 가져오기 미리보기용 검사(저장·잠금 없음). 문제가 없으면 null, 있으면 화면 메시지. */
    @Transactional(readOnly = true)
    public String precheck(String enterCd, long empId, LocalDate date) {
        if (periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(date))) {
            return YearMonth.from(date) + " 근태 월이 마감되어 고칠 수 없어요. 마감 후 수정 요청을 내 주세요";
        }
        if (summaries.findRange(enterCd, empId, date, date).isEmpty()) {
            return "그날 근무 집계가 없어요. 먼저 다시 계산해 주세요";
        }
        return null;
    }

    private DailyWorkSummaryRow check(String enterCd, long empId, LocalDate date, WorkSummaryOverrideItem item,
            String reason) {
        if (date == null || item == null) {
            throw AttendanceException.badRequest("근무일과 항목을 보내 주세요");
        }
        if (reason == null || reason.isBlank()) {
            throw AttendanceException.badRequest("사유를 써 주세요");
        }
        if (reason.strip().length() > MAX_REASON) {
            throw AttendanceException.badRequest("사유는 " + MAX_REASON + "자까지 쓸 수 있어요");
        }
        requireEmployee(enterCd, empId);
        // 마감된 근태 월은 409(쓰기 트랜잭션 동안 단계 행을 잠가 마감과 엇갈리지 않게 한다).
        periods.requireOpen(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, YearMonth.from(date));
        List<DailyWorkSummaryRow> rows = summaries.findRange(enterCd, empId, date, date);
        if (rows.isEmpty()) {
            throw AttendanceException.badRequest("그날 근무 집계가 없어요. 먼저 다시 계산해 주세요");
        }
        return rows.get(0);
    }

    private void requireEmployee(String enterCd, long empId) {
        if (employees.findByEnterCdAndEmpId(enterCd, empId).isEmpty()) {
            // 다른 법인 사원은 존재 여부를 드러내지 않고 404(#125·#126).
            throw AttendanceException.notFound("사원이 없어요: " + empId);
        }
    }
}
