package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresModuleOption;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.payroll.YeDeductionService.DeductionReq;
import com.glassehr.payroll.YeDeductionService.DependentReq;
import com.glassehr.payroll.YeDeductionService.DistinctReq;
import com.glassehr.payroll.YeDeductionService.EvidenceUpload;
import com.glassehr.payroll.YeDeductionService.Sheet;
import com.glassehr.payroll.YeDeductionStore.Deduction;
import com.glassehr.payroll.YeDeductionStore.Dependent;
import com.glassehr.payroll.YeDeductionStore.Evidence;
import com.glassehr.payroll.YeDeductionStore.EvidenceFile;
import com.glassehr.payroll.YeDeductionStore.Hist;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * 연말정산 공제 자료와 증빙(#564, 설계 3장·7장).
 * <ul>
 *   <li>본인: {@code /api/me/year-end-settlement/{year}/...} — 로그인 사원 본인의 정산만(세션 사원으로 대상을 찾는다, ID 를 받지 않음).</li>
 *   <li>관리자 대리 등록: {@code /api/year-end-settlement/targets/{targetId}/...} — 급여 마감 권한(PAYROLL_CLOSE) + 연말정산 화면.</li>
 *   <li>일괄 등록: {@code /api/year-end-settlement/deductions/import/...} — 관리자.</li>
 * </ul>
 * 모두 급여 구독 + 연말정산 하위 옵션. 해지 후 읽기 예외는 두지 않는다. 금액·증빙 조회는 개인정보 조회 로그를 남긴다.
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequiresModuleOption(TenantModuleOptions.YEAR_END_SETTLEMENT)
public class YeDeductionController {
    private static final String ME = "/api/me/year-end-settlement/{year:[0-9]{4}}";
    private static final String ADMIN = "/api/year-end-settlement/targets/{targetId:[0-9]+}";

    private final YeDeductionService service;
    private final YeDeductionImportTarget importTarget;
    private final DataImportService imports;
    private final PrivacyAccessLogger privacy;

    public YeDeductionController(YeDeductionService service, YeDeductionImportTarget importTarget,
            DataImportService imports, PrivacyAccessLogger privacy) {
        this.service = service;
        this.importTarget = importTarget;
        this.imports = imports;
        this.privacy = privacy;
    }

    // ---- 본인 ----

    @GetMapping(ME)
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    public ResponseEntity<Sheet> mySheet(@PathVariable int year, AuthUser user, HttpServletRequest http) {
        return noStore(service.sheet(user, service.selfTarget(user, year), true, http.getRequestURI()));
    }

    @GetMapping(ME + "/history")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    public ResponseEntity<List<Hist>> myHistory(@PathVariable int year, AuthUser user, HttpServletRequest http) {
        return noStore(service.history(user, service.selfTarget(user, year), http.getRequestURI()));
    }

    @PostMapping(ME + "/dependents")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    @ResponseStatus(HttpStatus.CREATED)
    public Dependent myAddDependent(@PathVariable int year, @RequestBody DependentReq req, AuthUser user) {
        return service.saveDependent(user, service.selfTarget(user, year), true, null, req);
    }

    @PutMapping(ME + "/dependents/{depId:[0-9]+}")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    public Dependent myUpdateDependent(@PathVariable int year, @PathVariable long depId,
            @RequestBody DependentReq req, AuthUser user) {
        return service.saveDependent(user, service.selfTarget(user, year), true, depId, req);
    }

    @DeleteMapping(ME + "/dependents/{depId:[0-9]+}")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void myDeleteDependent(@PathVariable int year, @PathVariable long depId, AuthUser user) {
        service.deleteDependent(user, service.selfTarget(user, year), true, depId);
    }

    @PostMapping(ME + "/deductions")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    @ResponseStatus(HttpStatus.CREATED)
    public Deduction myAddDeduction(@PathVariable int year, @RequestBody DeductionReq req, AuthUser user) {
        return service.saveDeduction(user, service.selfTarget(user, year), true, null, req);
    }

    @PutMapping(ME + "/deductions/{dedId:[0-9]+}")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    public Deduction myUpdateDeduction(@PathVariable int year, @PathVariable long dedId,
            @RequestBody DeductionReq req, AuthUser user) {
        return service.saveDeduction(user, service.selfTarget(user, year), true, dedId, req);
    }

    @DeleteMapping(ME + "/deductions/{dedId:[0-9]+}")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void myDeleteDeduction(@PathVariable int year, @PathVariable long dedId, AuthUser user) {
        service.deleteDeduction(user, service.selfTarget(user, year), true, dedId);
    }

    @PutMapping(ME + "/deductions/{dedId:[0-9]+}/distinct")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    public Deduction myDistinct(@PathVariable int year, @PathVariable long dedId, @RequestBody DistinctReq req,
            AuthUser user) {
        return service.confirmDistinct(user, service.selfTarget(user, year), true, dedId, req);
    }

    @PostMapping(value = ME + "/evidences", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    @ResponseStatus(HttpStatus.CREATED)
    public Evidence myAddEvidence(@PathVariable int year, @RequestParam("file") MultipartFile file,
            @RequestParam("issuerName") String issuerName, @RequestParam(value = "docNo", required = false) String docNo,
            @RequestParam("totalAmount") Long totalAmount, AuthUser user) throws IOException {
        return service.addEvidence(user, service.selfTarget(user, year), true,
                new EvidenceUpload(issuerName, docNo, totalAmount, file.getOriginalFilename(), file.getBytes()));
    }

    @DeleteMapping(ME + "/evidences/{evidenceId:[0-9]+}")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void myDeleteEvidence(@PathVariable int year, @PathVariable long evidenceId, AuthUser user) {
        service.deleteEvidence(user, service.selfTarget(user, year), true, evidenceId);
    }

    @GetMapping(ME + "/evidences/{evidenceId:[0-9]+}/file")
    @RequiresPermission
    @BlockedDuringSupport
    @Screen("payroll")
    public ResponseEntity<byte[]> myEvidenceFile(@PathVariable int year, @PathVariable long evidenceId,
            AuthUser user, HttpServletRequest http) {
        return file(service.evidenceFile(user, service.selfTarget(user, year), evidenceId, http.getRequestURI()));
    }

    // ---- 관리자 대리 등록 ----

    private Target admin(AuthUser user, long targetId, HttpServletRequest http) {
        return service.adminTarget(user, targetId, http.getRequestURI());
    }

    @GetMapping(ADMIN + "/sheet")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen("yearEndSettlement")
    public ResponseEntity<Sheet> sheet(@PathVariable long targetId, AuthUser user, HttpServletRequest http) {
        return noStore(service.sheet(user, admin(user, targetId, http), false, http.getRequestURI()));
    }

    @GetMapping(ADMIN + "/history")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen("yearEndSettlement")
    public ResponseEntity<List<Hist>> history(@PathVariable long targetId, AuthUser user, HttpServletRequest http) {
        return noStore(service.history(user, admin(user, targetId, http), http.getRequestURI()));
    }

    @PostMapping(ADMIN + "/dependents")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public Dependent addDependent(@PathVariable long targetId, @RequestBody DependentReq req, AuthUser user,
            HttpServletRequest http) {
        return service.saveDependent(user, admin(user, targetId, http), false, null, req);
    }

    @PutMapping(ADMIN + "/dependents/{depId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    public Dependent updateDependent(@PathVariable long targetId, @PathVariable long depId,
            @RequestBody DependentReq req, AuthUser user, HttpServletRequest http) {
        return service.saveDependent(user, admin(user, targetId, http), false, depId, req);
    }

    @DeleteMapping(ADMIN + "/dependents/{depId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.DELETE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDependent(@PathVariable long targetId, @PathVariable long depId, AuthUser user,
            HttpServletRequest http) {
        service.deleteDependent(user, admin(user, targetId, http), false, depId);
    }

    @PostMapping(ADMIN + "/deductions")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public Deduction addDeduction(@PathVariable long targetId, @RequestBody DeductionReq req, AuthUser user,
            HttpServletRequest http) {
        return service.saveDeduction(user, admin(user, targetId, http), false, null, req);
    }

    @PutMapping(ADMIN + "/deductions/{dedId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    public Deduction updateDeduction(@PathVariable long targetId, @PathVariable long dedId,
            @RequestBody DeductionReq req, AuthUser user, HttpServletRequest http) {
        return service.saveDeduction(user, admin(user, targetId, http), false, dedId, req);
    }

    @DeleteMapping(ADMIN + "/deductions/{dedId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.DELETE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteDeduction(@PathVariable long targetId, @PathVariable long dedId, AuthUser user,
            HttpServletRequest http) {
        service.deleteDeduction(user, admin(user, targetId, http), false, dedId);
    }

    @PutMapping(ADMIN + "/deductions/{dedId:[0-9]+}/distinct")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    public Deduction distinct(@PathVariable long targetId, @PathVariable long dedId, @RequestBody DistinctReq req,
            AuthUser user, HttpServletRequest http) {
        return service.confirmDistinct(user, admin(user, targetId, http), false, dedId, req);
    }

    @PostMapping(value = ADMIN + "/evidences", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public Evidence addEvidence(@PathVariable long targetId, @RequestParam("file") MultipartFile file,
            @RequestParam("issuerName") String issuerName, @RequestParam(value = "docNo", required = false) String docNo,
            @RequestParam("totalAmount") Long totalAmount, AuthUser user, HttpServletRequest http) throws IOException {
        return service.addEvidence(user, admin(user, targetId, http), false,
                new EvidenceUpload(issuerName, docNo, totalAmount, file.getOriginalFilename(), file.getBytes()));
    }

    @DeleteMapping(ADMIN + "/evidences/{evidenceId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.DELETE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteEvidence(@PathVariable long targetId, @PathVariable long evidenceId, AuthUser user,
            HttpServletRequest http) {
        service.deleteEvidence(user, admin(user, targetId, http), false, evidenceId);
    }

    @GetMapping(ADMIN + "/evidences/{evidenceId:[0-9]+}/file")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen("yearEndSettlement")
    public ResponseEntity<byte[]> evidenceFile(@PathVariable long targetId, @PathVariable long evidenceId,
            AuthUser user, HttpServletRequest http) {
        return file(service.evidenceFile(user, admin(user, targetId, http), evidenceId, http.getRequestURI()));
    }

    // ---- 항목별 일괄 등록(관리자) ----

    @GetMapping("/api/year-end-settlement/deductions/import/template")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen("yearEndSettlement")
    public ResponseEntity<byte[]> importTemplate() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(importTarget.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(importTarget));
    }

    @PostMapping(value = "/api/year-end-settlement/deductions/import/preview",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    public ResponseEntity<Preview> importPreview(@RequestParam("file") MultipartFile file, AuthUser user,
            HttpServletRequest http) throws IOException {
        return noStore(imports.preview(importTarget, user.enterCd(), file.getBytes(), (checked, items) -> {
            List<Long> emps = items.stream().filter(Objects::nonNull).map(i -> i.target().empId()).distinct()
                    .toList();
            if (!emps.isEmpty()) {
                privacy.logEach(user, emps, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                        http.getRequestURI());
            }
            return checked;
        }));
    }

    @PostMapping(value = "/api/year-end-settlement/deductions/import/confirm",
            consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public Confirmed importConfirm(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return imports.confirm(importTarget, user.enterCd(), file.getBytes(), file.getOriginalFilename(),
                user.toActor());
    }

    @GetMapping("/api/year-end-settlement/deductions/import/batches")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen("yearEndSettlement")
    public List<BatchView> importBatches(AuthUser user) {
        return imports.batches(importTarget, user.enterCd());
    }

    @PostMapping("/api/year-end-settlement/deductions/import/batches/{batchId:[0-9]+}/undo")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.DELETE)
    public BatchView undoImport(@PathVariable long batchId, AuthUser user) {
        return imports.undo(importTarget, user.enterCd(), batchId, user.toActor());
    }

    private static ResponseEntity<byte[]> file(EvidenceFile f) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(f.fileName(), StandardCharsets.UTF_8).build()
                                .toString())
                .contentType(MediaType.parseMediaType(f.contentType())).body(f.content());
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
