package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.LeaveGrantMapper.EntryRow;
import com.glassehr.attendance.LeaveGrantService.Balance;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 직원별 회사 휴가 부여·잔여 목록(#344). 법인은 세션({@link AuthUser#enterCd()})에서만 꺼낸다.
 * 원장 계산은 {@link LeaveGrantService#balances} 를 그대로 쓴다: 부여 = 발생+조정, 잔여 = 소멸분을 뺀 남은 일수.
 * 결재 중 신청(COMPANY·UNPAID, IN_PROGRESS)은 잔여에서 빼지 않고 따로 보여 준다(원장 상세와 같은 기준).
 */
@Service
public class LeaveLedgerSummaryService {

    static final int DEFAULT_PAGE_SIZE = 50;
    static final int MAX_PAGE_SIZE = 200;
    /** 재직 상태 조건 기본값: 퇴직이 아닌 사원(재직·휴직). */
    static final String EMPLOYED = "EMPLOYED";
    static final String ALL = "ALL";
    private static final Set<String> STATUSES = Set.of(EMPLOYED, ALL, "ACTIVE", "ON_LEAVE", "RETIRED");

    private final LeaveGrantMapper mapper;
    private final EmployeeRepository employees;
    private final LeaveRequestRepository requests;
    private final OrgDeptService org;

    public LeaveLedgerSummaryService(LeaveGrantMapper mapper, EmployeeRepository employees,
            LeaveRequestRepository requests, OrgDeptService org) {
        this.mapper = mapper;
        this.employees = employees;
        this.requests = requests;
        this.org = org;
    }

    /** status: EMPLOYED(기본)·ACTIVE·ON_LEAVE·RETIRED·ALL. deptId 는 하위 부서 포함. q 는 이름·사번. */
    public record SummaryQuery(String leaveTypeCode, Long deptId, String status, String q, int page, int size) {
    }

    /** 휴가 종류 하나의 합계. 일수는 원장과 같은 분수 문자열("1/2"). */
    public record TypeSummary(String leaveTypeCode, String granted, String used, String remaining, String pending) {
    }

    public record SummaryRow(long empId, String empNo, String empName, Long deptId, String deptName,
            String empStatus, List<TypeSummary> leaves) {
    }

    public record SummaryPage(List<SummaryRow> rows, int total, int page, int size) {
    }

    @Transactional(readOnly = true)
    public SummaryPage summary(AuthUser user, SummaryQuery query) {
        String enterCd = user.enterCd();
        String status = blankToNull(query.status()) == null ? EMPLOYED : query.status().strip().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(status)) {
            throw AttendanceException.badRequest("재직 상태 조건이 올바르지 않아요");
        }
        String type = blankToNull(query.leaveTypeCode());
        String needle = blankToNull(query.q()) == null ? null : query.q().strip().toLowerCase(Locale.ROOT);

        OrgTree tree = org.tree(enterCd, org.today());
        Map<Long, String> deptNames = new HashMap<>();
        collectNames(tree.roots(), deptNames);
        Set<Long> depts = query.deptId() == null ? null : subtree(tree.roots(), query.deptId());

        List<Employee> hit = employees.findByEnterCdOrderByEmpNoAsc(enterCd).stream()
                .filter(e -> matchesStatus(e.getEmpStatus(), status))
                .filter(e -> depts == null || (e.getCurrentDeptId() != null && depts.contains(e.getCurrentDeptId())))
                .filter(e -> needle == null || contains(e.getName(), needle) || contains(e.getEmpNo(), needle))
                .toList();
        int size = query.size() <= 0 ? DEFAULT_PAGE_SIZE : Math.min(query.size(), MAX_PAGE_SIZE);
        int page = Math.max(query.page(), 0);
        int from = (int) Math.min((long) page * size, hit.size());
        List<Employee> slice = hit.subList(from, Math.min(from + size, hit.size()));
        if (slice.isEmpty()) {
            return new SummaryPage(List.of(), hit.size(), page, size);
        }

        Set<Long> ids = new HashSet<>();
        slice.forEach(e -> ids.add(e.getEmpId()));
        Map<Long, List<EntryRow>> byEmp = new HashMap<>();
        for (EntryRow r : mapper.findCorpEntries(enterCd, type)) {
            if (ids.contains(r.empId)) {
                byEmp.computeIfAbsent(r.empId, k -> new ArrayList<>()).add(r);
            }
        }
        Map<Long, Map<String, LeaveDays>> pending = new HashMap<>();
        for (LeaveRequest r : requests.findByEnterCdAndStatusAndProcessTypeIn(enterCd, LeaveRequest.Status.IN_PROGRESS,
                List.of(LeaveRequest.ProcessType.COMPANY, LeaveRequest.ProcessType.UNPAID))) {
            if (!ids.contains(r.getEmpId()) || (type != null && !type.equals(r.getLeaveTypeCode()))) {
                continue;
            }
            pending.computeIfAbsent(r.getEmpId(), k -> new HashMap<>())
                    .merge(r.getLeaveTypeCode(), new LeaveDays(r.getDaysNum(), r.getDaysDen()), LeaveDays::plus);
        }

        List<SummaryRow> rows = new ArrayList<>();
        for (Employee e : slice) {
            rows.add(new SummaryRow(e.getEmpId(), e.getEmpNo(), e.getName(), e.getCurrentDeptId(),
                    e.getCurrentDeptId() == null ? null : deptNames.get(e.getCurrentDeptId()), e.getEmpStatus(),
                    types(byEmp.getOrDefault(e.getEmpId(), List.of()),
                            pending.getOrDefault(e.getEmpId(), Map.of()))));
        }
        return new SummaryPage(rows, hit.size(), page, size);
    }

    /** 종류별 합계(코드 순). 원장 행이 없어도 결재 중 신청이 있으면 그 종류를 보여 준다. */
    static List<TypeSummary> types(List<EntryRow> entries, Map<String, LeaveDays> pending) {
        Map<String, LeaveDays[]> sums = new TreeMap<>();
        for (Balance b : LeaveGrantService.balances(entries).values()) {
            LeaveDays[] s = sums.computeIfAbsent(b.grant.leaveTypeCode, k -> zeros());
            s[0] = s[0].plus(b.granted());
            s[1] = s[1].plus(b.used);
            s[2] = s[2].plus(b.usable());
        }
        pending.keySet().forEach(k -> sums.computeIfAbsent(k, x -> zeros()));
        List<TypeSummary> out = new ArrayList<>();
        sums.forEach((code, s) -> out.add(new TypeSummary(code, s[0].toString(), s[1].toString(), s[2].toString(),
                pending.getOrDefault(code, LeaveDays.ZERO).toString())));
        return out;
    }

    private static LeaveDays[] zeros() {
        return new LeaveDays[] {LeaveDays.ZERO, LeaveDays.ZERO, LeaveDays.ZERO};
    }

    private static boolean matchesStatus(String empStatus, String status) {
        return switch (status) {
            case ALL -> true;
            case EMPLOYED -> !"RETIRED".equals(empStatus);
            default -> status.equals(empStatus);
        };
    }

    private static Set<Long> subtree(List<DeptNode> nodes, long deptId) {
        for (DeptNode n : nodes) {
            if (n.deptId() == deptId) {
                Set<Long> out = new HashSet<>();
                collectIds(n, out);
                return out;
            }
            Set<Long> found = subtree(n.children(), deptId);
            if (!found.isEmpty()) {
                return found;
            }
        }
        return Set.of();
    }

    private static void collectIds(DeptNode n, Set<Long> out) {
        out.add(n.deptId());
        n.children().forEach(c -> collectIds(c, out));
    }

    private static void collectNames(List<DeptNode> nodes, Map<Long, String> out) {
        for (DeptNode n : nodes) {
            out.put(n.deptId(), n.name());
            collectNames(n.children(), out);
        }
    }

    private static boolean contains(String s, String needle) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
