package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeavePromotionDtos.NoticeView;
import com.glassehr.attendance.AnnualLeavePromotionDtos.PlanRequest;
import com.glassehr.attendance.AnnualLeavePromotionDtos.ReceiptRequest;
import com.glassehr.attendance.AnnualLeavePromotionDtos.SendRequest;
import com.glassehr.attendance.AnnualLeavePromotionDtos.TargetView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.document.DocumentService;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 연차 사용 촉진 통지 API(#35, 근로기준법 제61조).
 * <ul>
 *   <li>GET  /api/attendance/annual-leave-promotions?empId — 사원의 촉진 대상·통지 상태(본인 또는 전체 조회 권한)</li>
 *   <li>GET  /api/attendance/annual-leave-promotions/targets?overdueOnly — 법인 전체 대상, overdueOnly 이면 기한 지난 미통지자</li>
 *   <li>POST /api/attendance/annual-leave-promotions/notices — 1차 촉구·2차 지정 통보 발송(인사담당)</li>
 *   <li>POST /api/attendance/annual-leave-promotions/notices/{id}/receipt — 수신 확인(서면: 인사담당, 전자: 본인)</li>
 *   <li>POST /api/attendance/annual-leave-promotions/notices/{id}/plan — 사원의 사용 시기 제출(본인)</li>
 *   <li>GET  /api/attendance/annual-leave-promotions/notices/{id}/pdf — 통지문 PDF 보관본(#303)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@Screen("leavePromotion")
public class AnnualLeavePromotionController {

    private final AnnualLeavePromotionService service;
    private final PrivacyAccessLogger privacyLog;

    public AnnualLeavePromotionController(AnnualLeavePromotionService service, PrivacyAccessLogger privacyLog) {
        this.privacyLog = privacyLog;
        this.service = service;
    }

    @RequiresPermission
    @GetMapping("/api/attendance/annual-leave-promotions")
    public List<TargetView> forEmployee(@RequestParam long empId, AuthUser user) {
        return service.forEmployee(user, empId);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/attendance/annual-leave-promotions/targets")
    public List<TargetView> targets(@RequestParam(defaultValue = "false") boolean overdueOnly, AuthUser user) {
        return service.targets(user, overdueOnly);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/attendance/annual-leave-promotions/notices")
    @ResponseStatus(HttpStatus.CREATED)
    public NoticeView send(@Valid @RequestBody SendRequest req, AuthUser user) {
        return service.send(user, req);
    }

    /** 2차 지정 통보 날짜 초안(#303, 설정이 균등 배분 초안일 때). 발송은 담당자가 확인해 notices 로 한다. */
    @RequiresPermission(Permission.EMP_WRITE)
    @GetMapping("/api/attendance/annual-leave-promotions/second-draft")
    public AnnualLeavePromotionService.DraftView secondDraft(@RequestParam long empId,
            @RequestParam AnnualLeavePromotionRules.Track track,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(
                    iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate useEndDate,
            AuthUser user) {
        return service.secondDraft(user, empId, track, useEndDate);
    }

    @RequiresPermission
    @PostMapping("/api/attendance/annual-leave-promotions/notices/{noticeId}/receipt")
    public NoticeView receive(@PathVariable long noticeId, @RequestBody(required = false) ReceiptRequest req,
            AuthUser user) {
        return service.receive(user, noticeId, req);
    }

    @RequiresPermission
    @PostMapping("/api/attendance/annual-leave-promotions/notices/{noticeId}/plan")
    public NoticeView submitPlan(@PathVariable long noticeId, @Valid @RequestBody PlanRequest req, AuthUser user) {
        return service.submitPlan(user, noticeId, req);
    }

    /** 통지문 PDF 보관본(#303, 본인 또는 전체 조회 권한). */
    @RequiresPermission
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_PERSONAL, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/api/attendance/annual-leave-promotions/notices/{noticeId}/pdf")
    public ResponseEntity<byte[]> noticePdf(@PathVariable long noticeId, AuthUser user,
            HttpServletRequest http) {
        DocumentService.Download d;
        try {
            d = service.noticePdf(user, noticeId);
        } catch (AttendanceException e) {
            if (e.status() == HttpStatus.FORBIDDEN || e.status() == HttpStatus.NOT_FOUND) {
                privacyLog.log(user, null, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                        e.status() == HttpStatus.FORBIDDEN ? PrivacyAccessLog.Result.DENIED
                                : PrivacyAccessLog.Result.NOT_FOUND, http.getRequestURI());
            }
            throw e;
        }
        privacyLog.log(user, d.issue().empId(), PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                PrivacyAccessLog.Result.SUCCESS, http.getRequestURI());
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("연차촉진통지_" + d.issue().docNo() + ".pdf", StandardCharsets.UTF_8).build().toString())
                .body(d.pdf());
    }
}
