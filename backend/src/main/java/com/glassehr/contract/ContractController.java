package com.glassehr.contract;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.tenant.TenantModules;
import com.glassehr.contract.ContractDtos.AlertRow;
import com.glassehr.contract.ContractDtos.ContractRequest;
import com.glassehr.contract.ContractDtos.ContractView;
import com.glassehr.contract.ContractDtos.DeliveryRequest;
import com.glassehr.contract.ContractDtos.UndeliveredRow;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 근로계약 API. 등록·수정 응답의 {@code missingTerms}가 명시사항 누락 경고다(비어 있으면 누락 없음).
 * <ul>
 *   <li>GET  /api/employees/{empId}/contracts — 사원의 계약 이력(시작일 순)</li>
 *   <li>POST /api/employees/{empId}/contracts — 계약 등록</li>
 *   <li>GET  /api/contracts/{contractId} — 계약 1건</li>
 *   <li>PUT  /api/contracts/{contractId} — 계약 수정(서면 교부 전만)</li>
 *   <li>POST /api/contracts/{contractId}/delivery — 서면 교부일 기록</li>
 *   <li>GET  /api/contracts/undelivered — 서면 미교부 계약 목록</li>
 *   <li>GET  /api/contracts/alerts?asOf=YYYY-MM-DD — 계약 만료·기간제 사용기간 알림</li>
 * </ul>
 * 계약을 지우는 API는 두지 않는다(근로기준법 제42조 보존).
 * <p>권한(#19): 계약에는 임금 등 개인정보가 있어 조회는 전체 사원 조회 권한(관리자·인사·급여)만,
 * 등록·수정·교부 기록은 사원 쓰기 권한(관리자·인사)만 허용한다. 부서장·본인 조회는 아직 열지 않는다
 * (부서 범위 검사와 함께 후속 이슈에서 연다).
 * <p>법인(#124)은 로그인 세션의 현재 법인으로만 정한다. 다른 법인 사원·계약 ID 는 404.
 */
@RestController
@RequiresModule(TenantModules.HR)
// 근로계약은 인사정보 화면의 사원 상세에서 다룬다(#252).
@Screen("people")
public class ContractController {

    private final ContractService service;

    public ContractController(ContractService service) {
        this.service = service;
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/employees/{empId}/contracts")
    public List<ContractView> list(@PathVariable long empId, AuthUser user) {
        return service.list(user.enterCd(), empId);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/employees/{empId}/contracts")
    @ResponseStatus(HttpStatus.CREATED)
    public ContractView create(@PathVariable long empId, @Valid @RequestBody ContractRequest req, AuthUser user) {
        return service.create(user.enterCd(), empId, req);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/contracts/{contractId}")
    public ContractView get(@PathVariable long contractId, AuthUser user) {
        return service.get(user.enterCd(), contractId);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PutMapping("/api/contracts/{contractId}")
    public ContractView update(@PathVariable long contractId, @Valid @RequestBody ContractRequest req,
            AuthUser user) {
        return service.update(user.enterCd(), contractId, req);
    }

    @RequiresPermission(Permission.EMP_WRITE)
    @PostMapping("/api/contracts/{contractId}/delivery")
    public ContractView recordDelivery(@PathVariable long contractId, @Valid @RequestBody DeliveryRequest req,
            AuthUser user) {
        return service.recordDelivery(user.enterCd(), contractId, req);
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/contracts/undelivered")
    public List<UndeliveredRow> undelivered(AuthUser user) {
        return service.undelivered(user.enterCd());
    }

    @RequiresPermission(Permission.EMP_READ_ALL)
    @GetMapping("/api/contracts/alerts")
    public List<AlertRow> alerts(@RequestParam(name = "asOf", required = false) LocalDate asOf, AuthUser user) {
        return service.alerts(user.enterCd(), asOf);
    }
}
