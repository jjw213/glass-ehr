package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.AccidentRateStore.Row;
import com.glassehr.payroll.SocialInsuranceAdminService.AccidentRequest;
import com.glassehr.payroll.SocialInsuranceAdminService.AccidentView;
import com.glassehr.payroll.SocialInsuranceAdminService.NoticeView;
import com.glassehr.payroll.SocialInsuranceAdminService.RatesView;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.ImportTarget;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.multipart.MultipartFile;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.ZoneId;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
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
 * 급여관리 &gt; 4대보험 관리 API(2026-12-27). 급여 담당 권한(PAYROLL_CLOSE) + 화면 socialInsurance.
 * <ul>
 *   <li>GET /api/social-insurance/rates?date= — 기준일 4대보험 요율·기준값(읽기 전용, 법령 데이터)</li>
 *   <li>GET /api/social-insurance/accident-rates — 사업장 목록과 사업장별 산재보험료율</li>
 *   <li>POST /api/social-insurance/accident-rates · PUT·DELETE /{id} — 산재보험료율 기간 추가·수정·삭제</li>
 *   <li>/api/social-insurance/bases/import/{template|preview|confirm|batches} — 보수월액(신고 기준 금액)·자격 일괄 업로드</li>
 *   <li>GET·DELETE /api/social-insurance/notices?month= — 귀속월 공단 고지 금액(합계·사원별)과 공제 방식, 귀속월째 지우기</li>
 *   <li>/api/social-insurance/notices/import/{template|preview|confirm|batches} — 공단 고지 금액 업로드</li>
 *   <li>POST /api/social-insurance/overrides · DELETE /overrides/{id} — 회사 임시 기준값(법령 데이터가 없을 때만 계산에 씀)</li>
 *   <li>GET /api/social-insurance/ledger?month= — 예수금(급여대장 합계·고지 총액·차액·잔액, 코스트센터별) · PUT /ledger/remits?month= 고지 총액 저장</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/social-insurance")
