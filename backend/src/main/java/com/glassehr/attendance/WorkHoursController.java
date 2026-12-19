package com.glassehr.attendance;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 일별 근로시간 집계 API(#29, 근무 집계 화면 #314).
 * <ul>
 *   <li>GET  /api/attendance/daily-summaries?empId=&amp;from=&amp;to= — 저장된 집계 조회(EMP_READ_ALL)</li>
 *   <li>POST /api/attendance/daily-summaries/recalculate — 기간을 주 단위로 넓혀 다시 계산·저장(EMP_WRITE)</li>
 *   <li>GET  /api/attendance/daily-summaries/board?from&amp;to&amp;deptId&amp;includeSub&amp;q — 여러 사원 집계·합계(EMP_READ_ALL)</li>
 *   <li>GET  /api/attendance/daily-summaries/board/export — 같은 범위 CSV, 대상 사원마다 다운로드 로그(EMP_READ_ALL)</li>
 *   <li>POST /api/attendance/daily-summaries/recalculate-bulk — 법인 재직 사원 전체 / 고른 사원 일괄 재계산(EMP_WRITE),
 *       마감 월은 건너뛰고 응답에 적는다</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/attendance/daily-summaries")
@Screen("attendanceClosing") // 근태 마감 > 근무 집계 탭(#249). 다시 계산(POST)은 저장(설계 3.4)
public class WorkHoursController {

    private final WorkHoursService service;
    private final DailySummaryBoardService board;
    private final PrivacyAccessLogger privacyLog;

    public WorkHoursController(WorkHoursService service, DailySummaryBoardService board,
            PrivacyAccessLogger privacyLog) {
        this.service = service;
        this.board = board;
        this.privacyLog = privacyLog;
    }

    public record RecalculateRequest(
            @NotNull(message = "사원(empId)을 보내 주세요") Long empId,
            @NotNull(message = "시작 날짜(from)를 보내 주세요") LocalDate from,
            @NotNull(message = "끝 날짜(to)를 보내 주세요") LocalDate to) {
    }

    /** target: ALL = 기간에 재직한 법인 사원 전체(empIds 무시), SELECTED = empIds 의 사원들. 법인은 세션에서만 꺼낸다. */
    public record BulkRequest(
            @NotNull(message = "대상(target)을 보내 주세요") Target target,
            List<Long> empIds,
            @NotNull(message = "시작 날짜(from)를 보내 주세요") LocalDate from,
            @NotNull(message = "끝 날짜(to)를 보내 주세요") LocalDate to) {
    }

    public enum Target { ALL, SELECTED }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping
    public List<DailyWorkSummaryRow> find(@RequestParam long empId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to, AuthUser user) {
        return service.find(user.enterCd(), empId, from, to);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/recalculate")
    public List<DailyWorkSummaryRow> recalculate(@Valid @RequestBody RecalculateRequest req, AuthUser user) {
        return service.recalculate(user.enterCd(), req.empId(), req.from(), req.to(), user.loginId());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/board")
    public DailySummaryBoardService.Board board(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long deptId,
            @RequestParam(defaultValue = "true") boolean includeSub,
            @RequestParam(required = false) String q, AuthUser user) {
        return board.board(user.enterCd(), from, to, deptId, includeSub, q);
    }

    /** 화면과 같은 범위 CSV. 대상 사원마다 다운로드 로그(로그를 못 남기면 파일도 나가지 않음). 막힌 시도는 DENIED 기록. */
    @RequiresPermission(Permission.EMP_READ_ALL)
    @PrivacyAudit(item = PrivacyAccessLog.Item.EMP_LIST, action = PrivacyAccessLog.Action.DOWNLOAD)
    @GetMapping("/board/export")
    public ResponseEntity<byte[]> export(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) Long deptId,
            @RequestParam(defaultValue = "true") boolean includeSub,
            @RequestParam(required = false) String q, AuthUser user, HttpServletRequest http) {
        DailySummaryBoardService.Export x = board.export(user.enterCd(), from, to, deptId, includeSub, q);
        privacyLog.logEach(user, x.empIds(), PrivacyAccessLog.Item.EMP_LIST, PrivacyAccessLog.Action.DOWNLOAD,
                http.getRequestURI());
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(x.fileName()).build().toString())
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(x.csv().getBytes(StandardCharsets.UTF_8));
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/recalculate-bulk")
    public DailySummaryBoardService.BulkResult recalculateBulk(@Valid @RequestBody BulkRequest req, AuthUser user) {
        List<Long> ids = req.target() == Target.ALL ? null : (req.empIds() == null ? List.of() : req.empIds());
        return board.recalculateBulk(user.enterCd(), ids, req.from(), req.to(), user.loginId());
    }
}
