package com.glassehr.hrcard;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 인사기록카드 PDF 출력 API(#295). 법인은 세션에서만 꺼낸다(다른 법인 사원은 404).
 * <ul>
 *   <li>GET /api/employees/{empId}/hr-card?rrnFull=false — 한 사람 PDF</li>
 *   <li>POST /api/hr-cards/print — 여러 명(사원 목록 또는 부서·퇴직자 포함 조건) 한 PDF(MERGED) 또는 ZIP</li>
 *   <li>GET /api/hr-cards/print-logs?from=&amp;to=&amp;empId= — 출력 기록(누가·누구를·언제)</li>
 * </ul>
 * 권한: 출력은 전체 사원 조회(EMP_READ_ALL, 인사정보 화면). 주민등록번호 원문(rrnFull)은 RrnService 가 인사·급여
 * 담당자만 허용하고 조회 로그를 남긴다. 출력은 개인정보 다운로드 로그도 대상마다 남긴다.
 */
@RestController
@RequiresModule(TenantModules.HR)
@Screen("people")
public class HrCardController {

    private final HrCardService service;
    private final PrivacyAccessLogger privacyLog;

    public HrCardController(HrCardService service, PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.privacyLog = privacyLog;
    }

    /** 여러 명 출력 요청. empIds 가 있으면 그 사원들, 없으면 deptId(현재 소속)·includeRetired 조건. output MERGED|ZIP. */
    public record BatchRequest(List<Long> empIds, Long deptId, boolean includeRetired, String output,
            boolean rrnFull) {
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_PERSONAL, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/api/employees/{empId}/hr-card")
    public ResponseEntity<byte[]> printOne(@PathVariable long empId,
            @RequestParam(defaultValue = "false") boolean rrnFull, AuthUser user, HttpServletRequest http) {
        HrCardService.Output out;
        try {
            out = service.printOne(user, empId, rrnFull);
        } catch (HrCardException e) {
            privacyLog.log(user, null, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                    PrivacyAccessLog.Result.NOT_FOUND, http.getRequestURI());
            throw e;
        }
        return file(out, user, http);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_PERSONAL, action = PrivacyAccessLog.Action.DOWNLOAD)
    // 저장하는 업무 데이터가 없는 출력(출력 기록만 남김)이라 조회 동작으로 본다
    @Screen(value = "people", action = ScreenAction.VIEW)
    @PostMapping("/api/hr-cards/print")
    public ResponseEntity<byte[]> printBatch(@RequestBody BatchRequest req, AuthUser user, HttpServletRequest http) {
        HrCardService.OutputKind kind;
        try {
            kind = HrCardService.OutputKind.valueOf(req.output() == null ? "MERGED" : req.output());
        } catch (IllegalArgumentException e) {
            throw HrCardException.badRequest("출력 형식은 MERGED 또는 ZIP 이에요");
        }
        HrCardService.Output out = service.printBatch(user,
                new HrCardService.BatchTarget(req.empIds(), req.deptId(), req.includeRetired()), kind, req.rrnFull());
        return file(out, user, http);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/hr-cards/print-logs")
    public List<HrCardStore.PrintLog> logs(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long empId, AuthUser user) {
        return service.logs(user.enterCd(), empId, from, to);
    }

    private ResponseEntity<byte[]> file(HrCardService.Output out, AuthUser user, HttpServletRequest http) {
        privacyLog.logEach(user, out.empIds(), PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.DOWNLOAD,
                http.getRequestURI());
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(out.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(out.fileName()).build().toString())
                .cacheControl(CacheControl.noStore())
                .body(out.bytes());
    }
}
