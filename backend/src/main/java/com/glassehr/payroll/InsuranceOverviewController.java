package com.glassehr.payroll;

import static com.glassehr.employee.EmployeeCsv.cell;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.InsuranceOverviewService.Detail;
import com.glassehr.payroll.InsuranceOverviewService.Row;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiresModule(TenantModules.PAYROLL)
@Screen(value = "socialInsurance", action = ScreenAction.VIEW)
@RequestMapping("/api/social-insurance/overview")
public class InsuranceOverviewController {
    private final InsuranceOverviewService service;
    private final PrivacyAccessLogger log;

    public InsuranceOverviewController(InsuranceOverviewService service, PrivacyAccessLogger log) {
        this.service = service;
        this.log = log;
    }

    @GetMapping
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<List<Row>> overview(@RequestParam LocalDate date, AuthUser user, HttpServletRequest http) {
        var rows = service.overview(user.enterCd(), date);
        log.logEach(user, rows.stream().map(r -> r.member().empId()).distinct().toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    @GetMapping("/{empId}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Detail> detail(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        var detail = service.detail(user.enterCd(), empId);
        log.logEach(user, List.of(empId), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(detail);
    }

    public record Selection(long empId, String insurance) {}

    @PostMapping("/export")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    public ResponseEntity<byte[]> export(@RequestParam LocalDate date, @RequestBody Set<Selection> selected,
            AuthUser user, HttpServletRequest http) {
        var rows = service.overview(user.enterCd(), date).stream()
                .filter(r -> selected.contains(new Selection(r.member().empId(), r.insurance()))).toList();
        log.logEach(user, rows.stream().map(r -> r.member().empId()).distinct().toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD, http.getRequestURI());
        var labels = Map.of("ACQUIRED", "가입", "LOST", "상실", "EXEMPT", "적용 제외", "MISSING", "미등록",
                "ACTIVE", "적용", "PROPOSED", "제안");
        var csv = new StringBuilder("\uFEFF기준일,사번,이름,사업장,부서,보험,상태,변동일,휴직 처리\r\n");
        for (var r : rows) {
            var m = r.member();
            csv.append(String.join(",", date.toString(), cell(m.empNo()), cell(m.empName()), cell(m.siteName()),
                    cell(r.deptName()), label(r.insurance()), labels.get(r.status()),
                    r.eventDate() == null ? "" : r.eventDate().toString(),
                    r.leaveStatus() == null ? "" : labels.get(r.leaveStatus()))).append("\r\n");
        }
        return file("insurance-" + date, csv);
    }

    @GetMapping("/{empId}/export")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    public ResponseEntity<byte[]> premiums(@PathVariable long empId, AuthUser user, HttpServletRequest http) {
        var detail = service.detail(user.enterCd(), empId);
        log.logEach(user, List.of(empId), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD, http.getRequestURI());
        var csv = new StringBuilder("\uFEFF귀속월,차수,차수명,단계,보험,근로자 공제,공제 중 정산,사업주 부담\r\n");
        for (var p : detail.premiums()) {
            csv.append(String.join(",", p.month(), Integer.toString(p.runSeq()), cell(p.runName()),
                    "PAID".equals(p.stage()) ? "지급" : "확정", label(p.insurance()), Long.toString(p.employee()),
                    Long.toString(p.settlement()), Long.toString(p.employer()))).append("\r\n");
        }
        return file("insurance-premiums-" + empId, csv);
    }

    private static String label(String kind) {
        return "INDUSTRIAL_ACCIDENT".equals(kind) ? "산재보험" : SocialInsuranceCalculator.Kind.valueOf(kind).label();
    }

    private static ResponseEntity<byte[]> file(String name, StringBuilder csv) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + name + ".csv")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }
}
