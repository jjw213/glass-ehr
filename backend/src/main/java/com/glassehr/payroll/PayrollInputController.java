package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PayrollInputService.CancelRequest;
import com.glassehr.payroll.PayrollInputService.CollectResult;
import com.glassehr.payroll.PayrollInputService.ManualRequest;
import com.glassehr.payroll.PayrollInputStore.Row;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodService;
import com.glassehr.workperiod.WorkPeriodService.PeriodView;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여 입력 원장 API(#216, docs/common-parts-design.md 3장). 월은 YYYY-MM, 법인은 세션에서만. 급여 월 단계를 다루는
 * 급여 담당 권한(PAYROLL_CLOSE: 관리자·급여)으로 읽고 쓴다.
 * <ul>
 *   <li>GET  /api/payroll-inputs/{month}?empId&amp;includeCancelled — 귀속월 원장(출처·근거·취소 이력)</li>
 *   <li>POST /api/payroll-inputs — 수기 입력·소급 조정(마감된 귀속월이면 409)</li>
 *   <li>POST /api/payroll-inputs/{id}/cancel — 취소(사유 필수, 마감된 귀속월이면 409)</li>
 *   <li>POST /api/payroll-inputs/{month}/comp-leave-expired — 보상휴가 기한 경과 미사용분 반영</li>
 *   <li>POST /api/payroll-inputs/{month}/annual-leave-unused — 연차 미사용 일수 반영(#426)</li>
 * </ul>
 * 근태 연장·야간·휴일 분은 근태 월 마감(REVIEW → CLOSED) 때 자동으로 들어간다.
 * 화면 권한은 급여 입력 원장(payrollInputs, #250). 조회·수기 입력·보상휴가 반영은 HTTP 메서드대로, 취소는 기록을 무효로
 * 만들어 삭제(docs/menu-permission-design.md 3.4). 기능 권한 PAYROLL_CLOSE 는 그대로 함께 검사한다.
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/payroll-inputs")
@Screen("payrollInputs")
public class PayrollInputController {

    private final PayrollInputService service;
    private final WorkPeriodService periods;

    public PayrollInputController(PayrollInputService service, WorkPeriodService periods) {
        this.service = service;
        this.periods = periods;
    }

    /**
     * 귀속월 급여 월 단계(잠금 여부). 작업 흐름 API(/api/work-periods)는 근태 모듈이라, 근태를 구독하지 않은 고객사도
     * 급여 화면이 403 없이 단계를 보게 급여 모듈로 한 번 더 연다(#287). 권한 검사는 서비스가 같은 기준으로 다시 한다.
     */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{month}/period")
    public PeriodView period(@PathVariable String month, AuthUser user) {
        return periods.view(user, WorkPeriodKind.PAYROLL_MONTH, PayrollInputService.month(month));
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/{month}")
    public List<Row> list(@PathVariable String month, @RequestParam(required = false) Long empId,
            @RequestParam(defaultValue = "false") boolean includeCancelled, AuthUser user) {
        return service.list(user, PayrollInputService.month(month), empId, includeCancelled);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Row manual(@RequestBody ManualRequest req, AuthUser user) {
        return service.manual(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payrollInputs", action = ScreenAction.DELETE)
    @PostMapping("/{id:[0-9]+}/cancel")
    public Row cancel(@PathVariable long id, @RequestBody(required = false) CancelRequest req, AuthUser user) {
        return service.cancel(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{month}/comp-leave-expired")
    public CollectResult collectCompLeave(@PathVariable String month, AuthUser user) {
        return service.collectExpiredCompLeave(user, PayrollInputService.month(month));
    }

    /** 연차 미사용 일수 반영(#426): 소멸 연차(제61조 촉진 완료분 제외)·퇴직 잔여 연차. */
    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping("/{month}/annual-leave-unused")
    public PayrollInputService.AnnualLeaveCollectResult collectAnnualLeave(@PathVariable String month,
            AuthUser user) {
        return service.collectAnnualLeaveUnused(user, PayrollInputService.month(month));
    }
}
