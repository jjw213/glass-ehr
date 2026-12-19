package com.glassehr.org;

import com.glassehr.org.OrgDtos.DeptChangeRequest;
import com.glassehr.org.OrgDtos.DeptCloseRequest;
import com.glassehr.org.OrgDtos.DeptCreateRequest;
import com.glassehr.org.OrgDtos.DeptView;
import com.glassehr.org.OrgDtos.OrgTree;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.tenant.TenantModules;
import jakarta.validation.Valid;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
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
 * 조직(부서) API.
 * <ul>
 *   <li>GET  /api/org/tree?date=YYYY-MM-DD — 기준일 조직 트리(date 생략 시 서울 기준 오늘)</li>
 *   <li>POST /api/org/depts — 부서 신설</li>
 *   <li>PUT  /api/org/depts/{deptId} — 부서 변경(이름·상위부서·부서장·정렬순서, 적용일부터)</li>
 *   <li>POST /api/org/depts/{deptId}/close — 부서 폐지(폐지일부터)</li>
 * </ul>
 * 이력을 지우는 API는 두지 않는다(이력은 추가로만 쌓음). 조회는 로그인 사용자 모두, 쓰기는 ORG_WRITE 권한(인사담당·관리자, #19).
 * 모두 세션의 현재 법인 조직만 다룬다(#122). 다른 법인의 부서 ID 는 404, 다른 법인 부서를 상위부서로 지정하면 400.
 */
@RestController
@RequiresModule(TenantModules.HR)
@RequestMapping("/api/org")
@Screen("org")
public class OrgController {

    private final OrgDeptService service;

    public OrgController(OrgDeptService service) {
        this.service = service;
    }

    /** 부트스트랩이 늘 부르는 조직도(설계 5.1): home 을 포함한 여러 화면이라 사실상 항상 허용. */
    @GetMapping("/tree")
    @Screen({"home", "people", "org", "appointments", "retirements"})
    @RequiresPermission
    public OrgTree tree(@RequestParam(name = "date", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date, AuthUser user) {
        return service.tree(user.enterCd(), date != null ? date : service.today());
    }

    @PostMapping("/depts")
    @ResponseStatus(HttpStatus.CREATED)
    @RequiresPermission(Permission.ORG_WRITE)
    public DeptView create(@Valid @RequestBody DeptCreateRequest req, AuthUser user) {
        return service.create(user.enterCd(), req);
    }

    @PutMapping("/depts/{deptId}")
    @RequiresPermission(Permission.ORG_WRITE)
    public DeptView change(@PathVariable long deptId, @Valid @RequestBody DeptChangeRequest req, AuthUser user) {
        return service.change(user.enterCd(), deptId, req);
    }

    /** 부서 폐지는 기록을 무효로 만들어 삭제 동작(설계 3.4). */
    @PostMapping("/depts/{deptId}/close")
    @Screen(value = "org", action = ScreenAction.DELETE)
    @RequiresPermission(Permission.ORG_WRITE)
    public DeptView close(@PathVariable long deptId, @Valid @RequestBody DeptCloseRequest req, AuthUser user) {
        return service.close(user.enterCd(), deptId, req);
    }
}
