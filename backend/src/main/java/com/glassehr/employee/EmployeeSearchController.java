package com.glassehr.employee;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.tenant.TenantModules;
import com.glassehr.auth.Screen;
import com.glassehr.employee.EmployeeDtos.EmployeeSummary;
import com.glassehr.org.OrgDeptHist;
import com.glassehr.org.OrgDeptHistRepository;
import com.glassehr.org.OrgDeptService;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 사원 선택 공통 부품(#393)의 서버 검색. 사원이 많은 법인도 쓸 수 있게 이름·사번·부서명으로 서버에서 거르고 나눠 준다.
 * 볼 수 있는 범위는 사원 목록({@code GET /api/employees})과 같다: 근태 실적 기준 담당자이거나
 * {@link AuthUser#canSeeEmployee}(전체·관할 부서·본인). 범위 밖 사원은 검색 결과·건수·ids 조회 어디에도 나오지 않는다.
 *
 * <ul>
 *   <li>GET /api/employees/search?q=&amp;deptId=&amp;includeChildren=true&amp;includeRetired=false&amp;hiredBy=&amp;employedOn=&amp;page=0&amp;size=50</li>
 *   <li>GET /api/employees/search?ids=1,2,3 — 이미 고른 사원의 이름표용(범위 밖 id 는 빠진다)</li>
 * </ul>
 */
@RestController
@RequiresModule(TenantModules.HR)
@RequestMapping("/api/employees/search")
public class EmployeeSearchController {

    static final int DEFAULT_SIZE = 50;
    static final int MAX_SIZE = 200;

    private final EmployeeService service;
    private final OrgDeptHistRepository deptHists;
    private final OrgDeptService org;

    public EmployeeSearchController(EmployeeService service, OrgDeptHistRepository deptHists, OrgDeptService org) {
        this.service = service;
        this.deptHists = deptHists;
        this.org = org;
    }

    /** 검색 결과 한 줄(주소·주민등록번호 없음). 부서명은 오늘 기준 이름. */
    public record Item(long empId, String empNo, String name, Long deptId, String deptName, String jobGradeCode,
            LocalDate hireDate, LocalDate retireDate) {
    }

    /** {@code total} 은 조건에 맞는 볼 수 있는 사원 수, {@code items} 는 그중 page·size 만큼. */
    public record Page(List<Item> items, int total, int page, int size) {
    }

    // 사원 목록(EmployeeController.list)과 같은 화면·권한. 화면마다 고르는 칸이 있어 같은 범위로 연다.
    @GetMapping
    @Screen({"home", "people", "org", "appointments", "retirements"})
    @RequiresPermission({Permission.EMP_READ_ALL, Permission.EMP_READ_DEPT, Permission.EMP_READ_SELF,
            Permission.ATTENDANCE_RECORD_POLICY_ADMIN})
    public Page search(@RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "deptId", required = false) Long deptId,
            @RequestParam(name = "includeChildren", defaultValue = "true") boolean includeChildren,
            @RequestParam(name = "includeRetired", defaultValue = "false") boolean includeRetired,
            @RequestParam(name = "hiredBy", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate hiredBy,
            @RequestParam(name = "employedOn", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate employedOn,
            @RequestParam(name = "ids", required = false) List<Long> ids,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "" + DEFAULT_SIZE) int size,
            AuthUser user) {
        int p = Math.max(0, page);
        int s = Math.min(MAX_SIZE, Math.max(1, size));
        List<OrgDeptHist> depts = deptHists.findEffectiveOn(user.enterCd(), org.today());
        Map<Long, String> names = new HashMap<>();
        for (OrgDeptHist d : depts) {
            names.putIfAbsent(d.getDeptId(), d.getDeptName());
        }
        // ids 로 찾을 때는 퇴직자도 이름표를 보여 줘야 하므로 퇴직자까지 읽는다.
        boolean byIds = ids != null && !ids.isEmpty();
        Predicate<EmployeeSummary> filter = e -> user.has(Permission.ATTENDANCE_RECORD_POLICY_ADMIN)
                || user.canSeeEmployee(e.empId(), e.currentDeptId());
        if (byIds) {
            Set<Long> wanted = new HashSet<>(ids);
            filter = filter.and(e -> wanted.contains(e.empId()));
        } else {
            if (hiredBy != null) {
                filter = filter.and(e -> !e.hireDate().isAfter(hiredBy));
            }
            // 발령일처럼 그날 재직한 사람(입사일 ≤ 기준일 ≤ 퇴직일)만. 과거 날짜면 지금은 퇴직한 사람도 들어간다.
            if (employedOn != null) {
                filter = filter.and(e -> !e.hireDate().isAfter(employedOn)
                        && (e.retireDate() == null || !employedOn.isAfter(e.retireDate())));
            }
            if (deptId != null) {
                Set<Long> scope = includeChildren ? subtree(depts, deptId) : Set.of(deptId);
                filter = filter.and(e -> e.currentDeptId() != null && scope.contains(e.currentDeptId()));
            }
            String needle = q == null ? "" : q.trim().toLowerCase(Locale.ROOT);
            if (!needle.isEmpty()) {
                filter = filter.and(e -> contains(e.name(), needle) || contains(e.empNo(), needle)
                        || (e.currentDeptId() != null && contains(names.get(e.currentDeptId()), needle)));
            }
        }
        List<EmployeeSummary> hits = service.list(user.enterCd(), includeRetired || byIds || employedOn != null)
                .stream().filter(filter).toList();
        List<Item> items = hits.stream().skip((long) p * s).limit(s)
                .map(e -> new Item(e.empId(), e.empNo(), e.name(), e.currentDeptId(),
                        e.currentDeptId() == null ? null : names.get(e.currentDeptId()), e.jobGradeCode(),
                        e.hireDate(), e.retireDate()))
                .toList();
        return new Page(items, hits.size(), p, s);
    }

    private static boolean contains(String text, String needle) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(needle);
    }

    /** 오늘 조직도에서 deptId 와 그 하위 부서. */
    static Set<Long> subtree(Collection<OrgDeptHist> depts, long root) {
        Map<Long, List<Long>> children = new HashMap<>();
        for (OrgDeptHist d : depts) {
            if (d.getParentDeptId() != null) {
                children.computeIfAbsent(d.getParentDeptId(), k -> new java.util.ArrayList<>()).add(d.getDeptId());
            }
        }
        Set<Long> out = new HashSet<>();
        ArrayDeque<Long> todo = new ArrayDeque<>(List.of(root));
        while (!todo.isEmpty()) {
            Long cur = todo.pop();
            if (out.add(cur)) {
                todo.addAll(children.getOrDefault(cur, List.of()));
            }
        }
        return out;
    }
}
