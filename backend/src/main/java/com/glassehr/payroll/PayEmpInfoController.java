package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.ReadOnlyQuery;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.payroll.PayEmpAccountService.AccountRequest;
import com.glassehr.payroll.PayEmpAccountService.Reveal;
import com.glassehr.payroll.PayEmpInfoService.Detail;
import com.glassehr.payroll.PayEmpInfoService.FixedItemRequest;
import com.glassehr.payroll.PayEmpInfoService.ForeignFlatRequest;
import com.glassehr.payroll.PayEmpInfoStore.ForeignFlat;
import com.glassehr.payroll.PayEmpInfoService.InsuranceRequest;
import com.glassehr.payroll.PayEmpInfoService.Summary;
import com.glassehr.payroll.PayEmpInfoService.TaxFamilyRequest;
import com.glassehr.payroll.PayEmpInfoService.WageRequest;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.payroll.PayEmpInfoStore.FixedItem;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.Kind;
import com.glassehr.payroll.PayEmpInfoStore.TaxFamily;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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
import org.springframework.web.multipart.MultipartFile;

/**
 * 급여관리 &gt; 사원 급여 정보 API(#415). 법인은 세션에서만, 다른 법인 자원은 404. 급여 담당 권한(PAYROLL_CLOSE)으로 읽고 쓴다.
 * <ul>
 *   <li>GET  /api/pay-emp-info?asOf=&amp;missingOnly= — 기준일 재직 사원 목록(금액 없음, 계좌는 가린 값)</li>
 *   <li>GET  /api/pay-emp-info/{empId}?asOf= — 상세(모든 이력·근로계약 임금 참고). 사원마다 조회 로그 PAY_INFO</li>
 *   <li>POST /api/pay-emp-info/{empId}/{wages|fixed-items|tax-families|insurances|accounts|foreign-flats} — 새 적용 기간</li>
 *   <li>PUT·DELETE /api/pay-emp-info/{kind}/{id} — 버전 수정·삭제</li>
 *   <li>POST /api/pay-emp-info/accounts/{id}/reveal {reason} — 계좌번호 원문(사유 필수, 조회 로그 PAY_ACCOUNT, no-store)</li>
 *   <li>GET /api/pay-emp-info/import/template · POST preview · POST confirm · GET batches — 엑셀(CSV) 일괄 가져오기</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-emp-info")
@Screen("payEmpInfo")
public class PayEmpInfoController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PayEmpInfoService service;
    private final PayEmpAccountService accounts;
    private final PrivacyAccessLogger privacyLog;
    private final PayEmpInfoImportTarget importTarget;
    private final DataImportService imports;
    private final InsuranceLeaveService leaves;

    public PayEmpInfoController(PayEmpInfoService service, PayEmpAccountService accounts,
            PrivacyAccessLogger privacyLog, PayEmpInfoImportTarget importTarget, DataImportService imports,
            InsuranceLeaveService leaves) {
        this.leaves = leaves;
        this.service = service;
        this.accounts = accounts;
        this.privacyLog = privacyLog;
        this.importTarget = importTarget;
        this.imports = imports;
    }

    /** 원문 보기 요청. 사유가 URL·접속 로그에 남지 않게 본문으로 받는다. */
    public record RevealRequest(String reason) {
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping
    public List<Summary> list(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            @RequestParam(defaultValue = "false") boolean missingOnly, AuthUser user) {
        return service.list(user, day(asOf), missingOnly);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping("/{empId:[0-9]+}")
    public ResponseEntity<Detail> detail(@PathVariable long empId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf,
            AuthUser user, HttpServletRequest http) {
        Detail d;
        try {
            d = service.detail(user, empId, day(asOf));
        } catch (PayrollInputException e) {
            logNotFound(e, user, PrivacyAccessLog.Item.PAY_INFO, http);
            throw e;
        }
        privacyLog.log(user, empId, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(d);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{empId:[0-9]+}/wages")
    @ResponseStatus(HttpStatus.CREATED)
    public Wage createWage(@PathVariable long empId, @RequestBody WageRequest req, AuthUser user) {
        return service.createWage(user, empId, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/wages/{id:[0-9]+}")
    public Wage updateWage(@PathVariable long id, @RequestBody WageRequest req, AuthUser user) {
        return service.updateWage(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{empId:[0-9]+}/fixed-items")
    @ResponseStatus(HttpStatus.CREATED)
    public FixedItem createFixedItem(@PathVariable long empId, @RequestBody FixedItemRequest req, AuthUser user) {
        return service.createFixedItem(user, empId, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/fixed-items/{id:[0-9]+}")
    public FixedItem updateFixedItem(@PathVariable long id, @RequestBody FixedItemRequest req, AuthUser user) {
        return service.updateFixedItem(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{empId:[0-9]+}/tax-families")
    @ResponseStatus(HttpStatus.CREATED)
    public TaxFamily createTaxFamily(@PathVariable long empId, @RequestBody TaxFamilyRequest req, AuthUser user) {
        return service.createTaxFamily(user, empId, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/tax-families/{id:[0-9]+}")
    public TaxFamily updateTaxFamily(@PathVariable long id, @RequestBody TaxFamilyRequest req, AuthUser user) {
        return service.updateTaxFamily(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{empId:[0-9]+}/insurances")
    @ResponseStatus(HttpStatus.CREATED)
    public Insurance createInsurance(@PathVariable long empId, @RequestBody InsuranceRequest req, AuthUser user) {
        return service.createInsurance(user, empId, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/insurances/{id:[0-9]+}")
    public Insurance updateInsurance(@PathVariable long id, @RequestBody InsuranceRequest req, AuthUser user) {
        return service.updateInsurance(user, id, req);
    }

    /** 외국인근로자 단일세율 신청 등록(#570). 정기 급여만, 특례 요건은 legal_rate 로 확인한다. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{empId:[0-9]+}/foreign-flats")
    @ResponseStatus(HttpStatus.CREATED)
    public ForeignFlat createForeignFlat(@PathVariable long empId, @RequestBody ForeignFlatRequest req, AuthUser user) {
        return service.createForeignFlat(user, empId, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/foreign-flats/{id:[0-9]+}")
    public ForeignFlat updateForeignFlat(@PathVariable long id, @RequestBody ForeignFlatRequest req, AuthUser user) {
        return service.updateForeignFlat(user, id, req);
    }

    /** 4대보험 휴직 처리 기간(#493): 국민연금 납부예외·건강보험 납입고지 유예·고용/산재 근로자 휴직 등 신고. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    @GetMapping("/{empId:[0-9]+}/insurance-leaves")
    public ResponseEntity<List<InsuranceLeaveStore.Row>> insuranceLeaves(@PathVariable long empId, AuthUser user,
            HttpServletRequest http) {
        List<InsuranceLeaveStore.Row> rows;
        try {
            rows = leaves.list(user, empId, false);
        } catch (PayrollInputException e) {
            logNotFound(e, user, PrivacyAccessLog.Item.PAY_INFO, http);
            throw e;
        }
        privacyLog.log(user, empId, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rows);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{empId:[0-9]+}/insurance-leaves")
    @ResponseStatus(HttpStatus.CREATED)
    public InsuranceLeaveStore.Row createInsuranceLeave(@PathVariable long empId,
            @RequestBody InsuranceLeaveService.LeaveRequest req, AuthUser user) {
        return leaves.create(user, empId, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/insurance-leaves/{id:[0-9]+}")
    public InsuranceLeaveStore.Row updateInsuranceLeave(@PathVariable long id,
            @RequestBody InsuranceLeaveService.LeaveRequest req, AuthUser user) {
        return leaves.update(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payEmpInfo", action = ScreenAction.DELETE)
    @DeleteMapping("/insurance-leaves/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteInsuranceLeave(@PathVariable long id, AuthUser user) {
        leaves.delete(user, id);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{empId:[0-9]+}/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public Account createAccount(@PathVariable long empId, @RequestBody AccountRequest req, AuthUser user) {
        return accounts.create(user, empId, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/accounts/{id:[0-9]+}")
    public Account updateAccount(@PathVariable long id, @RequestBody AccountRequest req, AuthUser user) {
        return accounts.update(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_ACCOUNT, action = PrivacyAccessLog.Action.VIEW)
    // 계좌를 바꾸지 않고 열람 기록만 남기는 원문 조회라 화면 조회 권한으로 판단하고, 급여 모듈 읽기 전용에서도 허용한다.
    @Screen(value = "payEmpInfo", action = ScreenAction.VIEW)
    @ReadOnlyQuery
    @PostMapping("/accounts/{id:[0-9]+}/reveal")
    public ResponseEntity<Map<String, Object>> reveal(@PathVariable long id,
            @RequestBody(required = false) RevealRequest body, AuthUser user, HttpServletRequest http) {
        String reason = body == null ? null : body.reason();
        Reveal r;
        try {
            r = accounts.reveal(user, id, reason);
        } catch (PayrollInputException e) {
            logNotFound(e, user, PrivacyAccessLog.Item.PAY_ACCOUNT, http);
            throw e;
        }
        privacyLog.logWithReason(user, r.logEmpId(), null, reason.strip(), PrivacyAccessLog.Item.PAY_ACCOUNT,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(Map.of("accountId", r.accountId(), "accountNo", r.accountNo()));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payEmpInfo", action = ScreenAction.DELETE)
    @DeleteMapping("/{kind:wages|fixed-items|tax-families|insurances|accounts|foreign-flats}/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String kind, @PathVariable long id, AuthUser user) {
        service.delete(user, kindOf(kind), id);
    }

    // ---- 엑셀(CSV) 일괄 가져오기(데이터 가져오기 공통 #206). 급여 모듈·이 화면 권한이라 인사 가져오기와 따로 둔다 ----

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payEmpInfo", action = ScreenAction.WRITE)
    @GetMapping("/import/template")
    public ResponseEntity<byte[]> importTemplate() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(importTarget.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(importTarget));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payEmpInfo", action = ScreenAction.WRITE)
    @PostMapping(value = "/import/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Preview> importPreview(@RequestParam("file") MultipartFile file, AuthUser user)
            throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.preview(importTarget, user.enterCd(), file.getBytes()));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payEmpInfo", action = ScreenAction.WRITE)
    @PostMapping(value = "/import/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Confirmed importConfirm(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return imports.confirm(importTarget, user.enterCd(), file.getBytes(), file.getOriginalFilename(),
                user.toActor());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/import/batches")
    public List<BatchView> importBatches(AuthUser user) {
        return imports.batches(importTarget, user.enterCd());
    }

    static Kind kindOf(String path) {
        return switch (path) {
            case "wages" -> Kind.WAGE;
            case "fixed-items" -> Kind.FIXED_ITEM;
            case "tax-families" -> Kind.TAX_FAMILY;
            case "insurances" -> Kind.INSURANCE;
            case "accounts" -> Kind.ACCOUNT;
            case "foreign-flats" -> Kind.FOREIGN_FLAT;
            default -> throw PayrollInputException.notFound("급여 정보 종류를 찾을 수 없어요");
        };
    }

    /** 대상 없음(다른 법인 포함)도 조회 로그에 남긴다(docs/auth-design.md 4장). 대상 사원은 알 수 없어 비운다. */
    private void logNotFound(PayrollInputException e, AuthUser user, PrivacyAccessLog.Item item,
            HttpServletRequest http) {
        if (e.status() == HttpStatus.NOT_FOUND) {
            privacyLog.log(user, null, item, PrivacyAccessLog.Action.VIEW, PrivacyAccessLog.Result.NOT_FOUND,
                    http.getRequestURI());
        }
    }

    private static LocalDate day(LocalDate asOf) {
        return asOf == null ? LocalDate.now(SEOUL) : asOf;
    }
}
