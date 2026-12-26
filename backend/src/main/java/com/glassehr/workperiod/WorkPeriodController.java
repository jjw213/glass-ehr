package com.glassehr.workperiod;

import com.glassehr.approval.ApprovalException;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.FinalCloseWrite;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.PeriodCorrectionService.Resolution;
import com.glassehr.workperiod.WorkPeriodScheduleService.ScheduleRequest;
import com.glassehr.workperiod.WorkPeriodScheduleService.ScheduleView;
import com.glassehr.workperiod.WorkPeriodService.PeriodView;
import com.glassehr.workperiod.WorkPeriodStore.CorrectionRow;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 작업 흐름·마감 API(#219, docs/common-parts-design.md 5장). 종류는 경로({@link WorkPeriodKind} 이름), 월은 YYYY-MM.
 * 법인은 세션에서만 꺼낸다. 종류별 권한은 서비스가 다시 본다(근태·급여 권한이 다름).
 * 모듈은 근태: 설계 5장의 첫 사용처가 근태 월 마감이고, 급여 월 계산도 그 월 근태 마감이 먼저다(5.1).
 */
@RestController
@RequiresModule(TenantModules.ATTENDANCE)
@RequestMapping("/api/work-periods")
// 근태 마감(근태 작업 흐름·수정 요청 처리)과 급여 입력 원장(급여 작업 흐름)이 같이 쓴다(#252).
@Screen({"attendanceClosing", "payrollInputs"})
public class WorkPeriodController {

    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "REJECTED", "WITHDRAWN", "RESOLVED");

    private final WorkPeriodService periods;
    private final PeriodCorrectionService corrections;
    private final WorkPeriodScheduleService schedules;

    public WorkPeriodController(WorkPeriodService periods, PeriodCorrectionService corrections,
            WorkPeriodScheduleService schedules) {
        this.periods = periods;
        this.corrections = corrections;
        this.schedules = schedules;
    }

    public record StageRequest(String from, String reason) {
    }

    public record CorrectionRequest(String content) {
    }

    public record ResolveRequest(Resolution resolution, String note) {
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.ATTENDANCE_CLOSE_REVERT, Permission.PAYROLL_CLOSE,
            Permission.PAYROLL_CLOSE_REVERT})
    @GetMapping("/{kind}/{month}")
    public PeriodView get(@PathVariable String kind, @PathVariable String month, AuthUser user) {
        return periods.view(user, kind(kind), month(month));
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.PAYROLL_CLOSE})
    @BlockedDuringSupport
    @FinalCloseWrite // 근태만 중간 해지(#430): 읽기 전용 기간에도 종료일이 속한 달까지 마감(서비스가 달을 본다)
    @PostMapping("/{kind}/{month}/advance")
    public PeriodView advance(@PathVariable String kind, @PathVariable String month,
            @RequestBody StageRequest req, AuthUser user) {
        return periods.advance(user, kind(kind), month(month), req.from());
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE_REVERT, Permission.PAYROLL_CLOSE_REVERT})
    @BlockedDuringSupport
    @FinalCloseWrite
    @PostMapping("/{kind}/{month}/revert")
    public PeriodView revert(@PathVariable String kind, @PathVariable String month,
            @RequestBody StageRequest req, AuthUser user) {
        return periods.revert(user, kind(kind), month(month), req.from(), req.reason());
    }

    /** 법인 마감 기간(검토 시작일·마감일·자동 진행, #220). month(YYYY-MM)를 주면 그 귀속월의 기한 날짜도 준다. */
    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.ATTENDANCE_CLOSE_REVERT, Permission.PAYROLL_CLOSE,
            Permission.PAYROLL_CLOSE_REVERT})
    @GetMapping("/{kind}/schedule")
    public ScheduleView schedule(@PathVariable String kind, @RequestParam(required = false) String month,
            AuthUser user) {
        return schedules.view(user, kind(kind), month == null ? null : month(month));
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.PAYROLL_CLOSE})
    @BlockedDuringSupport
    @PutMapping("/{kind}/schedule")
    public ScheduleView saveSchedule(@PathVariable String kind, @RequestBody ScheduleRequest req, AuthUser user) {
        return schedules.save(user, kind(kind), req);
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.PAYROLL_CLOSE})
    @BlockedDuringSupport
    @DeleteMapping("/{kind}/schedule")
    public ScheduleView deleteSchedule(@PathVariable String kind, AuthUser user) {
        return schedules.delete(user, kind(kind));
    }

    /** 마감 후 수정 요청 — 사원·담당자 누구나(본인 사원으로 결재를 올린다). */
    @RequiresPermission
    @Screen({"attendanceClosing", "payrollInputs", "attendance", "attendanceStatus"})
    @PostMapping("/{kind}/{month}/corrections")
    public CorrectionRow requestCorrection(@PathVariable String kind, @PathVariable String month,
            @RequestBody CorrectionRequest req, AuthUser user) {
        return corrections.submit(user, kind(kind), month(month), req.content());
    }

    /** 담당자 작업 목록(처리 권한이 있는 종류만). */
    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.PAYROLL_CLOSE})
    @GetMapping("/corrections")
    public List<CorrectionRow> listCorrections(@RequestParam(required = false) String status, AuthUser user) {
        if (status != null && !STATUSES.contains(status)) {
            throw WorkPeriodException.badRequest("상태는 " + STATUSES + " 중 하나예요");
        }
        return corrections.list(user, status);
    }

    @RequiresPermission({Permission.ATTENDANCE_CLOSE, Permission.PAYROLL_CLOSE})
    @BlockedDuringSupport
    @PostMapping("/corrections/{id}/resolve")
    public CorrectionRow resolve(@PathVariable long id, @RequestBody ResolveRequest req, AuthUser user) {
        return corrections.resolve(user, id, req.resolution(), req.note());
    }

    /** 결재선이 없을 때(422) 등 결재 제출 오류. */
    @ExceptionHandler(ApprovalException.class)
    ResponseEntity<Map<String, Object>> approval(ApprovalException e) {
        return ResponseEntity.status(e.status()).body(Map.of("error", e.getMessage()));
    }

    private static WorkPeriodKind kind(String s) {
        try {
            return WorkPeriodKind.valueOf(s);
        } catch (IllegalArgumentException e) {
            throw WorkPeriodException.badRequest("작업 종류는 ATTENDANCE_MONTH 또는 PAYROLL_MONTH 예요");
        }
    }

    private static YearMonth month(String s) {
        try {
            return YearMonth.parse(s);
        } catch (DateTimeParseException e) {
            throw WorkPeriodException.badRequest("월은 YYYY-MM 형식으로 보내 주세요");
        }
    }
}
