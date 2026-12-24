package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.TestAuth;
import com.glassehr.employee.EmployeeDtos.EmployeeSummary;
import com.glassehr.org.OrgDeptHist;
import com.glassehr.org.OrgDeptHistRepository;
import com.glassehr.org.OrgDeptService;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 사원 선택 부품 검색 API(#393). 가짜 사원 1,000명. 부서장(head1, 관할 10·11)에게 범위 밖 사원이 안 보이는지,
 * 50명씩 나눠 주는지, 이름·사번·부서명 검색을 본다. 기본 요청자는 인사담당(hr1, 전체 조회).
 */
@WebMvcTest(EmployeeSearchController.class)
@Import(TestAuth.class)
class EmployeeSearchControllerTest {

    private static final LocalDate TODAY = LocalDate.of(2099, 1, 31);
    private static final LocalDate HIRE = LocalDate.of(2090, 3, 2);

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private EmployeeService service;

    @MockitoBean
    private OrgDeptHistRepository deptHists;

    @MockitoBean
    private OrgDeptService orgService;

    private static OrgDeptHist dept(long id, String name, Long parent) {
        OrgDeptHist d = mock(OrgDeptHist.class);
        when(d.getDeptId()).thenReturn(id);
        when(d.getDeptName()).thenReturn(name);
        when(d.getParentDeptId()).thenReturn(parent);
        return d;
    }

    @BeforeEach
    void setUp() {
        when(orgService.today()).thenReturn(TODAY);
        List<OrgDeptHist> depts = List.of(dept(1, "가짜본사", null), dept(10, "가짜개발팀", 1L),
                dept(11, "가짜개발1파트", 10L), dept(20, "가짜영업팀", 1L));
        when(deptHists.findEffectiveOn("C001", TODAY)).thenReturn(depts);
        // 1~1000번 사원: 4개 부서에 돌아가며 둔다(10·11·20·1).
        long[] deptOf = {10, 11, 20, 1};
        List<EmployeeSummary> all = new ArrayList<>();
        for (int i = 1; i <= 1000; i++) {
            all.add(new EmployeeSummary(i, "E%04d".formatted(i), "가짜사원" + i, deptOf[(i - 1) % 4], "STAFF", null,
                    "REGULAR", HIRE, null));
        }
        when(service.list(eq("C001"), anyBoolean())).thenReturn(all);
    }

    @Test
    void 사원_1000명도_50명씩_나눠_준다() throws Exception {
        mvc.perform(get("/api/employees/search"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1000))
                .andExpect(jsonPath("$.size").value(50))
                .andExpect(jsonPath("$.items.length()").value(50))
                .andExpect(jsonPath("$.items[0].empNo").value("E0001"))
                .andExpect(jsonPath("$.items[0].deptName").value("가짜개발팀"));
        mvc.perform(get("/api/employees/search").param("page", "19"))
                .andExpect(jsonPath("$.items.length()").value(50))
                .andExpect(jsonPath("$.items[49].empNo").value("E1000"));
        mvc.perform(get("/api/employees/search").param("size", "9999"))
                .andExpect(jsonPath("$.size").value(200));
    }

    @Test
    void 이름_사번_부서명으로_찾는다() throws Exception {
        mvc.perform(get("/api/employees/search").param("q", "가짜사원999"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].empId").value(999));
        mvc.perform(get("/api/employees/search").param("q", "e0012"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].name").value("가짜사원12"));
        mvc.perform(get("/api/employees/search").param("q", "영업"))
                .andExpect(jsonPath("$.total").value(250));
    }

    @Test
    void 부서를_고르면_하위_부서까지() throws Exception {
        mvc.perform(get("/api/employees/search").param("deptId", "10"))
                .andExpect(jsonPath("$.total").value(500));
        mvc.perform(get("/api/employees/search").param("deptId", "10").param("includeChildren", "false"))
                .andExpect(jsonPath("$.total").value(250));
    }

    @Test
    void 부서장에게는_관할_부서_밖_사원이_보이지_않는다() throws Exception {
        // 관할 10·11 부서 500명 + 본인(7번, 영업팀).
        String body = mvc.perform(get("/api/employees/search").header("X-Actor-Id", "head1").param("size", "200"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(501))
                .andExpect(jsonPath("$.items[?(@.deptId == 20)].empId").value(org.hamcrest.Matchers.contains(7)))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("가짜본사");
        // 검색·부서 지정·ids 로도 범위 밖 사원은 안 나온다(3번은 영업팀, 4번은 본사).
        mvc.perform(get("/api/employees/search").header("X-Actor-Id", "head1").param("q", "가짜사원3"))
                .andExpect(jsonPath("$.items[?(@.empId == 3)]").isEmpty());
        mvc.perform(get("/api/employees/search").header("X-Actor-Id", "head1").param("deptId", "20"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].empId").value(7));
        mvc.perform(get("/api/employees/search").header("X-Actor-Id", "head1").param("ids", "1", "3", "4"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].empId").value(1));
    }

    @Test
    void 일반_사원은_본인만_보인다() throws Exception {
        mvc.perform(get("/api/employees/search").header("X-Actor-Id", "emp1"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].empId").value(5));
    }

    @Test
    void 고른_사원_이름표는_ids_로_찾고_퇴직자도_포함한다() throws Exception {
        mvc.perform(get("/api/employees/search").param("ids", "7", "500"))
                .andExpect(jsonPath("$.total").value(2));
        verify(service).list("C001", true);
    }

    @Test
    void 입사일_기준으로_거른다() throws Exception {
        mvc.perform(get("/api/employees/search").param("hiredBy", "2090-03-01"))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/employees/search").param("hiredBy", "2090-03-02"))
                .andExpect(jsonPath("$.total").value(1000));
        verify(service, never()).list(any(), eq(true));
    }

    @Test
    void 기준일에_재직한_사원만_찾는다_퇴직자는_퇴직일까지() throws Exception {
        EmployeeSummary retired = new EmployeeSummary(2001, "R0001", "가짜퇴직자", 10L, "STAFF", null,
                "REGULAR", HIRE, LocalDate.of(2095, 6, 30));
        EmployeeSummary active = new EmployeeSummary(2002, "R0002", "가짜재직자", 10L, "STAFF", null,
                "REGULAR", HIRE, null);
        when(service.list(eq("C001"), eq(true))).thenReturn(List.of(retired, active));
        mvc.perform(get("/api/employees/search").param("employedOn", "2095-06-30"))
                .andExpect(jsonPath("$.total").value(2));
        mvc.perform(get("/api/employees/search").param("employedOn", "2095-07-01"))
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].empNo").value("R0002"));
        mvc.perform(get("/api/employees/search").param("employedOn", "2090-03-01"))
                .andExpect(jsonPath("$.total").value(0));
    }
}
