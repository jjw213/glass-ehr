package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PayCalcService.EmpResult;
import com.glassehr.payroll.PayCalcService.ResultView;
import com.glassehr.payroll.PayRunService.RunView;
import com.glassehr.payroll.PayRunService.SaveRequest;
import com.glassehr.payroll.PayRunService.Setting;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.List;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여관리 &gt; 급여 차수 API(#416). 법인은 세션에서만. 급여 담당 권한(PAYROLL_CLOSE)으로 읽고 쓰고, 되돌리기는
 * PAYROLL_CLOSE_REVERT. 근태를 구독하지 않은 고객사도 쓴다(근태 연계 없음).
 * <ul>
 *   <li>GET    /api/pay-runs?from=YYYY-MM&amp;to=YYYY-MM — 차수 목록(기본: 최근 12개월)</li>
 *   <li>GET    /api/pay-runs/{id} — 상세(대상자 명단·점검·단계 이력)</li>
 *   <li>POST   /api/pay-runs, PUT /api/pay-runs/{id}, DELETE /api/pay-runs/{id}</li>
 *   <li>POST   /api/pay-runs/{id}/targets/reload — 대상자 명단 다시 불러오기</li>
 *   <li>POST   /api/pay-runs/{id}/advance {from}, /revert {from, reason}</li>
 *   <li>GET/PUT /api/pay-runs/setting — 급여 시작 귀속월</li>
 *   <li>POST   /api/pay-runs/{id}/calculate, GET /api/pay-runs/{id}/results — 지급 항목 계산·결과(#417)</li>
 *   <li>GET    /api/pay-runs/{id}/ledger?deptId=&amp;empId=, /ledger/export — 급여대장·CSV(#420)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-runs")
@Screen("payRuns")
public class PayRunController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PayRunService service;
    private final PayCalcService calc;
    private final PrivacyAccessLogger privacyLog;
    private final PayLedgerService ledger;

    public PayRunController(PayRunService service, PayCalcService calc, PrivacyAccessLogger privacyLog,
            PayLedgerService ledger) {
        this.ledger = ledger;
        this.service = service;
        this.calc = calc;
        this.privacyLog = privacyLog;
    }

    public record StageRequest(String from, String reason) {
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @GetMapping
    public List<Run> list(@RequestParam(required = false) String from, @RequestParam(required = false) String to,
            AuthUser user, HttpServletRequest http) {
        YearMonth now = YearMonth.from(LocalDate.now(SEOUL));
        YearMonth end = to == null ? now.plusMonths(1) : month(to);
        YearMonth start = from == null ? end.minusMonths(12) : month(from);
        List<Run> runs = service.list(user, start, end);
        if (http.getAttribute(RequiresModule.ARCHIVE_ONLY) == null) return runs;
        return runs.stream().filter(PayLedgerService::finalStage)
                .map(r -> new Run(r.runId(), r.payMonth(), r.runSeq(), r.runKind(), r.runName(), r.payDate(),
                        r.calcMode(), r.stage(), null, null)).toList();
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/setting")
    public Setting setting(AuthUser user) {
        return service.setting(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/setting")
    public Setting saveSetting(@RequestBody Setting req, AuthUser user) {
        return service.saveSetting(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{id:[0-9]+}")
    public RunView detail(@PathVariable long id, AuthUser user) {
        return service.detail(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public RunView create(@RequestBody SaveRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/{id:[0-9]+}")
    public RunView update(@PathVariable long id, @RequestBody SaveRequest req, AuthUser user) {
        return service.update(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payRuns", action = ScreenAction.DELETE)
    @DeleteMapping("/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.delete(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/targets/reload")
    public RunView reloadTargets(@PathVariable long id, AuthUser user) {
        return service.reloadTargets(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/advance")
    public RunView advance(@PathVariable long id, @RequestBody StageRequest req, AuthUser user) {
        return service.advance(user, id, req.from());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE_REVERT)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/revert")
    public RunView revert(@PathVariable long id, @RequestBody StageRequest req, AuthUser user) {
        return service.revert(user, id, req.from(), req.reason());
    }

    /** 지급 항목 계산(#417). 다시 계산하면 이전 결과를 바꾼다. 확정 뒤 409. 응답에 금액이 있어 대상자마다 조회 로그를 남긴다. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/calculate")
    public ResponseEntity<ResultView> calculate(@PathVariable long id, AuthUser user, HttpServletRequest http,
            @RequestBody(required = false) java.util.Map<Long, PayCalcService.AverageInput> inputs) {
        return logged(inputs == null ? calc.calculate(user, id) : calc.calculate(user, id, inputs), user, http);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{id:[0-9]+}/defer/{empId:[0-9]+}")
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @org.springframework.transaction.annotation.Transactional
    public ResponseEntity<List<PayLedgerService.Check>> defer(@PathVariable long id, @PathVariable long empId,
            @RequestParam long version, AuthUser user, HttpServletRequest http) {
        calc.defer(user, id, empId, version);
        var current = ledger.ledger(user, id, null, null);
        privacyLog.logEach(user, current.rows().stream().map(PayLedgerService.Row::empId).toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(current.checks());
    }

    /** 차수 금액 조정 목록(2026-12-30). 금액이 있어 조정된 사원마다 조회 로그를 남긴다. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{id:[0-9]+}/adjustments")
    public ResponseEntity<List<PayCalcService.AdjustView>> adjustments(@PathVariable long id, AuthUser user,
            HttpServletRequest http) {
        List<PayCalcService.AdjustView> list = calc.adjustments(user, id);
        privacyLog.logEach(user, list.stream().map(PayCalcService.AdjustView::empId).distinct().toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(list);
    }

    /** 사원 한 명의 항목 금액을 정한 금액으로 고정(다시 계산해도 유지). 저장만 하고, 화면이 이어서 다시 계산한다. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/{id:[0-9]+}/adjustments")
    public PayCalcService.AdjustView saveAdjustment(@PathVariable long id, AuthUser user,
            @RequestBody PayCalcService.AdjustRequest req) {
        return calc.saveAdjustment(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @DeleteMapping("/{id:[0-9]+}/adjustments/{empId:[0-9]+}/{itemCode}")
    public ResponseEntity<Void> deleteAdjustment(@PathVariable long id, @PathVariable long empId,
            @PathVariable String itemCode, AuthUser user) {
        calc.deleteAdjustment(user, id, empId, itemCode);
        return ResponseEntity.noContent().build();
    }

    /** 저장된 계산 결과(#417). 다른 사람 급여라 대상자마다 개인정보 조회 로그(docs/auth-design.md)를 남긴다. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{id:[0-9]+}/results")
    public ResponseEntity<ResultView> results(@PathVariable long id, AuthUser user, HttpServletRequest http) {
        return logged(calc.results(user, id), user, http);
    }

    /**
     * 급여대장(#420). 확정·지급 차수는 확정본, 그 전은 계산 결과. deptId·empId 로 거른다. 금액이 있어 보인 사원마다
     * 개인정보 조회 로그를 남긴다(로그를 못 남기면 응답도 나가지 않는다).
     */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @GetMapping("/{id:[0-9]+}/ledger")
    public ResponseEntity<PayLedgerService.Ledger> ledger(@PathVariable long id,
            @RequestParam(required = false) Long deptId, @RequestParam(required = false) Long empId, AuthUser user,
            HttpServletRequest http) {
        PayLedgerService.Ledger v = ledger.ledger(user, id, deptId, empId,
                http.getAttribute(RequiresModule.ARCHIVE_ONLY) != null);
        privacyLog.logEach(user, v.rows().stream().map(PayLedgerService.Row::empId).toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v);
    }

    /**
     * 급여대장 엑셀(CSV, UTF-8 BOM) 내려받기(#420). 급여 담당 권한 + 대상 사원마다 다운로드 로그(파일보다 먼저 남김).
     */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @GetMapping("/{id:[0-9]+}/ledger/export")
    public ResponseEntity<byte[]> exportLedger(@PathVariable long id, @RequestParam(required = false) Long deptId,
            @RequestParam(required = false) Long empId, AuthUser user, HttpServletRequest http) {
        PayLedgerService.Ledger v = ledger.ledger(user, id, deptId, empId,
                http.getAttribute(RequiresModule.ARCHIVE_ONLY) != null);
        privacyLog.logEach(user, v.rows().stream().map(PayLedgerService.Row::empId).toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD, http.getRequestURI());
        byte[] body = PayLedgerService.csv(v).getBytes(StandardCharsets.UTF_8);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("pay-ledger-" + v.payMonth() + "-" + id + ".csv").build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8)).body(body);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @GetMapping("/{id:[0-9]+}/ledger/choices")
    public List<PayLedgerStore.Choice> choices(@PathVariable long id, AuthUser user, HttpServletRequest http) {
        return ledger.choices(user, id, http.getAttribute(RequiresModule.ARCHIVE_ONLY) != null);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @GetMapping("/{id:[0-9]+}/ledger/compare")
    public ResponseEntity<PayLedgerComparison> compare(@PathVariable long id, @RequestParam long baseId,
            AuthUser user, HttpServletRequest http) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(comparison(id, baseId, user, http, PrivacyAccessLog.Action.VIEW));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.DOWNLOAD)
    @RequiresModule(value = TenantModules.PAYROLL, payrollArchive = true)
    @GetMapping("/{id:[0-9]+}/ledger/compare/export")
    public ResponseEntity<byte[]> exportComparison(@PathVariable long id, @RequestParam long baseId,
            AuthUser user, HttpServletRequest http) throws java.io.IOException {
        var report = comparison(id, baseId, user, http, PrivacyAccessLog.Action.DOWNLOAD);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("pay-comparison-" + id + "-" + baseId + ".xlsx").build().toString())
                .contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .body(PayLedgerXlsx.comparison(report, id, baseId));
    }

    private PayLedgerComparison comparison(long id, long baseId, AuthUser user, HttpServletRequest http,
            PrivacyAccessLog.Action action) {
        var report = ledger.compare(user, id, baseId, http.getAttribute(RequiresModule.ARCHIVE_ONLY) != null);
        privacyLog.logEach(user, report.rows().stream().map(PayLedgerComparison.EmployeeDiff::empId).toList(),
                PrivacyAccessLog.Item.PAY_INFO, action, http.getRequestURI());
        return report;
    }

    private ResponseEntity<ResultView> logged(ResultView v, AuthUser user, HttpServletRequest http) {
        privacyLog.logEach(user, v.results().stream().map(EmpResult::empId).toList(), PrivacyAccessLog.Item.PAY_INFO,
                PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v);
    }

    private static YearMonth month(String s) {
        try {
            return YearMonth.parse(s);
        } catch (DateTimeParseException e) {
            throw PayrollInputException.badRequest("월은 YYYY-MM 형식으로 보내 주세요");
        }
    }
}
