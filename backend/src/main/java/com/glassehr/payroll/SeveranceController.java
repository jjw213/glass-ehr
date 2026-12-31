package com.glassehr.payroll;

import com.glassehr.auth.*;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiresModule(TenantModules.PAYROLL)
@Screen("payEmpInfo")
@RequestMapping("/api/pay-emp-info/{empId:[0-9]+}/severance")
public class SeveranceController {
    private final PayEmpInfoStore employees;
    private final JdbcTemplate jdbc;
    private final TenantModuleResolver modules;
    private final AverageWageService averages;
    private final SeveranceService service;
    private final PrivacyAccessLogger log;

    public SeveranceController(PayEmpInfoStore employees, JdbcTemplate jdbc, TenantModuleResolver modules,
            AverageWageService averages, SeveranceService service, PrivacyAccessLogger log) {
        this.employees = employees;
        this.jdbc = jdbc;
        this.modules = modules;
        this.averages = averages;
        this.service = service;
        this.log = log;
    }

    public enum Plan { SEVERANCE, DB, DC }
    public record Settings(Plan plan, Long incomeTax) {}
    public record Detail(Settings settings, LocalDate hireDate, LocalDate lastDay, Integer weeklyMinutes,
            AverageWageService.Proposal proposal, List<AverageWageCalculator.Exclusion> attendance, Long carryBalance) {}
    public record Calculation(Plan plan, LocalDate lastDay, Integer weeklyMinutes,
            List<SeveranceService.ExcludedPrivateLeave> privateLeaves, boolean confirmed,
            List<AverageWageCalculator.Exclusion> exclusions, List<AverageWageCalculator.Bonus> bonuses,
            List<AverageWageCalculator.LeavePay> leavePays, Long ordinaryDaily, LocalDate dcFrom, Long dcWages,
            List<AverageWageCalculator.WageSegment> manualWages) {}
    public record Result(SeveranceService.ServicePeriod period, AverageWageCalculator.Result wage, Long amount) {}

    private PayEmpInfoStore.Emp employee(AuthUser user, long id, HttpServletRequest http) {
        var emp = employees.employee(user.enterCd(), id);
        if (http != null) {
            log.log(user, emp.isPresent() ? id : null, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                    emp.isPresent() ? PrivacyAccessLog.Result.SUCCESS : PrivacyAccessLog.Result.NOT_FOUND,
                    http.getRequestURI());
        }
        return emp.orElseThrow(() -> PayrollInputException.notFound("사원을 찾을 수 없어요"));
    }

    private Settings settings(String enter, long id) {
        return jdbc.query("SELECT plan_type, income_tax FROM pay_emp_severance WHERE enter_cd = ? AND emp_id = ?",
                (rs, n) -> new Settings(Plan.valueOf(rs.getString(1)), rs.getObject(2, Long.class)), enter, id)
                .stream().findFirst().orElse(new Settings(null, null));
    }

    @GetMapping
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> detail(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        var emp = employee(user, empId, http);
        String enter = user.enterCd();
        Settings saved = settings(enter, empId);
        Integer minutes = jdbc.queryForObject("SELECT weekly_contract_minutes FROM employee WHERE enter_cd = ? AND emp_id = ?",
                Integer.class, enter, empId);
        var proposal = emp.retireDate() == null || saved.plan() == Plan.DC ? null
                : averages.propose(enter, empId, emp.retireDate().plusDays(1));
        List<AverageWageCalculator.Exclusion> attendance = List.of();
        // 근로기준법 시행령 제2조제1항제3호. 승인된 출산전후휴가 날짜만 제안한다.
        if (proposal != null && modules.enabledModules(user.tenantId()).contains(TenantModules.ATTENDANCE)) {
            attendance = jdbc.query("""
                    SELECT start_date, end_date FROM leave_request
                     WHERE enter_cd = ? AND emp_id = ? AND status = 'APPROVED' AND leave_type_code = 'MATERNITY'
                       AND start_date <= ? AND end_date >= ? ORDER BY start_date
                    """, (rs, n) -> new AverageWageCalculator.Exclusion(rs.getDate(1).toLocalDate(),
                    rs.getDate(2).toLocalDate(), AverageWageCalculator.ExclusionReason.MATERNITY),
                    enter, empId, emp.retireDate(), emp.hireDate());
        }
        Long balance = emp.retireDate() == null ? null : jdbc.queryForObject("""
                SELECT NVL(SUM(principal-applied),0) FROM pay_ins_settlement_balance
                WHERE enter_cd=? AND emp_id=? AND source_kind='DEDUCT'
                """, Long.class, enter, empId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                new Detail(saved, emp.hireDate(), emp.retireDate(), minutes, proposal, attendance, balance));
    }

