package com.glassehr.attendance;

import com.glassehr.attendance.WorkSummaryOverrideService.Cell;
import com.glassehr.attendance.WorkSummaryOverrideStore.Entry;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.FinalCloseWrite;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.tenant.ModuleWindow;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * 근무 집계 담당자 수정 API(#315). 법인은 세션에서만 꺼낸다. 다른 법인 사원 404, 마감된 근태 월 409.
 * <ul>
 *   <li>POST /api/attendance/daily-summaries/overrides — 수기 수정 {empId, date, item, minutes, reason}(EMP_WRITE)</li>
 *   <li>POST /api/attendance/daily-summaries/overrides/cancel — 수정 취소 {empId, date, item, reason}(EMP_WRITE)</li>
 *   <li>GET  /api/attendance/daily-summaries/overrides/history?empId&amp;date — 변경 이력(EMP_READ_ALL)</li>
 *   <li>GET  /api/imports/work-summary-overrides/template · POST preview · POST confirm — 엑셀(CSV) 가져오기(EMP_WRITE).
 *       데이터 가져오기 공통(#206) 흐름이며, 근태 모듈·근무 집계 화면 권한이라 인사 가져오기 컨트롤러와 따로 둔다</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("attendanceClosing") // 근태 마감 > 근무 집계 탭(#249). 수정·취소·가져오기는 저장
public class WorkSummaryOverrideController {

    private final WorkSummaryOverrideService service;
    private final WorkSummaryOverrideImportTarget importTarget;
    private final DataImportService imports;

    public WorkSummaryOverrideController(WorkSummaryOverrideService service,
            WorkSummaryOverrideImportTarget importTarget, DataImportService imports) {
        this.service = service;
        this.importTarget = importTarget;
        this.imports = imports;
    }

    public record SetRequest(
            @NotNull(message = "사원(empId)을 보내 주세요") Long empId,
            @NotNull(message = "근무일(date)을 보내 주세요") LocalDate date,
            @NotNull(message = "항목(item)을 보내 주세요") WorkSummaryOverrideItem item,
            @NotNull(message = "값(minutes)을 보내 주세요") Integer minutes,
            @NotBlank(message = "사유를 써 주세요") String reason) {
    }

    public record CancelRequest(
            @NotNull(message = "사원(empId)을 보내 주세요") Long empId,
            @NotNull(message = "근무일(date)을 보내 주세요") LocalDate date,
            @NotNull(message = "항목(item)을 보내 주세요") WorkSummaryOverrideItem item,
            @NotBlank(message = "사유를 써 주세요") String reason) {
    }

    private ModuleWindow window;

    /** 근태만 중간 해지(#430) 판정. 주입 전(단위 테스트)에는 늘 근태를 쓰는 것으로 본다. */
    @Autowired(required = false)
    void setModuleWindow(ModuleWindow window) {
        this.window = window;
    }

    /**
     * 읽기 전용 기간(#430)의 담당자 수정은 마지막 달 마감용 — 종료일이 속한 달, 종료일까지의 날만. 종료일 뒤 날짜는 집계하지
     * 않으므로 고칠 것도 없다.
     */
    private void requireFinalCloseDate(String enterCd, LocalDate date) {
        if (window != null && !window.enabled(enterCd, TenantModules.ATTENDANCE)
                && (!window.finalCloseAllowed(enterCd, TenantModules.ATTENDANCE, YearMonth.from(date))
                        || window.offDays(enterCd, TenantModules.ATTENDANCE).test(date))) {
            throw new AttendanceException(HttpStatus.FORBIDDEN, ModuleWindow.FINAL_CLOSE_REFUSAL, List.of());
        }
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @FinalCloseWrite
    @PostMapping("/api/attendance/daily-summaries/overrides")
    public Cell set(@Valid @RequestBody SetRequest req, AuthUser user) {
        requireFinalCloseDate(user.enterCd(), req.date());
        return service.set(user.enterCd(), req.empId(), req.date(), req.item(), req.minutes(), req.reason(),
                WorkSummaryOverrideService.MANUAL, user.loginId());
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @FinalCloseWrite
    @PostMapping("/api/attendance/daily-summaries/overrides/cancel")
    public Cell cancel(@Valid @RequestBody CancelRequest req, AuthUser user) {
        requireFinalCloseDate(user.enterCd(), req.date());
        return service.cancel(user.enterCd(), req.empId(), req.date(), req.item(), req.reason(), user.loginId());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/attendance/daily-summaries/overrides/history")
    public List<Entry> history(@RequestParam long empId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, AuthUser user) {
        return service.history(user.enterCd(), empId, date);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @GetMapping("/api/imports/work-summary-overrides/template")
    public ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(importTarget.templateFileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(imports.template(importTarget));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @Screen(value = "attendanceClosing", action = ScreenAction.WRITE)
    @PostMapping(value = "/api/imports/work-summary-overrides/preview", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Preview> preview(@RequestParam("file") MultipartFile file, AuthUser user)
            throws IOException {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(imports.preview(importTarget, user.enterCd(), file.getBytes()));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping(value = "/api/imports/work-summary-overrides/confirm", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public Confirmed confirm(@RequestParam("file") MultipartFile file, AuthUser user) throws IOException {
        return imports.confirm(importTarget, user.enterCd(), file.getBytes(), file.getOriginalFilename(),
                user.toActor());
    }
}
