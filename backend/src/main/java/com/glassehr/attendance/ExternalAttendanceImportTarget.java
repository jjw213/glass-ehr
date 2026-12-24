package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.code.WorkRecognition;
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
 * 외부 근태 가져오기(#356·#357): 기존 근태시스템에서 내려받은 일별 근무 데이터(사원 × 날짜 한 행)를 Glass HR 기록으로
 * 저장한다. 데이터 가져오기 공통(#206: 양식 → 미리보기 → 확정 → 묶음 되돌리기)을 쓴다.
 * <ul>
 *   <li>근무 시간 집계는 Glass HR 규칙 하나로 한다: 확정 뒤 가져온 사원·기간을 기존 재계산({@link DailySummaryBoardService#recalculateBulk})으로
 *       다시 계산한다(마감 월 제외). 외부 시스템이 계산한 분(대조용 열)은 att_import_row 에만 남긴다(가져오기 3 대조용).</li>
 *   <li>근무구분별 기록(#357): 출근·휴일근무 = 출퇴근 기록(source IMPORT), 간주 = 그 날을 근무일정대로 인정(att_import_day,
 *       출퇴근 시각은 쓰지 않는다), 휴가 = 승인된 가져온 휴가(결재 없음, 잔여 차감은 법인 설정), 결근 = 승인된 근태 예외 신청(ABSENT),
 *       휴무 = 기록 없음. 근태구분 열 = 근태 구분 사용 기록(attendance_type_use), 휴게 열 = 그 날 휴게(없으면 근무유형 휴게),
 *       연장승인 열 = 승인된 연장·휴일근로 신청(법인 설정).</li>
 *   <li>같은 사원·날짜를 다시 가져오면 이전 가져오기 기록만 지우거나 취소하고 새로 넣는다. 직접 찍은 기록·직접 신청한 건은 그대로 둔다.</li>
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
            "출근·휴일근무·간주·휴가·결근·휴무(또는 매핑한 외부 코드)", "출근", true);
    static final ImportColumn IN_TIME = new ImportColumn("출근시각", false, "HH:MM. 간주 날은 써도 실적에 쓰지 않아요", "09:00",
            true);
    static final ImportColumn OUT_TIME = new ImportColumn("퇴근시각", false,
            "HH:MM. 자정을 넘기면 '익일 02:30' 또는 '26:30'", "18:00", true);
    static final ImportColumn LEAVE_TYPE = new ImportColumn("휴가종류", false,
            "휴가종류(또는 매핑한 외부 코드). 반차·시간 휴가는 근무구분 출근·간주와 함께 써요", "", true);
    static final ImportColumn LEAVE_UNIT = new ImportColumn("휴가단위", false, "종일·오전반차·오후반차·시간", "", true);
    static final ImportColumn LEAVE_MINUTES = new ImportColumn("휴가시간(분)", false, "휴가단위가 시간일 때 분", "", false);
    static final ImportColumn CONTRACT_MIN = new ImportColumn("소정(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn BASIC_MIN = new ImportColumn("기본(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn OVERTIME_MIN = new ImportColumn("연장(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn NIGHT_MIN = new ImportColumn("야간(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn HOLIDAY_MIN = new ImportColumn("휴일(분)", false, "대조용(선택) 0~1440", "", false);
    static final ImportColumn BREAK_START = new ImportColumn("휴게시작", false,
            "HH:MM(선택). 비우면 근무유형 휴게를 써요", "", false);
    static final ImportColumn BREAK_END = new ImportColumn("휴게끝", false, "HH:MM(선택). 자정을 넘기면 '익일 00:30'", "",
            false);
    static final ImportColumn OT_APPROVED = new ImportColumn("연장승인", false,
            "Y면 승인된 연장·휴일근로 신청으로 함께 등록(법인 설정)", "", true);
    static final ImportColumn ATT_TYPE = new ImportColumn("근태구분", false,
            "출장·외근·재택·교육 등 근태 구분 코드(또는 매핑한 외부 코드)", "", true);
    static final ImportColumn ATT_UNIT = new ImportColumn("근태단위", false, "종일·오전반일·오후반일·시간(비우면 종일)", "",
            false);
    static final ImportColumn ATT_MINUTES = new ImportColumn("근태시간(분)", false, "근태단위가 시간일 때 분", "", false);
    // 가져오기 1 양식에 #357 열을 뒤에 붙인다(예전 파일도 그대로 올릴 수 있다).
    private static final List<ImportColumn> COLUMNS = List.of(EXT_EMP_NO, WORK_DATE, WORK_TYPE, IN_TIME, OUT_TIME,
            LEAVE_TYPE, LEAVE_UNIT, LEAVE_MINUTES, CONTRACT_MIN, BASIC_MIN, OVERTIME_MIN, NIGHT_MIN, HOLIDAY_MIN,
            BREAK_START, BREAK_END, OT_APPROVED, ATT_TYPE, ATT_UNIT, ATT_MINUTES);

    static final String WORK = "WORK";
    static final String HOLIDAY_WORK = "HOLIDAY_WORK";
    static final String DEEMED = "DEEMED";
    static final String LEAVE = "LEAVE";
    static final String ABSENT = "ABSENT";
    static final String OFF = "OFF";

    /** 매핑 없이도 알아보는 Glass HR 근무구분 이름. */
    static final Map<String, String> BUILTIN_WORK_TYPES = Map.of("출근", WORK, "휴일근무", HOLIDAY_WORK, "간주", DEEMED,
            "휴가", LEAVE, "결근", ABSENT, "휴무", OFF);
    /** 출퇴근 시각이 꼭 있어야 하는 근무구분. */
    static final Set<String> PUNCH_WORK_TYPES = Set.of(WORK, HOLIDAY_WORK);
    static final Map<String, LeaveRequest.Unit> LEAVE_UNITS = Map.of("종일", LeaveRequest.Unit.DAY,
            "오전반차", LeaveRequest.Unit.HALF_AM, "오후반차", LeaveRequest.Unit.HALF_PM, "시간", LeaveRequest.Unit.HOUR);
    static final Map<String, String> TYPE_UNITS = Map.of("종일", "DAY", "오전반일", "HALF_AM", "오후반일", "HALF_PM",
            "시간", "HOUR");

    private static final Pattern TIME = Pattern.compile("^(익일\\s*|\\+1\\s*)?(\\d{1,2}):(\\d{2})$");
    private static final int MAX_MINUTES = 1440;

    static final int CONFLICT_USE_IMPORT = 0;
    static final int CONFLICT_DIRECT_FIRST = 1;
    static final int CONFLICT_ERROR = 2;

    /** 법인 설정 ATTENDANCE_IMPORT_OVERTIME_APPROVAL. */
    static final int OT_IMPORT = 0;
    static final int OT_NO_FLAG = 2;

    private final ExternalAttendanceStore store;
    private final EmployeeRepository employees;
    private final WorkPeriodGuard periods;
    private final EnterSettingService settings;
    private final DailySummaryBoardService board;
    private final ExternalAttendanceRecords records;
    private final Clock clock;

    @Autowired
    public ExternalAttendanceImportTarget(ExternalAttendanceStore store, EmployeeRepository employees,
            WorkPeriodGuard periods, EnterSettingService settings, DailySummaryBoardService board,
            ExternalAttendanceRecords records) {
        this(store, employees, periods, settings, board, records, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    ExternalAttendanceImportTarget(ExternalAttendanceStore store, EmployeeRepository employees,
            WorkPeriodGuard periods, EnterSettingService settings, DailySummaryBoardService board,
            ExternalAttendanceRecords records, Clock clock) {
        this.store = store;
        this.employees = employees;
        this.periods = periods;
        this.settings = settings;
        this.board = board;
        this.records = records;
        this.clock = clock.withZone(ZoneId.of("Asia/Seoul"));
    }

    /**
     * 검사를 통과한 한 행. out 은 없을 수 있다(퇴근 미기록). leave 가 있으면 휴가(leaveUnit·leaveMinutes), typeCode 가
     * 있으면 근태 구분 사용(typeUnit DAY·HALF_AM·HALF_PM·HOUR, typeMinutes), breakStart·breakEnd 는 행의 휴게.
     */
    public record Item(long empId, String empNo, LocalDate date, String workType, LocalDateTime in,
            LocalDateTime out, Integer contractMinutes, Integer basicMinutes, Integer overtimeMinutes,
            Integer nightMinutes, Integer holidayMinutes, ExternalAttendanceRecords.LeaveSpec leave,
            LeaveRequest.Unit leaveUnit, Integer leaveMinutes, String typeCode, String typeUnit, Integer typeMinutes,
            LocalDateTime breakStart, LocalDateTime breakEnd, boolean overtimeApproved) {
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
        Map<String, String> attTypeMap = new HashMap<>();
        for (ExternalAttendanceStore.CodeMap m : store.codeMaps(enterCd)) {
            if (ExternalAttendanceMappingService.WORK_TYPE.equals(m.kind())) {
                workTypeMap.put(m.extValue(), m.targetValue());
            } else if (ExternalAttendanceMappingService.LEAVE_TYPE.equals(m.kind())) {
                leaveTypeMap.put(m.extValue(), m.targetValue());
            } else {
                attTypeMap.put(m.extValue(), m.targetValue());
            }
        }
        Map<YearMonth, Boolean> locked = new HashMap<>();
        Map<LocalDate, Integer> conflictPolicy = new HashMap<>();
        // 같은 파일의 휴가는 사원·종류별 발생분에 차례로 담아 잔여를 본다.
        Map<String, List<Pool>> pools = new HashMap<>();
        Set<String> restored = new HashSet<>();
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
                    }
                }
                Integer[] recon = {minutes(row, CONTRACT_MIN), minutes(row, BASIC_MIN), minutes(row, OVERTIME_MIN),
                    minutes(row, NIGHT_MIN), minutes(row, HOLIDAY_MIN)};

                LocalDateTime in = null;
                LocalDateTime out = null;
                LocalDateTime breakStart = null;
                LocalDateTime breakEnd = null;
                boolean hasTime = row.text(IN_TIME) != null || row.text(OUT_TIME) != null;
                if (date != null) {
                    in = time(row, IN_TIME, date, false);
                    out = time(row, OUT_TIME, date, true);
                    if (row.text(IN_TIME) == null && ((workType != null && PUNCH_WORK_TYPES.contains(workType))
                            || (LEAVE.equals(workType) && row.text(OUT_TIME) != null))) {
                        row.error("출근시각을 써 주세요");
                    }
                    if (in != null && out != null && !out.isAfter(in)) {
                        row.error("퇴근시각이 출근시각보다 앞이에요(자정을 넘겼으면 '익일 02:30'처럼 써 주세요)");
                    }
                    if (in != null && out != null && ChronoUnit.MINUTES.between(in, out) > MAX_MINUTES) {
                        row.error("출근부터 퇴근까지 24시간을 넘을 수 없어요");
                    }
                    breakStart = time(row, BREAK_START, date, true);
                    breakEnd = time(row, BREAK_END, date, true);
                    if ((row.text(BREAK_START) == null) != (row.text(BREAK_END) == null)) {
                        row.error("휴게시작과 휴게끝을 함께 써 주세요");
                    } else if (breakStart != null && breakEnd != null && !breakEnd.isAfter(breakStart)) {
                        row.error("휴게끝이 휴게시작보다 앞이에요");
                    }
                }
                if ((ABSENT.equals(workType) || OFF.equals(workType)) && hasTime) {
                    row.error("근무구분 " + workTypeText + "에는 출퇴근시각을 쓰지 않아요");
                }

                // 휴가
                String leaveText = row.text(LEAVE_TYPE);
                String leaveUnitText = row.text(LEAVE_UNIT);
                Integer leaveMinutes = minutes(row, LEAVE_MINUTES);
                LeaveRequest.Unit leaveUnit = leaveUnitText == null ? null : LEAVE_UNITS.get(leaveUnitText);
                if (leaveUnitText != null && leaveUnit == null) {
                    row.error("휴가단위는 종일·오전반차·오후반차·시간 중 하나로 써 주세요");
                }
                if (leaveText == null && (leaveUnitText != null || row.text(LEAVE_MINUTES) != null)) {
                    row.error("휴가종류를 써 주세요");
                }
                if (leaveText != null && leaveUnitText == null) {
                    row.error("휴가단위를 써 주세요");
                }
                if (LEAVE.equals(workType) && leaveText == null) {
                    row.error("근무구분이 휴가면 휴가종류를 써 주세요");
                }
                if (leaveText != null && (ABSENT.equals(workType) || OFF.equals(workType)
                        || HOLIDAY_WORK.equals(workType))) {
                    row.error("근무구분 " + workTypeText + "에는 휴가를 함께 쓸 수 없어요");
                }
                // 휴가 단위와 시간이 맞아야 한다.
                if (leaveUnit == LeaveRequest.Unit.HOUR && row.text(LEAVE_MINUTES) == null) {
                    row.error("휴가단위가 시간이면 휴가시간(분)을 써 주세요");
                }
                if (leaveUnit != null && leaveUnit != LeaveRequest.Unit.HOUR && row.text(LEAVE_MINUTES) != null) {
                    row.error("휴가시간(분)은 휴가단위가 시간일 때만 써요");
                }
                if (leaveUnit == LeaveRequest.Unit.DAY && (hasTime || (workType != null && PUNCH_WORK_TYPES.contains(workType))
                        || DEEMED.equals(workType))) {
                    row.error("같은 날 종일 휴가와 출퇴근(근무)을 함께 기록할 수 없어요");
                }
                ExternalAttendanceRecords.LeaveSpec leave = null;
                if (leaveText != null && leaveUnit != null && row.errors().isEmpty()) {
                    String code = leaveTypeMap.get(leaveText);
                    if (code == null && !store.commonCodeExists(enterCd, ExternalAttendanceMappingService.LEAVE_TYPE,
                            leaveText)) {
                        row.error("매핑 없는 휴가종류예요: " + leaveText + " (휴가종류 매핑을 먼저 저장해 주세요)");
                    } else {
                        try {
                            leave = records.leaveSpec(enterCd, code == null ? leaveText : code, leaveUnit);
                        } catch (AttendanceException ex) {
                            row.error(ex.getMessage());
                        }
                    }
                }

                // 근태구분(출장·외근·재택·교육 등)
                String typeText = row.text(ATT_TYPE);
                String typeUnitText = row.text(ATT_UNIT);
                Integer typeMinutes = minutes(row, ATT_MINUTES);
                String typeCode = null;
                String typeUnit = null;
                if (typeText == null && (typeUnitText != null || row.text(ATT_MINUTES) != null)) {
                    row.error("근태구분을 써 주세요");
                }
                if (typeText != null) {
                    typeUnit = typeUnitText == null ? "DAY" : TYPE_UNITS.get(typeUnitText);
                    if (typeUnit == null) {
                        row.error("근태단위는 종일·오전반일·오후반일·시간 중 하나로 써 주세요");
                    }
                    if ("HOUR".equals(typeUnit) != (row.text(ATT_MINUTES) != null)) {
                        row.error("근태시간(분)은 근태단위가 시간일 때만, 반드시 써 주세요");
                    } else if ("HOUR".equals(typeUnit) && typeMinutes != null && typeMinutes < 1) {
                        row.error("근태시간(분)은 1분 이상으로 써 주세요");
                    }
                    if (ABSENT.equals(workType) || OFF.equals(workType) || leaveUnit == LeaveRequest.Unit.DAY) {
                        row.error("근무구분 " + workTypeText + "(종일 휴가 포함)에는 근태구분을 함께 쓸 수 없어요");
                    }
                    String code = attTypeMap.getOrDefault(typeText, typeText);
                    Optional<ExternalAttendanceStore.TypeUnits> units = store.attendanceTypeUnits(enterCd, code);
                    if (units.isEmpty()) {
                        row.error("매핑 없는 근태구분이에요: " + typeText + " (근태구분 매핑을 먼저 저장해 주세요)");
                    } else if (typeUnit != null && !switch (typeUnit) {
                        case "DAY" -> units.get().day();
                        case "HOUR" -> units.get().hour();
                        default -> units.get().halfDay();
                    }) {
                        row.error("근태구분 " + typeText + "은(는) 이 근태단위로 쓸 수 없어요(근태코드 사용 단위)");
                    } else if (typeUnit != null) {
                        // 근태단위가 잘못된 행은 코드를 정하지 않아 뒤의 겹침 검사를 건너뛴다(#399 리뷰).
                        typeCode = code;
                    }
                }

                // 같은 행의 반차·시간 휴가와 근태구분이 겹치면 집계가 휴가 구간까지 근로로 다시 채워 실근로·연장이 부풀므로
                // 신청과 같은 기준(AttendanceTypeRequestService#leaveOverlaps)으로 막는다. 시간 휴가는 근무일정 끝에서
                // 빼 분이 길면 앞 반과도 겹칠 수 있어 근태구분과 함께 쓸 수 없게 한다(#399 리뷰).
                if (typeCode != null && leaveUnit != null && leaveUnit != LeaveRequest.Unit.DAY
                        && AttendanceTypeRequestService.leaveOverlaps(
                                leaveUnit == LeaveRequest.Unit.HOUR ? WorkHoursCalculator.LeaveKind.HOURS
                                        : leaveUnit == LeaveRequest.Unit.HALF_AM ? WorkHoursCalculator.LeaveKind.HALF_DAY_AM
                                        : WorkHoursCalculator.LeaveKind.HALF_DAY_PM,
                                recognitionUnit(typeUnit), halfPart(typeUnit))) {
                    row.error("같은 날 휴가와 근태구분이 겹쳐요(오전반차와 오후반일처럼 서로 다른 반만 함께 쓸 수 있어요)");
                }

                // 연장·휴일근로 승인 열
                String otText = row.text(OT_APPROVED);
                boolean otApproved = "Y".equalsIgnoreCase(otText);
                if (otText != null && !otApproved && !"N".equalsIgnoreCase(otText)) {
                    row.error("연장승인은 Y 또는 N으로 써 주세요");
                }
                if (otApproved && (row.text(IN_TIME) == null || row.text(OUT_TIME) == null || DEEMED.equals(workType))) {
                    row.error("연장승인이 Y면 출근·퇴근시각이 있는 출근·휴일근무 행이어야 해요");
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
                    if (policy == CONFLICT_ERROR && in != null && !DEEMED.equals(workType)
                            && store.hasDirectPunch(enterCd, e.getEmpId(), date)) {
                        row.error("이 날 직접 찍은 출퇴근 기록이 있어요(법인 설정: 오류로 막음)");
                    }
                    if (DEEMED.equals(workType)) {
                        boolean onlyPolicy = settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_DEEMED, date) == 1;
                        String problem = records.deemedProblem(enterCd, e.getEmpId(), date, onlyPolicy);
                        if (problem != null) {
                            row.error(problem);
                        }
                    }
                    if (leave != null) {
                        checkLeave(row, e.getEmpId(), date, leave, leaveUnit, leaveMinutes);
                    }
                    if (typeCode != null) {
                        String overlap = records.typeOverlap(enterCd, e.getEmpId(), date, recognitionUnit(typeUnit),
                                halfPart(typeUnit));
                        if (overlap != null) {
                            row.error(overlap);
                        }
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
                                recon[2], recon[3], recon[4], leave, leaveUnit, leaveMinutes, typeCode, typeUnit,
                                "HOUR".equals(typeUnit) ? typeMinutes : null, breakStart, breakEnd, otApproved)
                        : null;
            }

            /** 휴가일(소정근로일)·직접 신청한 휴가와 겹침·잔여(법인 설정: 차감할 때만, 부족하면 거부 또는 경고). */
            private void checkLeave(ImportRow row, long empId, LocalDate date, ExternalAttendanceRecords.LeaveSpec leave,
                    LeaveRequest.Unit unit, Integer minutes) {
                ExternalAttendanceRecords.Planned planned;
                try {
                    planned = records.plan(enterCd, empId, date, unit, minutes);
                } catch (AttendanceException ex) {
                    row.error(ex.getMessage());
                    return;
                }
                if (records.hasOwnLeave(enterCd, empId, date)) {
                    row.error("이 날 Glass HR 에서 신청한 휴가가 있어요");
                    return;
                }
                // 이미 신청한 근태 구분과 겹치면 집계가 휴가 구간까지 근로로 다시 채워 실근로·연장이 부푼다(#399 리뷰).
                String typeOverlap = records.leaveTypeOverlap(enterCd, empId, date, planned.kind());
                if (typeOverlap != null) {
                    row.error(typeOverlap);
                    return;
                }
                if (planned == null || !leave.ledger()
                        || settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_DEDUCT, date) != 0) {
                    return;
                }
                String key = empId + "|" + leave.code();
                if (!pools.containsKey(key)) {
                    pools.put(key, records.pools(enterCd, empId, leave));
                }
                List<Pool> p = pools.get(key);
                if (p == null) {
                    return;
                }
                // 확정하면 이 날 이전에 가져온 같은 종류 휴가를 되돌리고 잔여를 복원한다 — 검사에도 먼저 돌려놓는다(#399 리뷰).
                if (restored.add(key + "|" + date)) {
                    records.restoreLeavesOn(enterCd, empId, date, leave, p);
                }
                AnnualLeaveAllocator.Result res = AnnualLeaveAllocator.allocate(p,
                        List.of(new AnnualLeaveAllocator.Day(date, planned.days())));
                if (!res.ok()) {
                    String msg = leave.name() + " 잔여일수가 부족해요(" + res.shortage() + "일 모자라요, 결재 중인 신청 포함)";
                    if (settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_SHORTAGE, date) == 0) {
                        row.error(msg);
                    } else {
                        row.warn(msg + " — 법인 설정에 따라 확정할 수 있고, 남은 만큼만 차감해요");
                    }
                }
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

    /** 근태단위(DAY·HALF_AM·HALF_PM·HOUR)를 신청 단위로. */
    static WorkRecognition.Unit recognitionUnit(String typeUnit) {
        return switch (typeUnit) {
            case "DAY" -> WorkRecognition.Unit.DAY;
            case "HOUR" -> WorkRecognition.Unit.HOUR;
            default -> WorkRecognition.Unit.HALF_DAY;
        };
    }

    static AttendanceTypeRequest.HalfPart halfPart(String typeUnit) {
        return switch (typeUnit) {
            case "HALF_AM" -> AttendanceTypeRequest.HalfPart.AM;
            case "HALF_PM" -> AttendanceTypeRequest.HalfPart.PM;
            default -> null;
        };
    }

    private Optional<Employee> find(String enterCd, String extNo) {
        Optional<Long> mapped = store.mappedEmp(enterCd, extNo);
        if (mapped.isPresent()) {
            return employees.findByEnterCdAndEmpId(enterCd, mapped.get());
        }
        return employees.findByEnterCdAndEmpNo(enterCd, extNo);
    }

    private static Integer minutes(ImportRow row, ImportColumn c) {
        Integer v = row.integer(c);
        if (v != null && (v < 0 || v > MAX_MINUTES)) {
            row.error(c.label() + "은(는) 0~" + MAX_MINUTES + " 사이로 써 주세요");
            return null;
        }
        return v;
    }

    /** HH:MM. 자정 넘김('익일 HH:MM', '+1 HH:MM', 24:00~47:59)은 allowNextDay 일 때만 허용한다. */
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
        // 같은 사원·날짜를 다시 가져오면 이전 가져오기 기록만 바꾼다(휴가는 잔여 복원, 결근·연장 승인은 취소).
        records.cancelLeavesOn(enterCd, item.empId(), item.date(), now);
        store.clearImportedDay(enterCd, item.empId(), item.date());
        store.deleteImported(enterCd, item.empId(), item.date());
        // 간주 날은 출퇴근 시각을 실적에 쓰지 않으므로 저장하지 않는다. 휴가·결근 등 나머지 기록은 확정 뒤(afterConfirm) 묶음 번호와 함께 넣는다.
        if (item.in() == null || DEEMED.equals(item.workType())) {
            return new Applied(item.empId(), label, item.empId());
        }
        int policy = settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_PUNCH_CONFLICT, item.date());
        if (policy != CONFLICT_USE_IMPORT && store.hasDirectPunch(enterCd, item.empId(), item.date())) {
            if (policy == CONFLICT_ERROR) {
                throw new DataImportException(HttpStatus.CONFLICT, label + ": 이 날 직접 찍은 출퇴근 기록이 있어요");
            }
            // 직접 찍은 기록 우선: 가져온 출퇴근은 넣지 않아(이전 가져오기 기록도 위에서 지웠다) 집계가 직접 찍은 기록을 쓴다
            // (가져온 기록이 남아 있으면 집계 조회(DailyWorkSummaryMapper notOverriddenByImport)가 직접 기록을 뺀다).
            return new Applied(item.empId(), label + " 출퇴근 건너뜀(직접 찍은 기록 우선)", item.empId());
        }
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
        LocalDateTime now = LocalDateTime.now(clock);
        for (Item it : items) {
            record(enterCd, batchId, it, actor.actorId(), now);
        }
        recalculate(enterCd, items.stream().map(it -> new ExternalAttendanceStore.EmpDate(it.empId(), it.date()))
                .toList(), actor);
    }

    /** 한 행의 휴가·결근·근태 구분·연장 승인·가져온 날 속성을 묶음 번호와 함께 넣는다. */
    private void record(String enterCd, long batchId, Item it, String actor, LocalDateTime now) {
        LocalDate d = it.date();
        if (it.leave() != null) {
            boolean deduct = settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_DEDUCT, d) == 0;
            boolean allowShort = settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_LEAVE_SHORTAGE, d) == 1;
            records.createLeave(enterCd, it.empId(), d, it.leave(), it.leaveUnit(), it.leaveMinutes(), batchId,
                    deduct, allowShort, actor, now);
        }
        if (ABSENT.equals(it.workType())) {
            store.insertAbsence(enterCd, it.empId(), d, batchId, actor, now);
        }
        if (it.typeCode() != null) {
            store.insertTypeUse(enterCd, it.empId(), d, it.typeCode(), it.typeUnit(), it.typeMinutes(), batchId,
                    actor, now);
        }
        int ot = settings.value(enterCd, EnterSettingKey.ATTENDANCE_IMPORT_OVERTIME_APPROVAL, d);
        if (ot == OT_IMPORT && it.overtimeApproved() && it.in() != null && it.out() != null) {
            // 휴일근무는 출근~퇴근 전체, 출근은 근무일정 종업(없으면 출근) 뒤부터 퇴근까지를 승인된 신청으로 둔다.
            boolean holiday = HOLIDAY_WORK.equals(it.workType());
            LocalDateTime start = it.in();
            LocalDateTime scheduledEnd = holiday ? null : records.scheduledEnd(enterCd, it.empId(), d);
            if (scheduledEnd != null && scheduledEnd.isAfter(start)) {
                start = scheduledEnd;
            }
            // 자정을 넘긴 근무일정(예: 22:00~익일 06:00)은 승인 시작이 다음 날이어도 그 행의 근로일(d)에 귀속한다(#399 리뷰).
            if (start.isBefore(it.out())) {
                store.insertOvertime(enterCd, it.empId(), holiday ? "HOLIDAY" : "OVERTIME", d, start, it.out(),
                        batchId, now);
            }
        }
        store.insertImportDay(enterCd, it.empId(), d, batchId, DEEMED.equals(it.workType()), it.breakStart(),
                it.breakEnd(), ot == OT_NO_FLAG, actor, now);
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
        // 가져온 휴가는 원장에 사용 취소 행을 더해 잔여를 되돌리고, 결근·연장 승인은 취소, 나머지 가져온 기록은 지운다.
        records.cancelLeavesOfBatch(enterCd, batchId, LocalDateTime.now(clock));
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
