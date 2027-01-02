package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresModuleOption;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.payroll.YearEndSettlementService.ExclusionReq;
import com.glassehr.payroll.YearEndSettlementService.GenerateResult;
import com.glassehr.payroll.YearEndSettlementService.IncomeDetail;
import com.glassehr.payroll.YearEndSettlementService.IncomeList;
import com.glassehr.payroll.YearEndSettlementService.SettingReq;
import com.glassehr.payroll.YearEndSettlementService.SettingView;
import com.glassehr.payroll.YearEndSettlementService.TargetList;
import com.glassehr.payroll.YearEndSettlementStore.PrevWork;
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
 * 급여관리 &gt; 연말정산(#563): 기준판·법인 운영 설정, 대상자, 현 근무지 소득 대사, 종(전)근무지 등록.
 * 연말정산 하위 옵션이 꺼지면 모든 경로가 403. 관리자 기능이라 급여 마감 권한(PAYROLL_CLOSE)이 필요하다.
 * 법인은 세션에서만 얻는다. 금액을 돌려주는 조회는 개인정보 조회 로그 대상이다.
 */
@RestController
@RequestMapping("/api/year-end-settlement")
@RequiresModule(TenantModules.PAYROLL)
@RequiresModuleOption(TenantModuleOptions.YEAR_END_SETTLEMENT)
@Screen("yearEndSettlement")
public class YearEndSettlementController {
    private final YearEndSettlementService service;
    private final YePrevWorkImportTarget prevImport;
    private final DataImportService imports;
    private final PrivacyAccessLogger privacy;

    public YearEndSettlementController(YearEndSettlementService service, YePrevWorkImportTarget prevImport,
            DataImportService imports, PrivacyAccessLogger privacy) {
        this.service = service;
        this.prevImport = prevImport;
        this.imports = imports;
        this.privacy = privacy;
    }

    @GetMapping("/{year:[0-9]{4}}/setting")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public SettingView setting(@PathVariable int year, AuthUser user) {
        return service.setting(user, year);
    }

    @PutMapping("/{year:[0-9]{4}}/setting")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    public SettingView saveSetting(@PathVariable int year, @RequestBody SettingReq req, AuthUser user) {
        return service.saveSetting(user, year, req);
    }

    @GetMapping("/{year:[0-9]{4}}/targets")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public TargetList targets(@PathVariable int year, AuthUser user) {
        return service.targets(user, year);
    }

    @PostMapping("/{year:[0-9]{4}}/targets/generate")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    public GenerateResult generate(@PathVariable int year, AuthUser user) {
        return service.generate(user, year);
    }

    @PutMapping("/targets/{targetId:[0-9]+}/exclusion")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    public Target exclusion(@PathVariable long targetId, @RequestBody ExclusionReq req, AuthUser user) {
        return service.setExclusion(user, targetId, req);
    }

    @GetMapping("/{year:[0-9]{4}}/income")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<IncomeList> income(@PathVariable int year, AuthUser user, HttpServletRequest http) {
        return noStore(service.income(user, year, http.getRequestURI()));
    }

    @GetMapping("/{year:[0-9]{4}}/income/{empId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<IncomeDetail> incomeDetail(@PathVariable int year, @PathVariable long empId, AuthUser user,
            HttpServletRequest http) {
        return noStore(service.incomeDetail(user, year, empId, http.getRequestURI()));
    }

    @GetMapping("/{year:[0-9]{4}}/prev-works")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<List<PrevWork>> prevWorks(@PathVariable int year, AuthUser user, HttpServletRequest http) {
        return noStore(service.prevWorks(user, year, http.getRequestURI()));
    }

    @PostMapping("/prev-works")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public PrevWork addPrevWork(@RequestBody YePrevWorkImportTarget.Input req, AuthUser user) {
        return service.addPrevWork(user, req);
    }

    @DeleteMapping("/prev-works/{prevId:[0-9]+}")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.DELETE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePrevWork(@PathVariable long prevId, AuthUser user) {
        service.deletePrevWork(user, prevId);
    }

    @GetMapping("/prev-works/import/template")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public ResponseEntity<byte[]> importTemplate() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(prevImport.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(prevImport));
    }

    @PostMapping(value = "/prev-works/import/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    @PrivacyAudit(item = PrivacyAccessLog.Item.PAY_INFO, action = PrivacyAccessLog.Action.VIEW)
    public ResponseEntity<Preview> importPreview(@RequestParam("file") MultipartFile file, AuthUser user,
            HttpServletRequest http) throws IOException {
        return noStore(imports.preview(prevImport, user.enterCd(), file.getBytes(), (checked, items) -> {
            List<Long> emps = items.stream().filter(Objects::nonNull).map(PrevWork::empId).distinct().toList();
            if (!emps.isEmpty()) {
                privacy.logEach(user, emps, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                        http.getRequestURI());
            }
            return checked;
        }));
    }

    @PostMapping(value = "/prev-works/import/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public Confirmed importConfirm(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return imports.confirm(prevImport, user.enterCd(), file.getBytes(), file.getOriginalFilename(),
                user.toActor());
    }

    @GetMapping("/prev-works/import/batches")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    public List<BatchView> importBatches(AuthUser user) {
        return imports.batches(prevImport, user.enterCd());
    }

    @PostMapping("/prev-works/import/batches/{batchId:[0-9]+}/undo")
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "yearEndSettlement", action = ScreenAction.DELETE)
    public BatchView undoImport(@PathVariable long batchId, AuthUser user) {
        return imports.undo(prevImport, user.enterCd(), batchId, user.toActor());
    }

    private static <T> ResponseEntity<T> noStore(T body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);
    }
}
