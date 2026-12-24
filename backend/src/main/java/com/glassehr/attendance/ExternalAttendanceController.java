package com.glassehr.attendance;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.ImportBatchStore.BatchView;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 외부 근태 가져오기 1 API(#356). 근태 마감 > 근무 집계 화면 권한. 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>GET  /api/imports/external-attendance/template · POST preview · POST confirm — 일별 근태 파일 가져오기</li>
 *   <li>GET  /api/imports/external-attendance/batches · POST batches/{batchId}/undo — 묶음 기록·되돌리기(가져온 출퇴근만 지움)</li>
 *   <li>GET  /api/imports/external-attendance/batches/{batchId}/reconciliation(/export) — 근무 집계 대조표(#358)</li>
 *   <li>GET/PUT/DELETE /api/attendance/external-import/emp-maps — 외부 사번 → 사원 매핑</li>
 *   <li>GET/PUT/DELETE /api/attendance/external-import/code-maps — 외부 근무구분·휴가종류·근태구분 → Glass HR 코드 매핑</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("attendanceClosing")
public class ExternalAttendanceController {

    private final ExternalAttendanceImportTarget target;
    private final ExternalAttendanceMappingService mappings;
    private final DataImportService imports;
    private final ExternalAttendanceReconService recon;
    private final PrivacyAccessLogger privacyLog;

    public ExternalAttendanceController(ExternalAttendanceImportTarget target,
            ExternalAttendanceMappingService mappings, DataImportService imports,
            ExternalAttendanceReconService recon, PrivacyAccessLogger privacyLog) {
        this.target = target;
        this.mappings = mappings;
        this.imports = imports;
        this.recon = recon;
        this.privacyLog = privacyLog;
    }

    /** 근무 집계 대조표(#358): 묶음의 외부 값과 지금 Glass HR 집계가 다른 칸만. 저장하지 않고 볼 때 계산한다. */
    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/imports/external-attendance/batches/{batchId}/reconciliation")
    public ResponseEntity<ExternalAttendanceReconService.Recon> reconciliation(@PathVariable long batchId,
            AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(recon.recon(user.enterCd(), batchId));
    }

    /** 대조표 CSV. 대상 사원마다 다운로드 로그(로그를 못 남기면 파일도 나가지 않음). */
    @RequiresPermission(Permission.EMP_READ_ALL)
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_LIST, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/api/imports/external-attendance/batches/{batchId}/reconciliation/export")
    public ResponseEntity<byte[]> reconciliationExport(@PathVariable long batchId, AuthUser user,
            HttpServletRequest http) {
        ExternalAttendanceReconService.Export x = recon.export(user.enterCd(), batchId);
        privacyLog.logEach(user, x.empIds(), PrivacyAccessLog.Item.EMP_LIST, PrivacyAccessLog.Action.DOWNLOAD,
                http.getRequestURI());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(x.fileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(x.csv().getBytes(StandardCharsets.UTF_8));
    }

    public record EmpMapRequest(String extEmpNo, String empNo) {
    }

    public record CodeMapRequest(String kind, String extValue, String targetValue) {
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @GetMapping("/api/imports/external-attendance/template")
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(target.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(target));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @PostMapping(value = "/api/imports/external-attendance/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Preview> preview(@RequestParam("file") MultipartFile file, AuthUser user)
            throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.preview(target, user.enterCd(), file.getBytes()));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @PostMapping(value = "/api/imports/external-attendance/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Confirmed confirm(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return imports.confirm(target, user.enterCd(), file.getBytes(), file.getOriginalFilename(), user.toActor());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @GetMapping("/api/imports/external-attendance/batches")
    public ResponseEntity<List<BatchView>> batches(AuthUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(imports.batches(target, user.enterCd()));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @PostMapping("/api/imports/external-attendance/batches/{batchId}/undo")
    public BatchView undo(@PathVariable long batchId, AuthUser user) {
        return imports.undo(target, user.enterCd(), batchId, user.toActor());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/attendance/external-import/emp-maps")
    public List<ExternalAttendanceStore.EmpMap> empMaps(AuthUser user) {
        return mappings.empMaps(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @PutMapping("/api/attendance/external-import/emp-maps")
    public List<ExternalAttendanceStore.EmpMap> saveEmpMap(@RequestBody EmpMapRequest req, AuthUser user) {
        mappings.saveEmpMap(user.enterCd(), req.extEmpNo(), req.empNo(), user.loginId());
        return mappings.empMaps(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @DeleteMapping("/api/attendance/external-import/emp-maps")
    public List<ExternalAttendanceStore.EmpMap> deleteEmpMap(@RequestParam String extEmpNo, AuthUser user) {
        mappings.deleteEmpMap(user.enterCd(), extEmpNo);
        return mappings.empMaps(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/attendance/external-import/code-maps")
    public List<ExternalAttendanceStore.CodeMap> codeMaps(AuthUser user) {
        return mappings.codeMaps(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @PutMapping("/api/attendance/external-import/code-maps")
    public List<ExternalAttendanceStore.CodeMap> saveCodeMap(@RequestBody CodeMapRequest req, AuthUser user) {
        mappings.saveCodeMap(user.enterCd(), req.kind(), req.extValue(), req.targetValue(), user.loginId());
        return mappings.codeMaps(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @DeleteMapping("/api/attendance/external-import/code-maps")
    public List<ExternalAttendanceStore.CodeMap> deleteCodeMap(@RequestParam String kind,
            @RequestParam String extValue, AuthUser user) {
        mappings.deleteCodeMap(user.enterCd(), kind, extValue);
        return mappings.codeMaps(user.enterCd());
    }
}
