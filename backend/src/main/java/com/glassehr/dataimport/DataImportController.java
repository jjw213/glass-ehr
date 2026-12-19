package com.glassehr.dataimport;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.ImportBatchStore.ImportedRecord;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.tenant.TenantModules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 발령 이력·근로계약 가져오기(#207)와 사원 화면 "가져온 기록". 사원 가져오기(EmployeeImportController)와 같은 흐름을
 * 대상 이름(kind)으로 나눠 쓴다. 가져오기는 인사정보 저장, 되돌리기는 삭제 권한, 가져온 기록 조회는 사원 전체 조회(EMP_READ_ALL).
 * 법인은 세션에서만 꺼낸다(요청으로 받지 않는다). 다른 법인(다른 고객사 포함) 묶음·사원은 404.
 * <ul>
 *   <li>GET  /api/imports/{kind}/template — kind: appointments | contracts | family | education | license</li>
 *   <li>POST /api/imports/{kind}/preview · /confirm — multipart {@code file}</li>
 *   <li>GET  /api/imports/{kind}/batches · POST /api/imports/{kind}/batches/{batchId}/undo</li>
 *   <li>GET  /api/employees/{empId}/imported-records — 그 사원에 대해 가져온 사원·발령·근로계약 기록(되돌린 묶음 제외)</li>
 * </ul>
 */
@RestController
@Screen(value = "people", action = ScreenAction.WRITE)
@RequiresModule(TenantModules.HR)
public class DataImportController {

    /** 주소의 kind → 대상 key. 사원은 기존 주소(/api/employees/import)를 쓴다. */
    private static final Map<String, String> KINDS = Map.ofEntries(
            Map.entry("appointments", "APPOINTMENT"),
            Map.entry("contracts", "CONTRACT"),
            Map.entry("family", "FAMILY"),
            Map.entry("education", "EDUCATION"),
            Map.entry("license", "LICENSE"));

    private final DataImportService imports;
    private final Map<String, ImportTarget<?>> targets;
    private final EmployeeRepository employees;

    public DataImportController(DataImportService imports, List<ImportTarget<?>> targets,
            EmployeeRepository employees) {
        this.imports = imports;
        this.targets = targets.stream().collect(Collectors.toMap(ImportTarget::key, Function.identity()));
        this.employees = employees;
    }

    private ImportTarget<?> target(String kind) {
        String key = KINDS.get(kind);
        ImportTarget<?> t = key == null ? null : targets.get(key);
        if (t == null) {
            throw new DataImportException(HttpStatus.NOT_FOUND, "가져올 수 없는 대상이에요");
        }
        return t;
    }

    @GetMapping("/api/imports/{kind}/template")
    @RequiresPermission()
    public ResponseEntity<byte[]> template(@PathVariable String kind) {
        ImportTarget<?> t = target(kind);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(t.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(t));
    }

    @PostMapping(value = "/api/imports/{kind}/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission()
    public ResponseEntity<Preview> preview(@PathVariable String kind, @RequestParam("file") MultipartFile file,
            AuthUser user) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.preview(target(kind), user.enterCd(), file.getBytes()));
    }

    @PostMapping(value = "/api/imports/{kind}/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission()
    public Confirmed confirm(@PathVariable String kind, @RequestParam("file") MultipartFile file, AuthUser user)
            throws IOException {
        return imports.confirm(target(kind), user.enterCd(), file.getBytes(), file.getOriginalFilename(),
                user.toActor());
    }

    @GetMapping("/api/imports/{kind}/batches")
    @Screen(value = "people", action = {ScreenAction.WRITE, ScreenAction.DELETE})
    @RequiresPermission()
    public ResponseEntity<List<BatchView>> batches(@PathVariable String kind, AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.batches(target(kind), user.enterCd()));
    }

    @PostMapping("/api/imports/{kind}/batches/{batchId}/undo")
    @RequiresPermission()
    @Screen(value = "people", action = ScreenAction.DELETE)
    public BatchView undo(@PathVariable String kind, @PathVariable long batchId, AuthUser user) {
        return imports.undo(target(kind), user.enterCd(), batchId, user.toActor());
    }

    @GetMapping("/api/employees/{empId}/imported-records")
    @Screen("people")
    @RequiresPermission(Permission.EMP_READ_ALL)
    public ResponseEntity<List<ImportedRecord>> importedRecords(@PathVariable long empId, AuthUser user) {
        if (employees.findByEnterCdAndEmpId(user.enterCd(), empId).isEmpty()) {
            throw new DataImportException(HttpStatus.NOT_FOUND, "사원이 없어요");
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.importedRecords(user.enterCd(), empId));
    }
}