    @PutMapping
    @ResponseStatus(org.springframework.http.HttpStatus.NO_CONTENT)
    @BlockedDuringSupport
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Transactional
    public void save(@PathVariable long empId, @RequestBody Settings req, AuthUser user) {
        employee(user, empId, null);
        if (req.plan() == null || req.incomeTax() != null && !money(req.incomeTax())) {
            throw PayrollInputException.badRequest("퇴직급여 유형과 퇴직소득세를 확인해 주세요.");
        }
        employees.lockEmployee(user.enterCd(), empId);
        jdbc.update("""
                MERGE INTO pay_emp_severance p USING (SELECT ? enter_cd, ? emp_id FROM dual) s
                ON (p.enter_cd = s.enter_cd AND p.emp_id = s.emp_id)
                WHEN MATCHED THEN UPDATE SET plan_type = ?, income_tax = ?
                WHEN NOT MATCHED THEN INSERT (enter_cd, emp_id, plan_type, income_tax)
                VALUES (s.enter_cd, s.emp_id, ?, ?)
                """, user.enterCd(), empId, req.plan().name(), req.incomeTax(), req.plan().name(), req.incomeTax());
    }

    private static boolean money(Long amount) {
        return amount != null && amount >= 0 && amount < 1_000_000_000_000_000L;
    }

    @PostMapping("/calculate")
    @BlockedDuringSupport
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payEmpInfo", action = ScreenAction.VIEW)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @ReadOnlyQuery
    public ResponseEntity<Result> calculate(@PathVariable long empId, @RequestBody Calculation req,
            AuthUser user, HttpServletRequest http) {
        var emp = employee(user, empId, http);
        if (emp.retireDate() == null || !emp.retireDate().equals(req.lastDay()) || req.plan() == null
                || settings(user.enterCd(), empId).plan() != req.plan()) {
            throw PayrollInputException.conflict("퇴직일과 저장된 퇴직급여 유형을 다시 확인해 주세요.");
        }
        if (!req.confirmed() || req.weeklyMinutes() == null || req.weeklyMinutes() < 0
                || req.weeklyMinutes() > 7 * 24 * 60 || emp.hireDate() == null) {
            throw PayrollInputException.badRequest("입사일·주 소정근로시간과 제외 기간을 확인해 주세요.");
        }
        LocalDate end = emp.retireDate().plusDays(1);
        var period = service.servicePeriodMinutes(emp.hireDate(), end,
                BigDecimal.valueOf(req.weeklyMinutes()),
                req.privateLeaves());
        Result result;
        if (!period.eligible()) {
            result = new Result(period, null, 0L);
        } else if (req.plan() == Plan.DC) {
            if (!money(req.dcWages()) || req.dcFrom() == null || req.dcFrom().isBefore(emp.hireDate())
                    || req.dcFrom().plusYears(1).isBefore(end)) {
                throw PayrollInputException.badRequest("퇴직연도 부담기간과 임금총액을 확인해 주세요.");
            }
            result = new Result(period, null, service.contribution(req.dcFrom(), emp.retireDate(), req.dcWages(), true));
        } else {
            validateWage(req);
            var wage = averages.calculate(user.enterCd(), empId, new AverageWageService.Request(end,
                    req.exclusions(), req.manualWages(), req.bonuses(), req.leavePays(), BigDecimal.valueOf(req.ordinaryDaily())));
            result = new Result(period, wage, wage.needsReview() ? null : service.severance(end, period, wage));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(result);
    }

    private static boolean invalid(LocalDate from, LocalDate to) {
        return from == null || to == null || from.isAfter(to);
    }

    private static void validateWage(Calculation r) {
        if (!money(r.ordinaryDaily()) || r.exclusions() == null || r.bonuses() == null || r.leavePays() == null
                || r.exclusions().stream().anyMatch(e -> e == null || e.reason() == null || invalid(e.from(), e.to()))
                || r.bonuses().stream().anyMatch(b -> b == null || b.payDate() == null || !money(b.amount())
                        || invalid(b.targetFrom(), b.targetTo()))
                || r.leavePays().stream().anyMatch(l -> l == null || l.payDate() == null || !money(l.amount()))
                || r.manualWages() != null && r.manualWages().stream().anyMatch(w -> w == null || !money(w.amount())
                        || invalid(w.from(), w.to()) || w.source() != AverageWageCalculator.Source.MANUAL)) {
            throw PayrollInputException.badRequest("통상임금과 산정 내역의 날짜·금액을 확인해 주세요.");
        }
    }
}