@Screen("socialInsurance")
public class SocialInsuranceAdminController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final SocialInsuranceAdminService service;
    private final DataImportService imports;
    private final PayInsuranceBaseImportTarget baseImport;
    private final PayInsuranceNoticeImportTarget noticeImport;

    private final PrivacyAccessLogger privacyLog;

    private final InsuranceLedgerService ledger;
    private final InsuranceLeaveService leaves;
    private final PayInsuranceLeaveImportTarget leaveImport;
    private final InsuranceAdjustmentImport adjustments;

    public SocialInsuranceAdminController(SocialInsuranceAdminService service, DataImportService imports,
            PayInsuranceBaseImportTarget baseImport, PayInsuranceNoticeImportTarget noticeImport,
            PrivacyAccessLogger privacyLog, InsuranceLedgerService ledger, InsuranceLeaveService leaves,
            PayInsuranceLeaveImportTarget leaveImport, InsuranceAdjustmentImport adjustments) {
        this.adjustments = adjustments;
        this.leaves = leaves;
        this.leaveImport = leaveImport;
        this.privacyLog = privacyLog;
        this.ledger = ledger;
        this.service = service;
        this.imports = imports;
        this.baseImport = baseImport;
        this.noticeImport = noticeImport;
    }

    private ImportTarget<?> target(String kind) {
        return switch (kind) {
            case "adjustments" -> adjustments;
            case "bases" -> baseImport;
            case "notices" -> noticeImport;
            case "leaves" -> leaveImport;
            default -> throw PayrollInputException.notFound("가져오기 종류를 찾을 수 없어요");
        };
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{kind:bases|notices|leaves|adjustments}/import/template")
    public ResponseEntity<byte[]> importTemplate(@PathVariable String kind) {
        ImportTarget<?> t = target(kind);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(t.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(t));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "socialInsurance", action = ScreenAction.WRITE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @PostMapping(value = "/{kind:bases|notices|leaves|adjustments}/import/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Preview> importPreview(@PathVariable String kind, @RequestParam("file") MultipartFile file,
            AuthUser user, HttpServletRequest http) throws IOException {
        byte[] bytes = file.getBytes();
        Preview preview;
        if ("bases".equals(kind)) {
            boolean amounts = user.has(Permission.PAYROLL_CLOSE) && user.can("payEmpInfo", ScreenAction.VIEW);
            preview = imports.preview(baseImport, user.enterCd(), bytes, (checked, items) -> {
                if (amounts) {
                    privacyLog.logEach(user, items.stream().filter(java.util.Objects::nonNull)
                            .map(PayInsuranceBaseImportTarget.Item::empId).distinct().toList(),
                            PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
                }
                return baseImport.changes(user.enterCd(), checked, items, amounts, day -> service.rates(user, day));
            });
        } else {
            preview = imports.preview(target(kind), user.enterCd(), bytes);
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(preview);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.WRITE)
    @PostMapping(value = "/{kind:bases|notices|leaves|adjustments}/import/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Confirmed importConfirm(@PathVariable String kind, @RequestParam("file") MultipartFile file,
            @RequestParam(value = "selectedRows", required = false) List<Integer> selectedRows, AuthUser user)
            throws IOException {
        if ("bases".equals(kind)) {
            return imports.confirm(baseImport, user.enterCd(), file.getBytes(), file.getOriginalFilename(), user.toActor(),
                    selectedRows == null ? List.of() : selectedRows);
        }
        return imports.confirm(target(kind), user.enterCd(), file.getBytes(), file.getOriginalFilename(), user.toActor());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.DELETE)
    @PostMapping("/adjustments/import/batches/{batchId:[0-9]+}/undo")
    public BatchView undoAdjustmentImport(@PathVariable long batchId, AuthUser user) {
        return imports.undo(adjustments, user.enterCd(), batchId, user.toActor());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.DELETE)
    @PostMapping("/leaves/import/batches/{batchId:[0-9]+}/undo")
    public BatchView undoLeaveImport(@PathVariable long batchId, AuthUser user) {
        return imports.undo(leaveImport, user.enterCd(), batchId, user.toActor());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{kind:bases|notices|leaves|adjustments}/import/batches")
    public List<BatchView> importBatches(@PathVariable String kind, AuthUser user) {
        return imports.batches(target(kind), user.enterCd());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping("/adjustments")
    public ResponseEntity<List<InsuranceAdjustmentImport.History>> adjustments(
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month, AuthUser user, HttpServletRequest http) {
        var rows = adjustments.history(user.enterCd(), month);
        privacyLog.logEach(user, rows.stream().map(InsuranceAdjustmentImport.History::empId).distinct().toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping("/notices")
    public ResponseEntity<NoticeView> notices(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            AuthUser user, HttpServletRequest http) {
        NoticeView view = service.notices(user, month);
        privacyLog.logEach(user, view.rows().stream().map(InsuranceNoticeStore.Notice::empId).distinct().toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.DELETE)
    @DeleteMapping("/notices")
    public Map<String, Integer> deleteNotices(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            AuthUser user) {
        return Map.of("deleted", service.deleteNoticeMonth(user, month));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/rates")
    public RatesView rates(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            AuthUser user) {
        return service.rates(user, date == null ? LocalDate.now(SEOUL) : date);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/accident-rates")
    public AccidentView accidentRates(AuthUser user) {
        return service.accidentRates(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/accident-rates")
    @ResponseStatus(HttpStatus.CREATED)
    public Row create(@RequestBody AccidentRequest req, AuthUser user) {
        return service.createAccident(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/accident-rates/{id:[0-9]+}")
    public Row update(@PathVariable long id, @RequestBody AccidentRequest req, AuthUser user) {
        return service.updateAccident(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.DELETE)
    @DeleteMapping("/accident-rates/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.deleteAccident(user, id);
    }

    /** 회사 임시 기준값(2026-12-28): 법령 데이터가 없을 때만 급여 계산이 쓰는 회사 입력 값. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/overrides")
    @ResponseStatus(HttpStatus.CREATED)
    public RateOverrideStore.Row addOverride(@RequestBody SocialInsuranceAdminService.OverrideRequest req, AuthUser user) {
        return service.addOverride(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.DELETE)
    @DeleteMapping("/overrides/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteOverride(@PathVariable long id, AuthUser user) {
        service.deleteOverride(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/ledger")
    public ResponseEntity<InsuranceLedgerService.LedgerView> ledger(
            @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month, AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ledger.view(user, month));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/ledger/remits")
    public InsuranceLedgerService.LedgerView saveRemits(@RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month,
            @RequestBody List<InsuranceLedgerService.RemitRequest> body, AuthUser user) {
        return ledger.saveRemits(user, month, body);
    }

    /**
     * 4대보험 휴직 처리 목록(#493). 휴직 신고 탭은 pending=true(신고일이 비고 취소되지 않은 행). PUT /leaves/report 는 신고일
     * 일괄 입력, POST /leaves/{id}/accept 는 발령 제안 적용, /leaves/import/* 는 엑셀 가져오기.
     */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping("/leaves")
    public ResponseEntity<List<InsuranceLeaveService.ReportItem>> leaves(
            @RequestParam(defaultValue = "false") boolean pending, AuthUser user, HttpServletRequest http) {
        var rows = leaves.reportList(user, pending);
        privacyLog.logEach(user, rows.stream().map(item -> item.leave().empId()).distinct().toList(),
                PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "socialInsurance", action = ScreenAction.WRITE)
    @PutMapping("/leaves/report")
    public List<InsuranceLeaveStore.Row> reportLeaves(@RequestBody InsuranceLeaveService.ReportRequest req,
            AuthUser user) {
        return leaves.report(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = {"socialInsurance", "payEmpInfo"}, action = ScreenAction.WRITE)
    @PostMapping("/leaves/{id:[0-9]+}/accept")
    public InsuranceLeaveStore.Row acceptLeave(@PathVariable long id, AuthUser user) {
        return leaves.accept(user, id);
    }
}
