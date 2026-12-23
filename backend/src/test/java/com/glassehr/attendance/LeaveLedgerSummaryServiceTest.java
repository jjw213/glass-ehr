package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.LeaveGrantMapper.EntryRow;
import com.glassehr.attendance.LeaveLedgerSummaryService.SummaryPage;
import com.glassehr.attendance.LeaveLedgerSummaryService.SummaryQuery;
import com.glassehr.attendance.LeaveLedgerSummaryService.SummaryRow;
import com.glassehr.attendance.LeaveLedgerSummaryService.TypeSummary;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 직원별 회사 휴가 부여·잔여 목록(#344). */
class LeaveLedgerSummaryServiceTest {

    private static final String A = "A01";
    private static final String B = "B01";
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 23);

    private final LeaveGrantMapper mapper = mock(LeaveGrantMapper.class);
    private final EmployeeRepository employees = mock(EmployeeRepository.class);
    private final LeaveRequestRepository requests = mock(LeaveRequestRepository.class);
    private final OrgDeptService org = mock(OrgDeptService.class);
    private final LeaveLedgerSummaryService service = new LeaveLedgerSummaryService(mapper, employees, requests, org);
    private final AuthUser adminA = user(A);
    private long seq = 1;

    private static AuthUser user(String enterCd) {
        return new AuthUser("T001", enterCd, enterCd, "hr1", 1L, Set.of(), Set.of(Permission.LEAVE_GRANT_MANAGE),
                Set.of(), "127.0.0.1");
    }

    @BeforeEach
    void setUp() {
        DeptNode dev = new DeptNode(11, "D11", "개발팀", 10L, null, 1, null, null, List.of());
        DeptNode hq = new DeptNode(10, "D10", "본부", null, null, 1, null, null, List.of(dev));
        DeptNode sales = new DeptNode(20, "D20", "영업팀", null, null, 2, null, null, List.of());
        when(org.today()).thenReturn(TODAY);
        when(org.tree(A, TODAY)).thenReturn(new OrgTree(TODAY, List.of(hq, sales)));
        when(org.tree(B, TODAY)).thenReturn(new OrgTree(TODAY, List.of()));
        List<Employee> empsA = List.of(
                emp(1, "E001", "김가짜", 11L, "ACTIVE"),
                emp(2, "E002", "이가짜", 20L, "ON_LEAVE"),
                emp(3, "E003", "박가짜", 10L, "RETIRED"));
        List<Employee> empsB = List.of(emp(9, "X009", "다른법인", null, "ACTIVE"));
        when(employees.findByEnterCdOrderByEmpNoAsc(A)).thenReturn(empsA);
        when(employees.findByEnterCdOrderByEmpNoAsc(B)).thenReturn(empsB);

        List<EntryRow> a = new ArrayList<>();
        EntryRow g1 = entry(1, "REFRESH", "GRANT", "RULE", null, 5, 1);
        a.add(g1);
        a.add(entry(1, "REFRESH", "USE", "LEAVE", g1.entryId, 1, 2));
        a.add(entry(1, "REFRESH", "ADJUST", "MANUAL", g1.entryId, 1, 1));
        EntryRow g2 = entry(1, "REFRESH", "GRANT", "MANUAL", null, 2, 1);
        a.add(g2);
        a.add(entry(1, "REFRESH", "EXPIRE", "BATCH", g2.entryId, 2, 1));
        a.add(entry(2, "SUMMER", "GRANT", "IMPORT", null, 3, 1));
        when(mapper.findEntriesByEmpIds(eq(A), any(), any())).thenReturn(a);
        List<EntryRow> b = List.of(entry(9, "REFRESH", "GRANT", "RULE", null, 9, 1));
        when(mapper.findEntriesByEmpIds(eq(B), any(), any())).thenReturn(b);

        LeaveRequest pending = mock(LeaveRequest.class);
        when(pending.getEmpId()).thenReturn(1L);
        when(pending.getLeaveTypeCode()).thenReturn("REFRESH");
        when(pending.getDaysNum()).thenReturn(1L);
        when(pending.getDaysDen()).thenReturn(1L);
        when(requests.findByEnterCdAndEmpIdInAndStatusAndProcessTypeIn(eq(A), any(), eq(LeaveRequest.Status.IN_PROGRESS), any()))
                .thenReturn(List.of(pending));
    }

    private static Employee emp(long id, String no, String name, Long dept, String status) {
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(id);
        when(e.getEmpNo()).thenReturn(no);
        when(e.getName()).thenReturn(name);
        when(e.getCurrentDeptId()).thenReturn(dept);
        when(e.getEmpStatus()).thenReturn(status);
        return e;
    }

    private EntryRow entry(long empId, String code, String type, String source, Long grantId, long num, long den) {
        EntryRow r = new EntryRow();
        r.entryId = seq++;
        r.empId = empId;
        r.leaveTypeCode = code;
        r.entryType = type;
        r.source = source;
        r.grantId = grantId;
        r.entryDate = LocalDate.of(2026, 3, 1);
        r.daysNum = num;
        r.daysDen = den;
        return r;
    }

    private SummaryPage summary(SummaryQuery q) {
        return service.summary(adminA, q);
    }

    @Test
    void 기본은_재직_휴직_사원이고_종류별_부여_사용_잔여_결재중을_보여준다() {
        SummaryPage p = summary(new SummaryQuery(null, null, null, null, 0, 0));
        assertThat(p.total()).isEqualTo(2);
        assertThat(p.size()).isEqualTo(50);
        assertThat(p.rows()).extracting(SummaryRow::empNo).containsExactly("E001", "E002");
        SummaryRow kim = p.rows().get(0);
        assertThat(kim.deptName()).isEqualTo("개발팀");
        // 부여 5+조정1 + 2(소멸) = 8, 사용 1/2, 잔여 = 6-1/2(소멸분 2 제외) = 11/2, 결재 중 1은 따로
        assertThat(kim.leaves()).containsExactly(new TypeSummary("REFRESH", "8", "1/2", "11/2", "1"));
        assertThat(p.rows().get(1).leaves()).containsExactly(new TypeSummary("SUMMER", "3", "0", "3", "0"));
    }

    @Test
    void 부서는_하위_부서를_포함하고_이름_사번으로_찾는다() {
        assertThat(summary(new SummaryQuery(null, 10L, "ALL", null, 0, 50)).rows())
                .extracting(SummaryRow::empNo).containsExactly("E001", "E003");
        assertThat(summary(new SummaryQuery(null, null, "ALL", "e002", 0, 50)).rows())
                .extracting(SummaryRow::empName).containsExactly("이가짜");
        assertThat(summary(new SummaryQuery(null, null, "RETIRED", "박", 0, 50)).rows())
                .extracting(SummaryRow::empNo).containsExactly("E003");
    }

    @Test
    void 휴가_종류를_넘기면_그_종류만_원장에서_읽는다() {
        summary(new SummaryQuery("SUMMER", null, null, null, 0, 50));
        verify(mapper).findEntriesByEmpIds(A, Set.of(1L, 2L), "SUMMER");
        summary(new SummaryQuery(" ", null, null, null, 0, 50));
        verify(mapper).findEntriesByEmpIds(eq(A), any(), isNull());
    }

    @Test
    void 페이지를_자르고_빈_페이지면_원장을_읽지_않는다() {
        SummaryPage p = summary(new SummaryQuery(null, null, "ALL", null, 1, 2));
        assertThat(p.total()).isEqualTo(3);
        assertThat(p.rows()).extracting(SummaryRow::empNo).containsExactly("E003");
        verify(mapper).findEntriesByEmpIds(A, Set.of(3L), null);
        verify(requests).findByEnterCdAndEmpIdInAndStatusAndProcessTypeIn(A, Set.of(3L),
                LeaveRequest.Status.IN_PROGRESS, List.of(LeaveRequest.ProcessType.COMPANY, LeaveRequest.ProcessType.UNPAID));
        SummaryPage empty = summary(new SummaryQuery(null, null, "ALL", null, 5, 2));
        assertThat(empty.rows()).isEmpty();
        assertThat(empty.total()).isEqualTo(3);
        verifyNoMoreInteractions(mapper, requests);
    }

    @Test
    void 다른_법인_데이터는_나오지_않는다() {
        SummaryPage a = summary(new SummaryQuery(null, null, "ALL", null, 0, 50));
        assertThat(a.rows()).extracting(SummaryRow::empNo).doesNotContain("X009");
        verify(employees, never()).findByEnterCdOrderByEmpNoAsc(B);
        verify(mapper, never()).findEntriesByEmpIds(eq(B), any(), any());
        verify(mapper, never()).findEntriesByEmpIds(eq(B), any(), anyString());

        SummaryPage b = service.summary(user(B), new SummaryQuery(null, null, null, null, 0, 50));
        assertThat(b.rows()).extracting(SummaryRow::empNo).containsExactly("X009");
        assertThat(b.rows().get(0).leaves()).containsExactly(new TypeSummary("REFRESH", "9", "0", "9", "0"));
    }

    @Test
    void 잘못된_재직_상태는_400() {
        assertThatThrownBy(() -> summary(new SummaryQuery(null, null, "GONE", null, 0, 50)))
                .isInstanceOf(AttendanceException.class);
    }
}
