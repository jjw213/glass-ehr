package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.BasisSetting;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.tenant.TenantModules;
import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 자동 계산 시작일(V142 annual_leave_cutover)과 도입 시점 잔여 연차(원장 ACCRUAL·OPENING).
 * 법인은 세션(AuthUser)에서만 꺼낸다. 시작일 규칙은 {@link AnnualLeaveCutover} 설명 참고.
 * <ul>
 *   <li>잔여 연차 행의 발생일 = 시작일 전날, 사용 기한은 담당자가 넣는다(비우면 시작일부터 1년).
 *       시작일 전에 입사한 사원만, 한 사람에 한 행. 사용·소멸이 붙기 전에는 지울 수 있다(잘못 넣은 값 바로잡기).</li>
 *   <li>잔여 연차가 있으면 시작일을 바꿀 수 없다(발생일이 시작일 전날로 묶여 있다).</li>
 * </ul>
 * 일수는 이전 시스템·장부의 값을 그대로 옮기는 것이라 법정 계산을 하지 않는다.
 */
@Service
public class AnnualLeaveCutoverService implements AnnualLeaveCutover {

    static final String OPENING_BASIS = "도입 시점 잔여 연차(이전 시스템·장부 기준, 근로기준법 제60조)";
    /** 한 번에 붙여 넣을 수 있는 최대 행 수(운영 보호용). */
    static final int BULK_MAX = 1000;
    private static final Pattern DECIMAL = Pattern.compile("^(\\d{1,3})(?:\\.(\\d{1,2}))?$");
    private static final Pattern FRACTION = Pattern.compile("^(\\d{1,4})\\s*/\\s*(\\d{1,4})$");

    /** source: SETTING(법인 설정)·MODULE(근태 모듈 시작일)·NONE(없음, 입사일부터 계산). */
    public record CutoverView(LocalDate cutoverDate, String source, LocalDate settingDate, LocalDate moduleStartDate,
            int openingCount) {
    }

    public record CutoverRequest(LocalDate cutoverDate) {
    }

    public record OpeningView(long empId, String empNo, String empName, String days, LocalDate grantDate,
            LocalDate lastUsableDate, String note, String createdBy, LocalDateTime createdAt, boolean deletable) {
    }

    public record OpeningRequest(Long empId, String empNo, String days, LocalDate lastUsableDate, String note) {
    }

    public record OpeningResult(String empNo, Long empId, boolean ok, String message) {
    }

    private final JdbcTemplate jdbc;
    private final AnnualLeaveLedgerMapper ledger;
    private final EmployeeRepository employees;
    private final Clock clock;

