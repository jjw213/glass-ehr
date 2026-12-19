package com.glassehr.employee;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.tenant.TenantModules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 사원 엑셀(CSV) 일괄 등록(#20). 데이터 가져오기 공통 부품(#206)을 쓴다. 모두 사원 등록 권한(EMP_WRITE: 관리자·인사)만.
 * 법인은 세션에서만 꺼낸다(요청으로 받지 않는다).
 * <ul>
 *   <li>GET  /api/employees/import/template — 양식(머리글·설명·예시 행, UTF-8 BOM CSV)</li>
 *   <li>POST /api/employees/import/preview  — multipart {@code file}. 행별 오류 미리보기(저장 안 함)</li>
 *   <li>POST /api/employees/import/confirm  — 같은 파일. 다시 검사해 오류가 없을 때만 모두 등록(201), 있으면 422 + 미리보기</li>
 *   <li>GET  /api/employees/import/batches  — 최근 가져오기 묶음</li>
 *   <li>POST /api/employees/import/batches/{batchId}/undo — 묶음 되돌리기(다른 법인 묶음 404, 이미 되돌림·지울 수 없음 409)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.HR)
@RequestMapping("/api/employees/import")
@Screen(value = "people", action = ScreenAction.WRITE)
public class EmployeeImportController {

    private final DataImportService imports;
    private final EmployeeImportTarget target;

    public EmployeeImportController(DataImportService imports, EmployeeImportTarget target) {
        this.imports = imports;
        this.target = target;
    }

    @GetMapping("/template")
    @RequiresPermission(Permission.EMP_WRITE)
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(target.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(target));
    }

    @PostMapping(value = "/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresPermission(Permission.EMP_WRITE)
    public ResponseEntity<Preview> preview(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.preview(target, user.enterCd(), file.getBytes()));
    }

    @PostMapping(value = "/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(Permission.EMP_WRITE)
    public Confirmed confirm(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return imports.confirm(target, user.enterCd(), file.getBytes(), file.getOriginalFilename(), user.toActor());
    }

    @GetMapping("/batches")
    @RequiresPermission(Permission.EMP_WRITE)
    public ResponseEntity<List<BatchView>> batches(AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(imports.batches(target, user.enterCd()));
    }

    /** 되돌리기는 저장된 기록을 없애 삭제 동작(설계 3.4). */
    @PostMapping("/batches/{batchId}/undo")
    @Screen(value = "people", action = ScreenAction.DELETE)
    @RequiresPermission(Permission.EMP_WRITE)
    public BatchView undo(@PathVariable long batchId, AuthUser user) {
        return imports.undo(target, user.enterCd(), batchId, user.toActor());
    }
}
