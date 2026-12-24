package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.BlockedDuringSupport;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.payroll.PayItemService.NontaxLimit;
import com.glassehr.payroll.PayItemService.SaveRequest;
import com.glassehr.payroll.PayItemStore.Row;
import com.glassehr.tenant.TenantModules;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 급여관리 &gt; 급여항목 관리 API(#297). 법인은 세션에서만. 급여 담당 권한(PAYROLL_CLOSE: 관리자·급여)으로 읽고 쓴다.
 * <ul>
 *   <li>GET    /api/pay-items — 모든 버전(코드·적용 시작일 순). 급여 입력 원장 화면도 항목 고르기에 읽는다.</li>
 *   <li>GET    /api/pay-items/nontax-kinds?asOf=YYYY-MM-DD — 비과세 종류와 기준일 한도(legal_rate)</li>
 *   <li>POST   /api/pay-items — 새 코드 또는 같은 코드의 새 적용 기간</li>
 *   <li>PUT    /api/pay-items/{id} — 버전 수정(코드는 바꿀 수 없음)</li>
 *   <li>DELETE /api/pay-items/{id} — 버전 삭제(원장이 쓰는 귀속월을 빼면 409)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.PAYROLL)
@RequestMapping("/api/pay-items")
@Screen("payItems")
public class PayItemController {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PayItemService service;

    public PayItemController(PayItemService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @Screen({"payItems", "payrollInputs"})
    @GetMapping
    public List<Row> list(AuthUser user) {
        return service.list(user);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @GetMapping("/nontax-kinds")
    public List<NontaxLimit> nontaxKinds(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate asOf) {
        return service.nontaxKinds(asOf == null ? LocalDate.now(SEOUL) : asOf);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Row create(@RequestBody SaveRequest req, AuthUser user) {
        return service.create(user, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @PutMapping("/{id:[0-9]+}")
    public Row update(@PathVariable long id, @RequestBody SaveRequest req, AuthUser user) {
        return service.update(user, id, req);
    }

    @RequiresPermission(Permission.PAYROLL_CLOSE)
    @BlockedDuringSupport
    @Screen(value = "payItems", action = ScreenAction.DELETE)
    @DeleteMapping("/{id:[0-9]+}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id, AuthUser user) {
        service.delete(user, id);
    }
}
