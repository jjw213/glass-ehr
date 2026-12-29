package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.ImportTarget;
import com.glassehr.tenant.TenantModules;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.ModuleGap;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 급여관리 &gt; 급여 차수 화면의 중간 구독 기초 데이터 API(#422, 설계 7.1). 법인은 세션에서만. 급여 담당 권한(PAYROLL_CLOSE).
 * <ul>
 *   <li>GET /api/pay-opening/readiness — 급여 준비 순서 안내(시작 귀속월 → 급여항목 → 사원 급여 정보 → 기초 데이터)의 단계별 상태(개수만, 금액 없음)</li>
 *   <li>GET /api/pay-opening/{months|wages}/import/template · POST preview · POST confirm · GET batches · POST batches/{id}/undo
 *       — 올해 누계·최근 임금 가져오기(데이터 가져오기 공통 부품). 미리보기·오류 문구에 금액을 싣지 않는다.</li>
 * </ul>
 * 다른 법인의 묶음 번호는 묶음 조회에 enter_cd 조건이 붙어 404 가 된다(DataImportService).
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-opening")
@Screen("payRuns")
public class PayOpeningController {

    private final PayOpeningMonthImportTarget months;
    private final PayOpeningWageImportTarget wages;
    private final PayOpeningStore store;
    private final PayRunStore runs;
    private final DataImportService imports;
    private final TenantModuleResolver modules;

    public PayOpeningController(PayOpeningMonthImportTarget months, PayOpeningWageImportTarget wages,
            PayOpeningStore store, PayRunStore runs, DataImportService imports, TenantModuleResolver modules) {
        this.modules = modules;
        this.months = months;
        this.wages = wages;
        this.store = store;
        this.runs = runs;
        this.imports = imports;
    }

    /** 준비 순서 안내. 각 단계 개수만 준다. */
    public record Readiness(YearMonth startMonth, int payItems, int empWithWage, int openingMonths, int openingWages,
            java.util.List<ModuleGap> gaps) {
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/readiness")
    @Transactional(readOnly = true)
    public Readiness readiness(AuthUser user) {
        PayOpeningStore.Readiness r = store.readiness(user.enterCd());
        return new Readiness(runs.startMonth(user.enterCd()).orElse(null), r.payItems(), r.empWithWage(),
                r.openingMonths(), r.openingWages(), modules.gaps(user.tenantId(), TenantModules.PAYROLL));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payRuns", action = ScreenAction.WRITE)
    @GetMapping("/{kind:months|wages}/import/template")
    public ResponseEntity<byte[]> template(@PathVariable String kind) {
        ImportTarget<?> t = target(kind);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(t.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(t));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen(value = "payRuns", action = ScreenAction.WRITE)
    @PostMapping(value = "/{kind:months|wages}/import/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Preview> preview(@PathVariable String kind, @RequestParam("file") MultipartFile file,
            AuthUser user) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.preview(target(kind), user.enterCd(), file.getBytes()));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payRuns", action = ScreenAction.WRITE)
    @PostMapping(value = "/{kind:months|wages}/import/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Confirmed confirm(@PathVariable String kind, @RequestParam("file") MultipartFile file, AuthUser user)
            throws IOException {
        return imports.confirm(target(kind), user.enterCd(), file.getBytes(), file.getOriginalFilename(),
                user.toActor());
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{kind:months|wages}/import/batches")
    public ResponseEntity<List<BatchView>> batches(@PathVariable String kind, AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.batches(target(kind), user.enterCd()));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payRuns", action = ScreenAction.DELETE)
    @PostMapping("/{kind:months|wages}/import/batches/{batchId:[0-9]+}/undo")
    public BatchView undo(@PathVariable String kind, @PathVariable long batchId, AuthUser user) {
        return imports.undo(target(kind), user.enterCd(), batchId, user.toActor());
    }

    private ImportTarget<?> target(String kind) {
        return "months".equals(kind) ? months : wages;
    }
}