    @Autowired
    public AnnualLeaveCutoverService(JdbcTemplate jdbc, AnnualLeaveLedgerMapper ledger, EmployeeRepository employees) {
        this(jdbc, ledger, employees, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    AnnualLeaveCutoverService(JdbcTemplate jdbc, AnnualLeaveLedgerMapper ledger, EmployeeRepository employees,
            Clock clock) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.employees = employees;
        this.clock = clock;
    }

    @Override
    public LocalDate resolve(String enterCd) {
        LocalDate set = settingDate(enterCd);
        return set != null ? set : moduleStartDate(enterCd);
    }

    @Transactional(readOnly = true)
    public CutoverView view(AuthUser user) {
        return view(user.enterCd());
    }

    CutoverView view(String enterCd) {
        LocalDate set = settingDate(enterCd);
        LocalDate module = moduleStartDate(enterCd);
        LocalDate eff = set != null ? set : module;
        String source = set != null ? "SETTING" : module != null ? "MODULE" : "NONE";
        return new CutoverView(eff, source, set, module, openingCount(enterCd));
    }

    /** 시작일을 정하거나(날짜) 지운다(null → 근태 모듈 시작일). 잔여 연차가 있으면 실제 시작일이 바뀌는 변경은 막는다. */
    @Transactional
    public CutoverView save(AuthUser user, CutoverRequest req) {
        String enterCd = user.enterCd();
        lockCompany(enterCd);
        LocalDate next = req == null ? null : req.cutoverDate();
        LocalDate nextEff = next != null ? next : moduleStartDate(enterCd);
        LocalDate curEff = resolve(enterCd);
        if (openingCount(enterCd) > 0 && !java.util.Objects.equals(nextEff, curEff)) {
            throw AttendanceException.conflict("도입 시점 잔여 연차가 있어서 시작일을 바꿀 수 없어요. 잔여 연차를 먼저 지워 주세요");
        }
        if (next == null) {
            jdbc.update("DELETE FROM annual_leave_cutover WHERE enter_cd = ?", enterCd);
        } else {
            int n = jdbc.update("UPDATE annual_leave_cutover SET cutover_date = ?, updated_by = ?, updated_at = ?"
                    + " WHERE enter_cd = ?", Date.valueOf(next), user.loginId(), LocalDateTime.now(clock), enterCd);
            if (n == 0) {
                jdbc.update("INSERT INTO annual_leave_cutover (enter_cd, cutover_date, updated_by, updated_at)"
                        + " VALUES (?, ?, ?, ?)", enterCd, Date.valueOf(next), user.loginId(), LocalDateTime.now(clock));
            }
        }
        return view(enterCd);
    }

    @Transactional(readOnly = true)
    public List<OpeningView> openings(AuthUser user) {
        return jdbc.query("SELECT l.emp_id, e.emp_no, e.emp_name, l.days_num, l.days_den, l.grant_date,"
                + " l.last_usable_date, l.input_note, l.created_by, l.created_at,"
                + " (SELECT COUNT(*) FROM annual_leave_ledger x WHERE x.enter_cd = l.enter_cd AND x.emp_id = l.emp_id"
                + "    AND x.accrual_kind = 'OPENING' AND x.entry_type <> 'ACCRUAL') AS refs"
                + " FROM annual_leave_ledger l JOIN employee e ON e.enter_cd = l.enter_cd AND e.emp_id = l.emp_id"
                + " WHERE l.enter_cd = ? AND l.entry_type = 'ACCRUAL' AND l.accrual_kind = 'OPENING'"
                + " ORDER BY e.emp_no, l.emp_id",
                (rs, i) -> new OpeningView(rs.getLong("emp_id"), rs.getString("emp_no"), rs.getString("emp_name"),
                        new LeaveDays(rs.getLong("days_num"), rs.getLong("days_den")).toString(),
                        rs.getDate("grant_date").toLocalDate(), rs.getDate("last_usable_date").toLocalDate(),
                        rs.getString("input_note"), rs.getString("created_by"),
                        rs.getTimestamp("created_at") == null ? null : rs.getTimestamp("created_at").toLocalDateTime(),
                        rs.getInt("refs") == 0),
                user.enterCd());
    }

    /** 한 사람 넣기. 사원은 empId 또는 사번(empNo)으로 가리킨다. */
    @Transactional
    public OpeningView addOpening(AuthUser user, OpeningRequest req) {
        String enterCd = user.enterCd();
        lockCompany(enterCd);
        Employee emp = insertOpening(enterCd, user.loginId(), req, resolve(enterCd));
        return openings(user).stream().filter(o -> o.empId() == emp.getEmpId()).findFirst()
                .orElseThrow(() -> new IllegalStateException("잔여 연차를 저장하지 못했어요"));
    }

    /** 여러 사람 넣기(엑셀에서 붙여 넣은 행). 성공한 행을 함께 저장하고, 실패한 행은 사유를 돌려준다. */
    @Transactional
    public List<OpeningResult> addOpenings(AuthUser user, List<OpeningRequest> rows) {
        if (rows == null || rows.isEmpty()) {
            throw AttendanceException.badRequest("넣을 행이 없어요");
        }
        if (rows.size() > BULK_MAX) {
            throw AttendanceException.badRequest("한 번에 " + BULK_MAX + "행까지 넣을 수 있어요");
        }
        String enterCd = user.enterCd();
        lockCompany(enterCd);
        LocalDate cut = resolve(enterCd);
        List<OpeningResult> out = new ArrayList<>();
        for (OpeningRequest r : rows) {
            try {
                Employee e = insertOpening(enterCd, user.loginId(), r, cut);
                out.add(new OpeningResult(e.getEmpNo(), e.getEmpId(), true, null));
            } catch (AttendanceException | IllegalArgumentException ex) {
                out.add(new OpeningResult(r == null ? null : r.empNo(), r == null ? null : r.empId(), false,
                        ex.getMessage()));
            }
        }
        return out;
    }

    /** 사용·소멸이 붙지 않은 잔여 연차 행만 지운다. */
    @Transactional
    public void deleteOpening(AuthUser user, long empId) {
        String enterCd = user.enterCd();
        employees.findForUpdate(enterCd, empId).orElseThrow(() -> AttendanceException.notFound("사원이 없어요"));
        Integer refs = jdbc.queryForObject("SELECT COUNT(*) FROM annual_leave_ledger WHERE enter_cd = ? AND emp_id = ?"
                + " AND accrual_kind = 'OPENING' AND entry_type <> 'ACCRUAL'", Integer.class, enterCd, empId);
        if (refs != null && refs > 0) {
            throw AttendanceException.conflict("이미 사용·소멸이 기록된 잔여 연차라 지울 수 없어요");
        }
        int n = jdbc.update("DELETE FROM annual_leave_ledger WHERE enter_cd = ? AND emp_id = ?"
                + " AND entry_type = 'ACCRUAL' AND accrual_kind = 'OPENING'", enterCd, empId);
        if (n == 0) {
            throw AttendanceException.notFound("도입 시점 잔여 연차가 없어요");
        }
    }

    // 시작일 설정이 아직 없어도 같은 법인의 시작일 변경과 잔여 입력을 직렬화한다.
    private void lockCompany(String enterCd) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    private Employee insertOpening(String enterCd, String actor, OpeningRequest req, LocalDate cut) {
        if (req == null) {
            throw AttendanceException.badRequest("값이 없어요");
        }
        if (cut == null) {
            throw AttendanceException.badRequest("연차 자동 계산 시작일을 먼저 정해 주세요");
        }
        Employee emp = findEmployee(enterCd, req);
        if (!emp.getHireDate().isBefore(cut)) {
            throw AttendanceException.badRequest("시작일 뒤에 입사한 사원이라 연차가 자동으로 계산돼요");
        }
        if (emp.getRetireDate() != null && emp.getRetireDate().isBefore(cut)) {
            throw AttendanceException.badRequest("시작일 전에 퇴직한 사원이에요");
        }
        LeaveDays days = parseDays(req.days());
        LocalDate grant = cut.minusDays(1);
        LocalDate last = req.lastUsableDate() != null ? req.lastUsableDate() : cut.plusYears(1).minusDays(1);
        if (last.isBefore(cut)) {
            throw AttendanceException.badRequest("사용 기한은 시작일(" + cut + ") 이후여야 해요");
        }
        String note = req.note() == null || req.note().isBlank() ? null : req.note().strip();
        if (note != null && note.length() > 500) {
            throw AttendanceException.badRequest("메모는 500자까지 넣을 수 있어요");
        }
        if (days.signum() > 0 && AnnualLeaveAllocator.pools(ledger.findEntries(enterCd, emp.getEmpId())).stream()
                .anyMatch(p -> !AnnualLeaveLedgerService.OPENING.equals(p.accrualKind)
                        && p.grantDate.isBefore(cut) && p.usableOn(cut) && p.remaining.signum() > 0)) {
            throw AttendanceException.conflict("시작일 이전 발생분에 사용 가능한 연차가 남아 있어 도입 잔여를 넣을 수 없어요");
        }
        BasisSetting setting = ledger.findSetting(enterCd, cut);
        String basis = setting == null ? AnnualLeaveLedgerService.HIRE_DATE : setting.leaveBasis();
        try {
            ledger.insert(enterCd, new LedgerRow(null, emp.getEmpId(), "ACCRUAL", basis,
                    AnnualLeaveLedgerService.OPENING, grant, grant, days.numerator(), days.denominator(), grant, grant,
                    last, OPENING_BASIS, note, actor, LocalDateTime.now(clock)));
        } catch (DuplicateKeyException ex) {
            throw AttendanceException.conflict("이미 잔여 연차를 넣은 사원이에요(" + emp.getEmpNo() + "). 지우고 다시 넣어 주세요");
        }
        return emp;
    }

    private Employee findEmployee(String enterCd, OpeningRequest req) {
        if (req.empId() != null) {
            return employees.findByEnterCdAndEmpId(enterCd, req.empId())
                    .orElseThrow(() -> AttendanceException.notFound("사원이 없어요"));
        }
        if (req.empNo() == null || req.empNo().isBlank()) {
            throw AttendanceException.badRequest("사원(사번)을 넣어 주세요");
        }
        return employees.findByEnterCdAndEmpNo(enterCd, req.empNo().strip())
                .orElseThrow(() -> AttendanceException.notFound("사번이 없어요: " + req.empNo().strip()));
    }

    /** "15", "7.5", "11/6" → 일수. 0 이상, 정수부 3자리·소수 2자리까지. */
    static LeaveDays parseDays(String text) {
        String t = text == null ? "" : text.strip();
        Matcher f = FRACTION.matcher(t);
        if (f.matches()) {
            long den = Long.parseLong(f.group(2));
            if (den == 0) {
                throw AttendanceException.badRequest("일수의 분모가 0이에요");
            }
            return new LeaveDays(Long.parseLong(f.group(1)), den);
        }
        Matcher d = DECIMAL.matcher(t);
        if (!d.matches()) {
            throw AttendanceException.badRequest("잔여 일수는 15, 7.5, 11/6 처럼 넣어 주세요");
        }
        BigDecimal v = new BigDecimal(t);
        int scale = Math.max(v.scale(), 0);
        long den = BigDecimal.TEN.pow(scale).longValueExact();
        return new LeaveDays(v.movePointRight(scale).longValueExact(), den);
    }

    private LocalDate settingDate(String enterCd) {
        List<LocalDate> l = jdbc.query("SELECT cutover_date FROM annual_leave_cutover WHERE enter_cd = ?",
                (rs, i) -> rs.getDate(1).toLocalDate(), enterCd);
        return l.isEmpty() ? null : l.get(0);
    }

    /** 고객사 근태 모듈 사용 시작일(켜진 행 중 가장 이른 날). */
    private LocalDate moduleStartDate(String enterCd) {
        List<LocalDate> l = jdbc.query("SELECT MIN(m.started_at) FROM tenant_module m"
                + " JOIN enter_company c ON c.tenant_id = m.tenant_id"
                + " WHERE c.enter_cd = ? AND m.module_id = ? AND m.enabled = 'Y'",
                (rs, i) -> rs.getDate(1) == null ? null : rs.getDate(1).toLocalDate(), enterCd, TenantModules.ATTENDANCE);
        return l.isEmpty() ? null : l.get(0);
    }

    private int openingCount(String enterCd) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM annual_leave_ledger WHERE enter_cd = ?"
                + " AND entry_type = 'ACCRUAL' AND accrual_kind = 'OPENING'", Integer.class, enterCd);
        return n == null ? 0 : n;
    }
}
