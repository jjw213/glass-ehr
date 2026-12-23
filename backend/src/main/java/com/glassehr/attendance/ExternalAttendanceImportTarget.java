package com.glassehr.attendance;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.ImportColumn;
import com.glassehr.dataimport.ImportRow;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.employee.RequestActor;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 외부 근태 가져오기 1(#356): 기존 근태시스템에서 내려받은 일별 근무 데이터(사원 × 날짜 한 행)를 출퇴근 기록(source IMPORT)으로
 * 저장한다. 데이터 가져오기 공통(#206: 양식 → 미리보기 → 확정 → 묶음 되돌리기)을 쓴다.
 * <ul>
 *   <li>근무 시간 집계는 Glass HR 규칙 하나로 한다: 확정 뒤 가져온 사원·기간을 기존 재계산({@link DailySummaryBoardService#recalculateBulk})으로
 *       다시 계산한다(마감 월 제외). 외부 시스템이 계산한 분(대조용 열)은 att_import_row 에만 남긴다(가져오기 3 대조용).</li>
 *   <li>이 단계에서는 근무구분이 출근(WORK)·휴일근무(HOLIDAY_WORK)인 행만 저장한다. 휴가·결근·휴무 행과 휴가 칸이 있는 행은
 *       "가져오기 2 이후 지원" 오류로 확정을 막는다.</li>
 *   <li>같은 사원·날짜를 다시 가져오면 이전 가져오기 기록(IMPORT)만 지우고 새로 넣는다. 웹·휴대폰 기록은 지우지 않는다.</li>
 * </ul>
 */
@Component
public class ExternalAttendanceImportTarget implements ImportTarget<ExternalAttendanceImportTarget.Item> {

    static final String KEY = "EXTERNAL_ATTENDANCE";

    /**
     * 한 파일 최대 행 수. 사원 × 날짜 한 행이라 공통 1000행이면 상시근로자 30인 사업장 한 달 치(30명 × 31일 = 930행)도
     * 겨우 들어가므로 이 대상만 늘린다. 다시 계산 한 번에 고를 수 있는 사원 수(1000명)와 기간(93일) 안에서 1000명 × 10일,
     * 320명 × 31일 정도를 한 번에 올릴 수 있는 값이다. 파일을 나눠 올려도 같은 사원·날짜는 이전 가져오기 기록만 바뀐다.
     */
    static final int MAX_ROWS = 10_000;

    static final ImportColumn EXT_EMP_NO = new ImportColumn("외부사번", true,
            "근태시스템의 사번(매핑이 없으면 Glass HR 사번으로 찾아요)", "X0001", true);
    static final ImportColumn WORK_DATE = new ImportColumn("날짜", true, "근무일 YYYY-MM-DD", "2099-03-02", true);
    static final ImportColumn WORK_TYPE = new ImportColumn("근무구분", true,
            "출근·휴일근무(또는 매핑한 외부 코드). 휴가·결근·휴무는 가져오기 2 이후 지원", "출근", true);
    static final ImportColumn IN_TIME = new ImportColumn("출근시각", false, "HH:MM", "09:00", true);
    static final ImportColumn OUT_TIME = new ImportColumn("퇴근시각", false,
            "HH:MM. 자정을 넘기면 '익일 02:30' 또는 '26:30'", "18:00", true);
    static final ImportColumn LEAVE_TYPE = new ImportColumn("휴가종류", false, "가져오기 2 이후 지원", "", false);
    static final ImportColumn LEAVE_UNIT = new ImportColumn("휴가단위", false, "종일·오전반차·오후반차·시간", "", false);
    static final ImportColumn LEAVE_MINUTES = new ImportColumn("휴가시간(분)", false, "휴가단위가 시간일 때 분", "", false);
    static final ImportColumn CONTRACT_MIN = new ImportColumn("소정(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn BASIC_MIN = new ImportColumn("기본(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn OVERTIME_MIN = new ImportColumn("연장(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn NIGHT_MIN = new ImportColumn("야간(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn HOLIDAY_MIN = new ImportColumn("휴일(분)", false, "대조용(선택) 0~1440", "", false);
    private static final List<ImportColumn> COLUMNS = List.of(EXT_EMP_NO, WORK_DATE, WORK_TYPE, IN_TIME, OUT_TIME,
            LEAVE_TYPE, LEAVE_UNIT, LEAVE_MINUTES, CONTRACT_MIN, BASIC_MIN, OVERTIME_MIN, NIGHT_MIN, HOLIDAY_MIN);

    /** 매핑 없이도 알아보는 Glass HR 근무구분 이름. */
    static final Map<String, String> BUILTIN_WORK_TYPES = Map.of("출근", "WORK", "휴일근무", "HOLIDAY_WORK",
            "휴가", "LEAVE", "결근", "ABSENT", "휴무", "OFF");
    static final Set<String> STORED_WORK_TYPES = Set.of("WORK", "HOLIDAY_WORK");
    static final Set<String> LEAVE_UNITS = Set.of("종일", "오전반차", "오후반차", "시간");

    private static final Pattern TIME = Pattern.compile("^(익일\\s*|\\+1\\s*)?(\\d{1,2}):(\\d{2})$");
    private static final int MAX_MINUTES = 1440;

    static final int CONFLICT_USE_IMPORT = 0;
    static final int CONFLICT_DIRECT_FIRST = 1;
    static final int CONFLICT_ERROR = 2;

    private final ExternalAttendanceStore store;
    private final EmployeeRepository employees;
    private final WorkPeriodGuard periods;
    private final EnterSettingService settings;
    private final DailySummaryBoardService board;
    private final Clock clock;

    @Autowired
    public ExternalAttendanceImportTarget(ExternalAttendanceStore store, EmployeeRepository employees,
            WorkPeriodGuard periods, EnterSettingService settings, DailySummaryBoardService board) {
        this(store, employees, periods, settings, board, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    ExternalAttendanceImportTarget(ExternalAttendanceStore store, EmployeeRepository employees,
            WorkPeriodGuard periods, EnterSettingService settings, DailySummaryBoardService board, Clock clock) {
        this.store = store;
        this.employees = employees;
        this.periods = periods;
        this.settings = settings;
        this.board = board;
        this.clock = clock.withZone(ZoneId.of("Asia/Seoul"));
    }

    /** 검사를 통과한 한 행. out 은 없을 수 있다(퇴근 미기록). */
    public record Item(long empId, String empNo, LocalDate date, String workType, LocalDateTime in,
            LocalDateTime out, Integer contractMinutes, Integer basicMinutes, Integer overtimeMinutes,
            Integer nightMinutes, Integer holidayMinutes) {
    }

    @Override
    public String key() {
        return KEY;
    }

    @Override
    public String templateFileName() {
        return "external-attendance-template.csv";
    }

    @Override
    public List<ImportColumn> columns() {
        return COLUMNS;
    }

    @Override
    public int maxRows() {
        return MAX_ROWS;
    }

    @Override
    public Checker<Item> checker(String enterCd) {
        Map<String, Optional<Employee>> byExt = new HashMap<>();
        Map<String, String> workTypeMap = new HashMap<>();
        Map<String, String> leaveTypeMap = new HashMap<>();
        for (ExternalAttendanceStore.CodeMap m : store.codeMaps(enterCd)) {
            if (ExternalAttendanceMappingService.WORK_TYPE.equals(m.kind())) {
                workTypeMap.put(m.extValue(), m.targetValue());
            } else if (ExternalAttendanceMappingService.LEAVE_TYPE.equals(m.kind())) {
                leaveTypeMap.put(m.extValue(), m.targetValue());
            }
        }
        Map<YearMonth, Boolean> locked = new HashMap<>();
        Map<LocalDate, Integer> conflictPolicy = new HashMap<>();
        Set<String> seen = new HashSet<>();
        Set<Long> empIds = new HashSet<>();
        List<ImportRow> dated = new ArrayList<>();
        List<LocalDate> dates = new ArrayList<>();
        return new Checker<>() {
            @Override
            public Item check(ImportRow row) {
                String extNo = row.text(EXT_EMP_NO);
                LocalDate date = row.date(WORK_DATE);
                String workTypeText = row.text(WORK_TYPE);
                if (extNo == null) {
                    row.error("외부사번을 써 주세요");
                }
                if (date == null && row.text(WORK_DATE) == null) {
                    row.error("날짜를 써 주세요");
                }
                String workType = null;
                if (workTypeText == null) {
                    row.error("근무구분을 써 주세요");
                } else {
                    workType = workTypeMap.getOrDefault(workTypeText, BUILTIN_WORK_TYPES.get(workTypeText));
                    if (workType == null) {
                        row.error("매핑 없는 근무구분이에요: " + workTypeText + " (근무구분 매핑을 먼저 저장해 주세요)");
                    } else if (!STORED_WORK_TYPES.contains(workType)) {
                        row.error("근무구분 " + workTypeText + "(휴가·결근·휴무)은 가져오기 2 이후 지원해요");
                    }
                }
                checkLeave(enterCd, row, leaveTypeMap);
                Integer[] recon = {minutes(row, CONTRACT_MIN), minutes(row, BASIC_MIN), minutes(row, OVERTIME_MIN),
                    minutes(row, NIGHT_MIN), minutes(row, HOLIDAY_MIN)};

                LocalDateTime in = null;
                LocalDateTime out = null;
                if (date != null) {
                    in = time(row, IN_TIME, date, false);
                    out = time(row, OUT_TIME, date, true);
                    if (row.text(IN_TIME) == null && workType != null && STORED_WORK_TYPES.contains(workType)) {
                        row.error("출근시각을 써 주세요");
                    }
                    if (in != null && out != null && !out.isAfter(in)) {
                        row.error("퇴근시각이 출근시각보다 앞이에요(자정을 넘겼으면 '익일 02:30'처럼 써 주세요)");
                    }
                    if (in != null && out != null && ChronoUnit.MINUTES.between(in, out) > MAX_MINUTES) {
                        row.error("출근부터 퇴근까지 24시간을 넘을 수 없어요");
                    }
                }

                Employee e = extNo == null ? null : byExt.computeIfAbsent(extNo, no -> find(enterCd, no)).orElse(null);
                if (extNo != null && e == null) {
                    // 다른 법인 사번도 같은 메시지(존재 여부를 드러내지 않는다).
                    row.error("없는 사번이에요: " + extNo + " (사원 매핑을 확인해 주세요)");
                }
                if (e != null && date != null) {
                    if (!seen.add(e.getEmpId() + "|" + date)) {
                        row.error("같은 사원·날짜가 파일에 두 번 있어요");
                    }
                    if ((e.getHireDate() != null && date.isBefore(e.getHireDate()))
                            || (e.getRetireDate() != null && date.isAfter(e.getRetireDate()))) {
                        row.error("재직 기간 밖의 날짜예요");
                    }
                    if (closed(date) || (out != null && closed(out.toLocalDate()))) {
                        row.error(YearMonth.from(date) + " 근태가 마감되어 가져올 수 없어요");
                    } else {
                        // 다시 가져오면 같은 날의 기존 가져오기 기록(자정 넘긴 퇴근 포함)을 지우므로 그 달도 열려 있어야 한다.
                        store.importedMonths(enterCd, e.getEmpId(), date).stream()
                                .filter(m -> locked.computeIfAbsent(m,
                                        k -> periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, k)))
                                .findFirst()
                                .ifPresent(m -> row.error(m + " 근태가 마감되어 이 날의 기존 가져오기 기록을 바꿀 수 없어요"));
                    }
                    int policy = conflictPolicy.computeIfAbsent(date,
                            d -> settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT, d));
                    if (policy == CONFLICT_ERROR && store.hasDirectPunch(enterCd, e.getEmpId(), date)) {
                        row.error("이 날 직접 찍은 출퇴근 기록이 있어요(법인 설정: 오류로 막음)");
                    }
                }
                if (date != null) {
                    dated.add(row);
                    dates.add(date);
                }
                if (e != null && empIds.add(e.getEmpId()) && empIds.size() > DailySummaryBoardService.MAX_SELECTED) {
                    row.error("한 파일에는 사원 " + DailySummaryBoardService.MAX_SELECTED + "명까지 올릴 수 있어요");
                }
                return row.errors().isEmpty()
                        ? new Item(e.getEmpId(), e.getEmpNo(), date, workType, in, out, recon[0], recon[1],
                                recon[2], recon[3], recon[4])
                        : null;
            }

            private boolean closed(LocalDate d) {
                return locked.computeIfAbsent(YearMonth.from(d),
                        m -> periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m));
            }

            @Override
            public void finish() {
                // 다시 계산 한 번에 볼 수 있는 기간(93일) 안의 날짜만 받는다.
                LocalDate min = dates.stream().min(LocalDate::compareTo).orElse(null);
                for (int i = 0; i < dated.size(); i++) {
                    if (ChronoUnit.DAYS.between(min, dates.get(i)) + 1 > WorkHoursService.MAX_RANGE_DAYS) {
                        dated.get(i).error("한 파일에는 " + WorkHoursService.MAX_RANGE_DAYS
                                + "일 안의 날짜만 올릴 수 있어요(첫 날짜 " + min + ")");
                    }
                }
            }
        };
    }

    private Optional<Employee> find(String enterCd, String extNo) {
        Optional<Long> mapped = store.mappedEmp(enterCd, extNo);
        if (mapped.isPresent()) {
            return employees.findByEnterCdAndEmpId(enterCd, mapped.get());
        }
        return employees.findByEnterCdAndEmpNo(enterCd, extNo);
    }

    private void checkLeave(String enterCd, ImportRow row, Map<String, String> leaveTypeMap) {
        String leaveType = row.text(LEAVE_TYPE);
        String unit = row.text(LEAVE_UNIT);
        Integer leaveMinutes = minutes(row, LEAVE_MINUTES);
        if (unit != null && !LEAVE_UNITS.contains(unit)) {
            row.error("휴가단위는 종일·오전반차·오후반차·시간 중 하나로 써 주세요");
        }
        if ("시간".equals(unit) && leaveMinutes == null && row.text(LEAVE_MINUTES) == null) {
            row.error("휴가단위가 시간이면 휴가시간(분)을 써 주세요");
        }
        if (leaveType != null && !leaveTypeMap.containsKey(leaveType)
                && !store.commonCodeExists(enterCd, ExternalAttendanceMappingService.LEAVE_TYPE, leaveType)) {
            row.error("매핑 없는 휴가종류예요: " + leaveType + " (휴가종류 매핑을 먼저 저장해 주세요)");
        }
        if (leaveType != null || unit != null || leaveMinutes != null) {
            row.error("휴가 기록은 가져오기 2 이후 지원해요");
        }
    }

    private static Integer minutes(ImportRow row, ImportColumn c) {
        Integer v = row.integer(c);
        if (v != null && (v < 0 || v > MAX_MINUTES)) {
            row.error(c.label() + "은(는) 0~" + MAX_MINUTES + " 사이로 써 주세요");
            return null;
        }
        return v;
    }

    /** HH:MM. 퇴근시각만 자정 넘김('익일 HH:MM', '+1 HH:MM', 24:00~47:59)을 허용한다. */
    static LocalDateTime time(ImportRow row, ImportColumn c, LocalDate date, boolean allowNextDay) {
        String s = row.text(c);
        if (s == null) {
            return null;
        }
        Matcher m = TIME.matcher(s);
        if (m.matches()) {
            int h = Integer.parseInt(m.group(2));
            int min = Integer.parseInt(m.group(3));
            boolean marked = m.group(1) != null;
            if (min < 60 && (marked ? h < 24 : h < 48)) {
                boolean next = marked || h >= 24;
                if (!next || allowNextDay) {
                    return LocalDateTime.of(next ? date.plusDays(1) : date, LocalTime.of(h % 24, min));
                }
                row.error(c.label() + "에는 자정 넘김을 쓸 수 없어요");
                return null;
            }
        }
        row.error(c.label() + " 형식이 올바르지 않아요(HH:MM)");
        return null;
    }

    @Override
    public Applied apply(String enterCd, Item item, RequestActor actor) {
        // 마감 월·재직 기간·사번은 확정 트랜잭션 안에서 검사기가 다시 본다(DataImportService.confirm).
        LocalDateTime now = LocalDateTime.now(clock);
        String label = item.empNo() + " " + item.date();
        int policy = settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT, item.date());
        if (policy != CONFLICT_USE_IMPORT && store.hasDirectPunch(enterCd, item.empId(), item.date())) {
            if (policy == CONFLICT_ERROR) {
                throw new DataImportException(HttpStatus.CONFLICT, label + ": 이 날 직접 찍은 출퇴근 기록이 있어요");
            }
            // 직접 찍은 기록 우선: 가져온 행은 건너뛰고 이전 가져오기 기록도 지워, 집계가 직접 찍은 기록을 쓰게 한다
            // (가져온 기록이 남아 있으면 집계 조회(DailyWorkSummaryMapper notOverriddenByImport)가 직접 기록을 뺀다).
            store.deleteImported(enterCd, item.empId(), item.date());
            return new Applied(item.empId(), label + " 건너뜀(직접 찍은 기록 우선)", item.empId());
        }
        // 같은 사원·날짜를 다시 가져오면 이전 가져오기 기록만 바꾼다.
        store.deleteImported(enterCd, item.empId(), item.date());
        store.insertImported(enterCd, item.empId(), AttendancePunch.Type.IN, item.in(), item.date(),
                actor.actorId(), now);
        if (item.out() != null) {
            store.insertImported(enterCd, item.empId(), AttendancePunch.Type.OUT, item.out(), item.date(),
                    actor.actorId(), now);
        }
        // ref_id 는 사원 id. 묶음 되돌리기는 묶음 번호(import_batch_id)로 가져온 기록만 지운다.
        return new Applied(item.empId(), label, item.empId());
    }

    @Override
    public void afterConfirm(String enterCd, long batchId, List<Item> items, List<Integer> rowNos,
            RequestActor actor) {
        store.linkBatch(enterCd, batchId);
        List<ExternalAttendanceStore.ReconRow> rows = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            rows.add(new ExternalAttendanceStore.ReconRow(rowNos.get(i), it.empId(), it.date(), it.workType(),
                    it.contractMinutes(), it.basicMinutes(), it.overtimeMinutes(), it.nightMinutes(),
                    it.holidayMinutes()));
        }
        store.insertRows(enterCd, batchId, rows);
        recalculate(enterCd, items.stream().map(it -> new ExternalAttendanceStore.EmpDate(it.empId(), it.date()))
                .toList(), actor);
    }

    @Override
    public void undoBatch(String enterCd, long batchId, List<UndoItem> items, RequestActor actor) {
        List<ExternalAttendanceStore.EmpDate> dates = store.batchDates(enterCd, batchId);
        // 가져온 날짜·자정 넘긴 퇴근 날짜 중 하나라도 마감된 달이면 묶음 전체를 되돌리지 않는다.
        for (YearMonth m : store.batchMonths(enterCd, batchId)) {
            if (periods.isLocked(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, m)) {
                throw new DataImportException(HttpStatus.CONFLICT, m + " 근태가 마감되어 되돌릴 수 없어요");
            }
        }
        store.deleteBatch(enterCd, batchId);
        recalculate(enterCd, dates, actor);
    }

    @Override
    public void undo(String enterCd, long refId, String refLabel, RequestActor actor) {
        // 묶음 번호로 되돌린다({@link #undoBatch(String, long, List, RequestActor)}).
        throw new DataImportException(HttpStatus.CONFLICT, "외부 근태 가져오기는 묶음 단위로만 되돌릴 수 있어요");
    }

    /** 가져온(또는 되돌린) 사원·날짜의 근무 집계를 기존 재계산으로 다시 만든다. 마감 월은 재계산이 건너뛴다. */
    private void recalculate(String enterCd, List<ExternalAttendanceStore.EmpDate> dates, RequestActor actor) {
        if (dates.isEmpty()) {
            return;
        }
        Set<Long> empIds = new LinkedHashSet<>();
        LocalDate from = null;
        LocalDate to = null;
        for (ExternalAttendanceStore.EmpDate d : dates) {
            empIds.add(d.empId());
            from = from == null || d.date().isBefore(from) ? d.date() : from;
            to = to == null || d.date().isAfter(to) ? d.date() : to;
        }
        DailySummaryBoardService.BulkResult r = board.recalculateBulk(enterCd, List.copyOf(empIds), from, to,
                actor.actorId());
        if (r.failed() > 0) {
            String who = r.failures().isEmpty() ? "" : " — " + r.failures().get(0).empNo() + ": "
                    + r.failures().get(0).reason();
            throw new DataImportException(HttpStatus.CONFLICT,
                    "근무 집계를 다시 계산하지 못했어요(" + r.failed() + "명)" + who);
        }
    }
}
