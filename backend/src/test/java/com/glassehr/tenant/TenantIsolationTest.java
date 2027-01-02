package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.attendance.WorkSummaryOverrideItem;
import com.glassehr.attendance.WorkSummaryOverrideStore;
import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.LoginService;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 고객사 격리 검사 묶음(#155, docs/saas-design.md 2장 2.6). 실행 조건: {@code ORACLE_IT=true}.
 * 고객사 T001(V051, 법인 C001)과 T002(데모 시드 {@code seed/tenant_demo_seed.sql} 과 같은 값, 근태만 끔) 두 고객사로
 * 로그인 전 공개 API·로그인·전환·조회·수정·모듈 구독이 다른 고객사에 새지 않는지 본다. 다른 고객사 자원은 404/401 이다.
 * 기존 법인 격리 테스트({@code *TenantOracleTest})는 법인 B 를 {@link #insertT002Company}로 T002 에 넣어
 * "고객사가 다른 법인"에서도 같은 격리가 지켜지는지 본다.
 *
 * <p><b>새 API 를 만들면 이 묶음에 한 줄씩 더한다</b>(다른 고객사 법인의 자원 ID·법인 코드로 부르면 404/401,
 * 목록이면 다른 고객사 항목이 없음). 규칙: docs/saas-design.md 2.6.
 *
 * <p>T002 가 DB 에 없으면(CI 빈 DB) 시드와 같은 값으로 넣고 끝나면 지운다. 이미 있으면(데모 시드 적용 DB) 그대로 쓴다.
 * 세션 저장은 별도 트랜잭션이라 롤백하지 않으므로 이 테스트가 만든 행은 직접 지운다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class TenantIsolationTest {

    /** 두 번째 고객사(데모 시드와 같은 값). */
    static final String T002 = "T002";
    private static final String T002_NAME = "예시고객사 B";
    private static final String T002_SLUG = "demo-b";

    private static final String PW = "it-only-pass-1";
    private static final String COOKIE = "GHR_SESSION";
    private static final String A = "C001";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private com.glassehr.overtime.CompLeaveGrantRepository compLeaveGrants;

    private boolean insertedT002;
    /** T001(C001) 그룹 관리자 */
    private String adminId;
    private long adminEmp;
    /** T002 법인과 그 사용자·사원(가짜) */
    private String other;
    private String otherName;
    private String otherId;
    /** T002 법인의 역할 없는 계정(#180 고객사 역할 사례) */
    private String thirdId;
    private long otherEmp;

    /**
     * 데모 시드의 T002 고객사와 모듈 구독(근태만 끔)이 없으면 넣는다. 넣었으면 true.
     * 트랜잭션 테스트에서 부르면 그 트랜잭션과 함께 롤백된다.
     */
    static boolean ensureT002(JdbcTemplate jdbc) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ?", Integer.class, T002);
        if (n != null && n > 0) {
            return false;
        }
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                T002, T002_NAME, T002_SLUG);
        com.glassehr.auth.TenantRoleService.copyDefaults(jdbc, T002);
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at) VALUES (?, ?, ?, DATE '2026-01-01')",
                    T002, m, TenantModules.ATTENDANCE.equals(m) ? "N" : "Y");
        }
        return true;
    }

    /** 법인 격리 테스트의 법인 B 를 다른 고객사(T002) 소속으로 넣는다. */
    static void insertT002Company(JdbcTemplate jdbc, String enterCd, String enterName, String bizRegNo) {
        ensureT002(jdbc);
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", enterCd, enterName, bizRegNo, T002);
    }

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        adminId = "iti-a-" + suffix.toLowerCase();
        otherId = "iti-b-" + suffix.toLowerCase();
        thirdId = "iti-c-" + suffix.toLowerCase();
        other = "ZI" + suffix;
        otherName = "IT 격리 고객사 법인 " + suffix + "(예시)";
        insertedT002 = ensureT002(jdbc);
        insertT002Company(jdbc, other, otherName, "94" + String.format("%08d", (long) (Math.random() * 100_000_000L)));
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', 'B 본사(예시)')", other);
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-901', 'S01', '예시사원격리', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", other);
        otherEmp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ?", Long.class, other);

        // 사번은 DB 형식(S##-YYYY-###, 앞 3자리 = 사업장)을 지켜야 한다. 1903년 순번 100~899 중 하나(법인 B 의 901 과 겹치지 않음).
        String adminEmpNo = "S01-1903-" + (100 + Math.floorMod(suffix.hashCode(), 800));
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, ?, 'S01', '예시관리자격리', 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')",
                A, adminEmpNo);
        adminEmp = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_no = ?", Long.class,
                A, adminEmpNo);
        insertUser(A, adminId, adminEmp, "ADMIN", "GROUP_ADMIN");
        insertUser(other, otherId, "ADMIN", "GROUP_ADMIN");
        insertUser(other, thirdId);
    }

    private void insertUser(String enterCd, String loginId, String... roles) {
        insertUser(enterCd, loginId, null, roles);
    }

    private void insertUser(String enterCd, String loginId, Long empId, String... roles) {
        jdbc.update("INSERT INTO app_user (enter_cd, login_id, active_yn, password_hash, password_changed_at, emp_id) "
                + "VALUES (?, ?, 'Y', ?, SYSTIMESTAMP, ?)", enterCd, loginId, LoginService.hash(PW), empId);
        for (String r : roles) {
            jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) VALUES (?, ?, ?)", enterCd, loginId, r);
        }
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME IN (?, ?, ?)", A + ":" + adminId, other + ":" + otherId,
                other + ":" + thirdId);
        jdbc.update("DELETE FROM privacy_access_log WHERE accessor_id IN (?, ?) OR enter_cd = ? OR accessor_enter_cd = ?",
                adminId, otherId, other, other);
        jdbc.update("DELETE FROM login_access_log WHERE login_id IN (?, ?, ?)", adminId, otherId, thirdId);
        jdbc.update("DELETE FROM app_user_role WHERE login_id IN (?, ?, ?)", adminId, otherId, thirdId);
        jdbc.update("DELETE FROM app_user WHERE login_id IN (?, ?, ?)", adminId, otherId, thirdId);
        jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", A, adminEmp);
        // API 키 사례(#203)가 만든 키·호출 기록
        jdbc.update("DELETE FROM tenant_api_call_log WHERE key_id IN (SELECT key_id FROM tenant_api_key"
                + " WHERE created_by IN (?, ?))", adminId, otherId);
        jdbc.update("DELETE FROM tenant_api_key WHERE created_by IN (?, ?)", adminId, otherId);
        // 웹훅 사례(#204)가 만든 웹훅·전송 기록
        jdbc.update("DELETE FROM tenant_webhook_delivery WHERE webhook_id IN (SELECT webhook_id FROM tenant_webhook"
                + " WHERE created_by IN (?, ?))", adminId, otherId);
        jdbc.update("DELETE FROM tenant_webhook WHERE created_by IN (?, ?)", adminId, otherId);
        jdbc.update("DELETE FROM support_login_session WHERE enter_cd = ?", other);
        // 메뉴·권한 변경 기록(#252): 이 테스트 계정이 남긴 것과 다른 고객사 법인에 넣은 것
        jdbc.update("DELETE FROM menu_perm_change_log WHERE enter_cd = ? OR actor_login_id IN (?, ?, ?)", other, adminId,
                otherId, thirdId);
        // 메뉴 구성 사례(#245)가 만든 대메뉴
        jdbc.update("DELETE FROM menu_item WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM menu_group WHERE enter_cd = ?", other);
        // SSO 사례(#205)가 만든 설정
        jdbc.update("DELETE FROM tenant_sso_config WHERE updated_by IN (?, ?)", adminId, otherId);
        // 슬랙 알림 사례(#208)가 만든 설정·전송 기록
        jdbc.update("DELETE FROM tenant_slack_delivery WHERE tenant_id IN (SELECT tenant_id FROM tenant_slack_config"
                + " WHERE updated_by IN (?, ?))", adminId, otherId);
        jdbc.update("DELETE FROM tenant_slack_config WHERE updated_by IN (?, ?)", adminId, otherId);
        // 신규 입사자 입사 발령 사례(#446)가 넣은 발령
        jdbc.update("DELETE FROM hr_appointment WHERE enter_cd = ?", other);
        // 데이터 가져오기 사례(#206)가 만든 묶음
        jdbc.update("DELETE FROM import_batch_item WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM import_batch WHERE enter_cd = ?", other);
        // 신청서 양식 사례(#217, #294)가 만든 신청서·버전·양식
        jdbc.update("DELETE FROM form_request WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM form_def_version WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM form_def WHERE enter_cd = ?", other);
        // 문서 양식 사례(#221)가 만든 양식·버전·발급(T001 쪽은 'IT 내 양식'만)
        jdbc.update("DELETE FROM doc_issue WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM doc_template_version WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM doc_template WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM doc_template_version WHERE enter_cd = ? AND template_id IN (SELECT template_id"
                + " FROM doc_template WHERE enter_cd = ? AND template_name = 'IT 내 양식')", A, A);
        jdbc.update("DELETE FROM doc_template WHERE enter_cd = ? AND template_name = 'IT 내 양식'", A);
        // 작업 흐름·마감 사례(#219)가 만든 기간·이력·수정 요청
        jdbc.update("DELETE FROM attendance_month_close_emp WHERE enter_cd = ?", other); // 월 근태 마감 확정본(#39)
        jdbc.update("DELETE FROM attendance_month_close WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM work_period_correction WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM work_period_schedule WHERE enter_cd = ?", other); // 마감 기간 일정(#220)
        jdbc.update("DELETE FROM work_period_hist WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM work_period WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM payroll_input WHERE enter_cd = ?", other); // 급여 입력 원장(#216)
        jdbc.update("DELETE FROM comp_leave_grant WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM overtime_request WHERE enter_cd = ?", other);
        // 휴가 신청 사례(#34)가 만든 신청·휴가일
        jdbc.update("DELETE FROM leave_request_day WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM leave_request WHERE enter_cd = ?", other);
        // 근태 실적 기준 정책 사례(#310)가 만든 정책
        // 근무 집계 배치 사례(#313)가 만든 설정·실행 기록
        jdbc.update("DELETE FROM work_summary_batch_setting_log WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM work_summary_batch_setting WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM work_summary_batch_run WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM attendance_record_policy_log WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM attendance_record_policy_ver WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM attendance_record_policy WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM org_dept WHERE enter_cd = ?", other); // 기본 인원현황 사례(#293)가 만든 부서
        jdbc.update("DELETE FROM employee WHERE enter_cd = ?", other);
        jdbc.update("DELETE FROM biz_site WHERE enter_cd = ?", other);
        // 역할 생성 시 같은 고객사의 모든 법인에 생긴 화면 권한을 법인 FK 삭제 전에 정리한다.
        for (String role : jdbc.queryForList("SELECT role_code FROM tenant_role WHERE tenant_id = ?"
                + " AND builtin_yn = 'N' AND role_name LIKE 'IT 격리 역할%'", String.class, T002)) {
            com.glassehr.auth.ScreenPermissions.deleteRole(jdbc, T002, role);
        }
        jdbc.update("DELETE FROM enter_company WHERE enter_cd = ?", other);
        jdbc.update("UPDATE tenant SET auth_max_failed_attempts = NULL, auth_lock_minutes = NULL,"
                + " settings_updated_by = NULL WHERE tenant_id = ?", T002);
        // 역할 격리 사례(#180)가 만든 T002 역할. 기본 역할은 남긴다.
        jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ? AND role_code IN"
                + " (SELECT role_code FROM tenant_role WHERE tenant_id = ? AND builtin_yn = 'N' AND role_name LIKE 'IT 격리 역할%')",
                T002, T002);
        jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ? AND builtin_yn = 'N' AND role_name LIKE 'IT 격리 역할%'", T002);
        if (insertedT002) {
            jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ?", T002);
            jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ?", T002);
            jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", T002);
            jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", T002);
        }
    }

    private String slugOf(String tenantId) {
        return jdbc.queryForObject("SELECT slug FROM tenant WHERE tenant_id = ?", String.class, tenantId);
    }

    /** 회사 코드로 고객사를 정한 로그인 전 세션. */
    private Cookie preLogin(String tenantId) throws Exception {
        Cookie c = mvc.perform(csrf(post("/api/auth/tenant")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + slugOf(tenantId) + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private ResultActions login(String tenantId, String enterCd, String loginId) throws Exception {
        return mvc.perform(csrf(post("/api/auth/login")).cookie(preLogin(tenantId)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + enterCd + "\",\"loginId\":\"" + loginId + "\",\"password\":\"" + PW + "\"}"));
    }

    private Cookie session(String tenantId, String enterCd, String loginId) throws Exception {
        return login(tenantId, enterCd, loginId).andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    private static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void 로그인_전_공개_API는_다른_고객사_법인_이름과_코드를_보여주지_않는다() throws Exception {
        String t1Name = jdbc.queryForObject("SELECT tenant_name FROM tenant WHERE tenant_id = 'T001'", String.class);
        String t1 = body(mvc.perform(get("/api/enter-companies").cookie(preLogin("T001"))).andExpect(status().isOk()));
        assertThat(t1).contains(A).doesNotContain(other).doesNotContain(otherName);

        // 고객사는 세션에서만 정한다. 쿼리로 다른 고객사를 보내도 무시한다.
        String t1Query = body(mvc.perform(get("/api/enter-companies").param("tenantId", T002).param("code", T002_SLUG)
                .cookie(preLogin("T001"))).andExpect(status().isOk()));
        assertThat(t1Query).doesNotContain(other).doesNotContain(otherName);

        Cookie t2Session = preLogin(T002);
        String t2 = body(mvc.perform(get("/api/enter-companies").cookie(t2Session)).andExpect(status().isOk()));
        assertThat(t2).contains(other).contains(otherName).doesNotContain(A);
        String t2Tenant = body(mvc.perform(get("/api/auth/tenant").cookie(t2Session)).andExpect(status().isOk()));
        assertThat(t2Tenant).doesNotContain(t1Name).doesNotContain(A).doesNotContain(other);

        // 고객사를 정하기 전에는 어떤 법인도 보여 주지 않는다.
        String none = body(mvc.perform(get("/api/enter-companies")).andExpect(status().isBadRequest()));
        assertThat(none).doesNotContain(A).doesNotContain(other).doesNotContain(otherName);
        mvc.perform(get("/api/auth/tenant")).andExpect(status().isNoContent());
    }

    @Test
    void 다른_고객사_법인으로는_로그인되지_않고_일반_실패와_같은_401() throws Exception {
        login("T001", other, otherId).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("아이디 또는 비밀번호가 맞지 않아요"));
        login(T002, A, adminId).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("아이디 또는 비밀번호가 맞지 않아요"));
        // 같은 계정이 자기 고객사로 들어오면 된다.
        login(T002, other, otherId).andExpect(status().isOk()).andExpect(jsonPath("$.tenantId").value(T002));
    }

    @Test
    void 고객사_세션으로는_운영자_콘솔의_고객사_목록을_볼_수_없다() throws Exception {
        // #176: 운영자 API 는 고객사 밖이다. 그룹 관리자 세션으로도 다른 고객사 목록이 나오지 않는다(401).
        String res = body(mvc.perform(get("/api/ops/tenants").cookie(session("T001", A, adminId)))
                .andExpect(status().isUnauthorized()));
        assertThat(res).doesNotContain(T002).doesNotContain(T002_NAME);
        // #177: 고객사 상세·상태 변경·모듈 변경도 고객사 세션으로는 401, 다른 고객사 상태·모듈은 그대로.
        Cookie s = session("T001", A, adminId);
        assertThat(body(mvc.perform(get("/api/ops/tenants/" + T002).cookie(s)).andExpect(status().isUnauthorized())))
                .doesNotContain(T002_NAME);
        mvc.perform(csrf(put("/api/ops/tenants/" + T002 + "/status")).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"SUSPENDED\",\"reason\":\"x\"}")).andExpect(status().isUnauthorized());
        mvc.perform(csrf(put("/api/ops/tenants/" + T002 + "/modules/payroll")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}"))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT status FROM tenant WHERE tenant_id = ?", String.class, T002))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT enabled FROM tenant_module WHERE tenant_id = ? AND module_id = 'payroll'",
                String.class, T002)).isEqualTo("Y");
        // #179: 다른 고객사의 주민등록번호 키 조회·교체도 고객사 세션으로는 401.
        mvc.perform(get("/api/ops/tenants/" + T002 + "/rrn-key").cookie(s)).andExpect(status().isUnauthorized());
        mvc.perform(csrf(post("/api/ops/tenants/" + T002 + "/rrn-key/rotate")).cookie(s))
                .andExpect(status().isUnauthorized());
        // #178: 무료체험 신청 목록(담당자 개인정보)·승인·데모 데이터 지우기도 고객사 세션으로는 401.
        mvc.perform(get("/api/ops/trial-applications").cookie(s)).andExpect(status().isUnauthorized());
        mvc.perform(csrf(post("/api/ops/trial-applications/1/approve")).cookie(s)).andExpect(status().isUnauthorized());
        mvc.perform(csrf(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(
                "/api/ops/tenants/" + T002 + "/demo-data")).cookie(s)).andExpect(status().isUnauthorized());
        // #181: 다른 고객사의 해지·내보내기·해지 정보도 고객사 세션으로는 401, 상태는 그대로.
        mvc.perform(get("/api/ops/tenants/" + T002 + "/termination").cookie(s)).andExpect(status().isUnauthorized());
        mvc.perform(csrf(post("/api/ops/tenants/" + T002 + "/terminate")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(csrf(post("/api/ops/tenants/" + T002 + "/exports")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON).content("{\"includeRrn\":true}"))
                .andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT status FROM tenant WHERE tenant_id = ?", String.class, T002))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_export WHERE tenant_id = ?", Integer.class, T002))
                .isZero();
    }

    @Test
    void 다른_고객사_법인의_신규_입사_발령은_확정_삭제할_수_없고_입사예정_사원도_남는다() throws Exception {
        // #446: 확정 전 신규 입사 발령을 지우면 사원도 지우는 흐름이 다른 고객사 법인 발령에는 닿지 않는다(404)
        String apptNo = "AP-1903-" + String.format("%06d", (long) (Math.random() * 1_000_000L));
        jdbc.update("INSERT INTO hr_appointment (appt_no, appt_type_code, enter_cd, emp_id, effective_date,"
                + " after_emp_status, reason, new_hire_yn) VALUES (?, 'HIRE', ?, ?, DATE '1903-01-01', 'ACTIVE',"
                + " 'IT 신규 입사', 'Y')", apptNo, other, otherEmp);
        long appt = jdbc.queryForObject("SELECT appt_id FROM hr_appointment WHERE appt_no = ?", Long.class, apptNo);
        Cookie s = session("T001", A, adminId);
        mvc.perform(csrf(delete("/api/appointments/" + appt)).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/appointments/" + appt + "/confirm")).cookie(s)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hr_appointment WHERE appt_id = ? AND confirmed_yn = 'N'",
                Integer.class, appt)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE emp_id = ?", Integer.class, otherEmp))
                .isOne();
        // 새로 만드는 사원·발령은 세션 법인(A)에만 생긴다: 다른 법인 부서로 입사 발령을 내면 거부되고 아무것도 남지 않는다
        int before = jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE enter_cd = ?", Integer.class, A);
        mvc.perform(csrf(post("/api/appointments/new-hire")).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"employee\":{\"siteCode\":\"S01\",\"name\":\"예시입사자격리\",\"gender\":\"M\","
                        + "\"birthDate\":\"1880-01-01\",\"address\":\"가상시 예시구 샘플로 0\",\"jobDescription\":\"시험\","
                        + "\"hireDate\":\"1903-01-01\",\"employmentTypeCode\":\"REGULAR\"},"
                        + "\"appointment\":{\"apptTypeCode\":\"HIRE\",\"effectiveDate\":\"1903-01-01\","
                        + "\"afterDeptId\":999999999,\"afterJobGradeCode\":\"STAFF\"}}"))
                .andExpect(status().is4xxClientError());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE enter_cd = ?", Integer.class, A))
                .isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE enter_cd = ?", Integer.class, other))
                .isOne();
    }

    @Test
    void 다른_고객사_법인으로_전환_조회_수정하면_404() throws Exception {
        Cookie s = session("T001", A, adminId);

        // 전환: 목록에 없고, 직접 보내면 없는 법인과 같은 404.
        mvc.perform(get("/api/auth/switch-enters").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].enterCd").value(Matchers.not(Matchers.hasItem(other))));
        mvc.perform(csrf(post("/api/auth/switch-enter")).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + other + "\"}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/auth/me").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("T001")).andExpect(jsonPath("$.enterCd").value(A));

        // 조회·수정: 다른 고객사 법인의 사원 ID 로 부르면 404, 데이터는 그대로.
        mvc.perform(get("/api/employees/" + otherEmp).cookie(s)).andExpect(status().isNotFound());
        // 2026-12-26 조직도 기준일 소속: 세션 법인 사원만, 다른 고객사 법인 사원은 행으로도 안 나온다.
        mvc.perform(get("/api/employees/assignments").param("date", "2026-12-26").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.empId == " + otherEmp + ")]").isEmpty());
        mvc.perform(get("/api/attendance/leave-ledger").param("empId", String.valueOf(otherEmp)).cookie(s))
                .andExpect(status().isNotFound()); // #160 휴가 원장
        // #344 직원별 부여·잔여 목록: 세션 법인 사원만, 다른 고객사 법인 사원은 행으로도 안 나온다.
        mvc.perform(get("/api/attendance/leave-ledger/summary").param("status", "ALL").param("size", "200")
                .param("q", "").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[?(@.empId == " + otherEmp + ")]").isEmpty());
        // #346 법정 연차 원장 조회·한 사원 다시 반영·반영 결과 목록: 다른 고객사 법인 사원은 404, 목록에도 없다.
        mvc.perform(get("/api/attendance/annual-leave-ledger/" + otherEmp).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/attendance/annual-leave-ledger/" + otherEmp + "/sync")).cookie(s))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/attendance/annual-leave-ledger/sync-results").param("status", "ALL")
                .param("size", "200").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[?(@.empId == " + otherEmp + ")]").isEmpty());
        mvc.perform(csrf(post("/api/attendance/daily-summaries/recalculate-bulk")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"target\":\"SELECTED\",\"empIds\":[" + otherEmp + "],\"from\":\"2099-03-01\",\"to\":\"2099-03-31\"}"))
                .andExpect(status().isNotFound()); // #314 근무 집계 일괄 재계산
        // #315 근무 집계 담당자 수정: 다른 고객사 법인 사원은 수정·이력 모두 404, 기록은 생기지 않는다.
        mvc.perform(csrf(post("/api/attendance/daily-summaries/overrides")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"empId\":" + otherEmp + ",\"date\":\"2099-03-02\",\"item\":\"OVERTIME\",\"minutes\":60,"
                        + "\"reason\":\"격리\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/attendance/daily-summaries/overrides/history").param("empId", String.valueOf(otherEmp))
                .param("date", "2099-03-02").cookie(s)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM work_summary_override WHERE emp_id = ?", Integer.class,
                otherEmp)).isZero();
        // #313 근무 집계 배치: 다른 고객사 법인의 설정·실행 기록은 보이지 않는다.
        jdbc.update("INSERT INTO work_summary_batch_setting (enter_cd, use_yn, run_times, updated_by) VALUES (?, 'N',"
                + " '05:17', 'it')", other);
        jdbc.update("INSERT INTO work_summary_batch_run (enter_cd, target_date, slot_time, started_at, status)"
                + " VALUES (?, DATE '2099-03-01', '05:17', SYSTIMESTAMP, 'DONE')", other);
        mvc.perform(get("/api/attendance/work-summary-batch").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.setting.times").value(Matchers.not(Matchers.hasItem("05:17"))))
                .andExpect(jsonPath("$.runs[*].slot").value(Matchers.not(Matchers.hasItem("05:17"))));
        // #292 가족·학력·자격: 다른 고객사 법인 사원의 기록에 붙으면 404, 기록은 생기지 않는다.
        mvc.perform(get("/api/employees/" + otherEmp + "/family-records").cookie(s))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/employees/" + otherEmp + "/educations").cookie(s))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/employees/" + otherEmp + "/licenses").cookie(s))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/employees/" + otherEmp + "/record-changes").cookie(s))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/employees/" + otherEmp + "/contract-deliveries").cookie(s))
                .andExpect(status().isNotFound()); // #296 근로계약서 전자 교부 기록
        // #295 인사기록카드 PDF: 한 사람·일괄 모두 다른 고객사 법인 사원이면 404, 출력 기록은 남지 않는다.
        mvc.perform(get("/api/employees/" + otherEmp + "/hr-card").cookie(s)).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/hr-cards/print")).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"empIds\":[" + otherEmp + "],\"output\":\"MERGED\"}")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hr_card_print_log WHERE emp_id = ?", Integer.class,
                otherEmp)).isZero();
        mvc.perform(csrf(post("/api/employees/" + otherEmp + "/licenses")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"licenseTypeCode\":\"LICENSE_TYPE\",\"licenseName\":\"IT 자격\"}"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM hr_license WHERE emp_id = ?", Integer.class, otherEmp))
                .isZero();
        mvc.perform(csrf(post("/api/employees/" + otherEmp + "/retire")).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"retireDate\":\"1903-02-01\",\"reasonCode\":\"RESIGNATION\"}"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM employee WHERE emp_id = ? AND retire_date IS NULL",
                Integer.class, otherEmp)).isEqualTo(1);
        // #310 근태 실적 기준 정책 종료·삭제·점검: 다른 고객사 법인 정책이면 404, 정책은 그대로.
        jdbc.update("INSERT INTO attendance_record_policy (enter_cd, default_yn, created_by) VALUES (?, 'N', 'it')", other);
        long otherPolicy = jdbc.queryForObject("SELECT MAX(policy_id) FROM attendance_record_policy WHERE enter_cd = ?",
                Long.class, other);
        jdbc.update("INSERT INTO attendance_record_policy_ver (enter_cd, policy_id, effective_from, policy_name,"
                + " priority, record_mode, created_by) VALUES (?, ?, DATE '2999-01-01', 'IT 정책', 1, 'SCHEDULE', 'it')",
                other, otherPolicy);
        mvc.perform(csrf(delete("/api/attendance/record-policies/" + otherPolicy)).cookie(s))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/attendance/record-policies/" + otherPolicy + "/end")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON).content("{\"effectiveTo\":\"2999-02-01\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/attendance/record-policies/" + otherPolicy + "/end-check").cookie(s))
                .andExpect(status().isNotFound());
        assertThat(body(mvc.perform(get("/api/attendance/record-policies/uncovered").cookie(s))
                .andExpect(status().isOk()))).doesNotContain("예시사원격리");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM attendance_record_policy WHERE policy_id = ?"
                + " AND effective_to IS NULL", Integer.class, otherPolicy)).isEqualTo(1);
        // #245 메뉴 구성: 다른 고객사 법인의 대메뉴 id 로 이름 변경·삭제·순서 저장하면 404, 메뉴에 섞이지 않는다.
        jdbc.update("INSERT INTO menu_group (enter_cd, group_name, sort_order) VALUES (?, '격리메뉴(예시)', 10)", other);
        long otherGroup = jdbc.queryForObject("SELECT group_id FROM menu_group WHERE enter_cd = ?", Long.class, other);
        mvc.perform(csrf(put("/api/admin/menus/groups/" + otherGroup)).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"바꾼 이름\"}")).andExpect(status().isNotFound());
        mvc.perform(csrf(delete("/api/admin/menus/groups/" + otherGroup)).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(csrf(put("/api/admin/menus/order")).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("[{\"groupId\":" + otherGroup + ",\"screenIds\":[]}]")).andExpect(status().isNotFound());
        assertThat(body(mvc.perform(get("/api/admin/menus").cookie(s)).andExpect(status().isOk())))
                .doesNotContain("격리메뉴(예시)");
        assertThat(body(mvc.perform(get("/api/menu").cookie(s)).andExpect(status().isOk())))
                .doesNotContain("격리메뉴(예시)");
        assertThat(jdbc.queryForObject("SELECT group_name FROM menu_group WHERE group_id = ?", String.class, otherGroup))
                .isEqualTo("격리메뉴(예시)");
        // #252 변경 기록: 다른 고객사 법인의 기록은 보이지 않는다(404 난 변경은 기록도 남지 않는다).
        jdbc.update("INSERT INTO menu_perm_change_log (enter_cd, actor_enter_cd, actor_login_id, target_kind, target_key,"
                + " after_json) VALUES (?, ?, ?, 'MENU_GROUP', ?, '{\"name\":\"격리기록(예시)\"}')", other, other, otherId,
                String.valueOf(otherGroup));
        assertThat(body(mvc.perform(get("/api/admin/menus/changes").cookie(s)).andExpect(status().isOk())))
                .doesNotContain("격리기록(예시)").doesNotContain("바꾼 이름");
        assertThat(body(mvc.perform(get("/api/employees").param("includeRetired", "true").cookie(s))
                .andExpect(status().isOk()))).doesNotContain("예시사원격리");
        // #293 기본 인원현황: 다른 고객사 법인의 부서 ID 로 부르면 404(세션 법인의 조직 트리에 없는 부서).
        jdbc.update("INSERT INTO org_dept (enter_cd, dept_code, valid_from, created_at, updated_at)"
                + " VALUES (?, 'ITIX_293', DATE '2000-01-01', SYSTIMESTAMP, SYSTIMESTAMP)", other);
        long otherDept = jdbc.queryForObject("SELECT dept_id FROM org_dept WHERE enter_cd = ? AND dept_code = 'ITIX_293'",
                Long.class, other);
        mvc.perform(get("/api/hr-stats/headcount").param("asOf", "2099-03-01")
                .param("deptId", String.valueOf(otherDept)).cookie(s)).andExpect(status().isNotFound());
        mvc.perform(get("/api/hr-stats/trends").param("from", "2099-01").param("to", "2099-03")
                .param("deptId", String.valueOf(otherDept)).cookie(s)).andExpect(status().isNotFound());

        // 법인 관리: 목록에 없고, 사용 중지 요청은 404, 법인은 그대로 사용 중.
        mvc.perform(get("/api/admin/enter-companies").cookie(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].enterCd").value(Matchers.not(Matchers.hasItem(other))));
        mvc.perform(csrf(put("/api/admin/enter-companies/" + other + "/active")).cookie(s)
                .contentType(MediaType.APPLICATION_JSON).content("{\"active\":false}")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT use_yn FROM enter_company WHERE enter_cd = ?", String.class, other))
                .isEqualTo("Y");

        // 반대 방향: T002 그룹 관리자도 T001 법인으로 전환하지 못한다.
        Cookie s2 = session(T002, other, otherId);
        mvc.perform(csrf(post("/api/auth/switch-enter")).cookie(s2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enterCd\":\"" + A + "\"}")).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/enter-companies").cookie(s2)).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].enterCd").value(Matchers.not(Matchers.hasItem(A))));

        // 지원 전환(#197): 다른 고객사 사용자로는 시작할 수 없고 없는 사용자와 같은 404, 후보 검색에도 없다.
        mvc.perform(csrf(post("/api/support-login")).cookie(s).contentType(MediaType.APPLICATION_JSON)
                .content("{\"subjectLoginId\":\"" + thirdId + "\",\"reason\":\"고객사 격리 확인\"}"))
                .andExpect(status().isNotFound());
        assertThat(body(mvc.perform(get("/api/support-login/candidates").param("q", "예시사원격리").cookie(s))
                .andExpect(status().isOk()))).doesNotContain(thirdId).doesNotContain("예시사원격리");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM support_login_session WHERE subject_login_id = ?",
                Integer.class, thirdId)).isZero();

        // 지원 전환 기록 조회(#199): 다른 고객사 법인의 전환 기록은 전체 조회에 없고 상세는 404.
        jdbc.update("INSERT INTO support_login_session (tenant_id, enter_cd, actor_login_id, actor_enter_cd, actor_emp_id,"
                + " actor_name, subject_login_id, subject_emp_id, subject_name, actor_perms, subject_perms, reason,"
                + " started_at, expires_at) VALUES (?, ?, ?, ?, ?, '예시관리자격리', ?, ?, '예시사원격리', 'EMP_READ_ALL',"
                + " 'EMP_READ_SELF', '고객사 격리 확인', SYSTIMESTAMP, SYSTIMESTAMP + INTERVAL '30' MINUTE)", T002, other,
                otherId, other, otherEmp, thirdId, otherEmp);
        long otherSupport = jdbc.queryForObject("SELECT MAX(support_id) FROM support_login_session WHERE enter_cd = ?",
                Long.class, other);
        assertThat(body(mvc.perform(get("/api/admin/support-logins").cookie(s)).andExpect(status().isOk())))
                .doesNotContain(thirdId).doesNotContain("예시관리자격리");
        mvc.perform(get("/api/admin/support-logins/" + otherSupport).cookie(s)).andExpect(status().isNotFound());
    }

    @Test
    void 모듈_구독은_고객사마다_따로이고_섞이지_않는다() throws Exception {
        Cookie t1 = session("T001", A, adminId);
        Cookie t2 = session(T002, other, otherId);

        mvc.perform(get("/api/auth/me").cookie(t1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(Matchers.hasItem(TenantModules.ATTENDANCE)));
        mvc.perform(get("/api/auth/me").cookie(t2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.modules").value(Matchers.not(Matchers.hasItem(TenantModules.ATTENDANCE))));
        mvc.perform(get("/api/attendance/holidays").param("year", "2026").cookie(t2))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        // T002 가 근태를 꺼도 T001 근태 API 는 그대로 쓴다.
        mvc.perform(get("/api/attendance/holidays").param("year", "2026").cookie(t1)).andExpect(status().isOk());
    }

    @Test
    void 모듈_해지_예약_안내는_자기_고객사_것만_보이고_진행_중_건수도_섞이지_않는다() throws Exception {
        // #429: T002 급여 모듈만 종료 예정. 진행 중 차수는 T001·T002 에 하나씩 넣고 T002 안내에는 자기 1건만 보인다.
        String endsAt = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(15).toString();
        java.util.List<java.util.Map<String, Object>> prev = jdbc.queryForList("SELECT enabled, started_at, ends_at"
                + " FROM tenant_module WHERE tenant_id = ? AND module_id = 'payroll'", T002);
        jdbc.update("MERGE INTO tenant_module m USING (SELECT ? AS tenant_id FROM dual) s"
                + " ON (m.tenant_id = s.tenant_id AND m.module_id = 'payroll')"
                + " WHEN MATCHED THEN UPDATE SET enabled = 'Y', started_at = DATE '2026-01-01', ends_at = TO_DATE(?, 'YYYY-MM-DD')"
                + " WHEN NOT MATCHED THEN INSERT (tenant_id, module_id, enabled, started_at, ends_at)"
                + " VALUES (s.tenant_id, 'payroll', 'Y', DATE '2026-01-01', TO_DATE(?, 'YYYY-MM-DD'))", T002, endsAt, endsAt);
        String insertRun = "INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES (?, '190301', 9, 'BONUS', 'IT 격리 상여(예시)', DATE '1903-01-25', 'it')";
        jdbc.update(insertRun, A);
        jdbc.update(insertRun, other);
        try {
            Cookie t1 = session("T001", A, adminId);
            Cookie t2 = session(T002, other, otherId);
            Cookie t2User = session(T002, other, thirdId);
            mvc.perform(get("/api/auth/me").cookie(t2)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.moduleEndings.length()").value(1))
                    .andExpect(jsonPath("$.moduleEndings[0].moduleId").value(TenantModules.PAYROLL))
                    .andExpect(jsonPath("$.moduleEndings[0].endsAt").value(endsAt))
                    .andExpect(jsonPath("$.moduleEndings[0].pending[0].count").value(1));
            // 관리자가 아닌 사용자에게는 보이지 않는다.
            mvc.perform(get("/api/auth/me").cookie(t2User)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.moduleEndings.length()").value(0));
            // T001 관리자 안내에는 T002 의 종료 예정 모듈이 없다(T001 자체 예약이 있다면 그 종료일은 다르다).
            mvc.perform(get("/api/auth/me").cookie(t1)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.moduleEndings[?(@.endsAt == '" + endsAt + "' && @.moduleId == 'payroll')]")
                            .isEmpty());
        } finally {
            jdbc.update("DELETE FROM pay_run WHERE enter_cd IN (?, ?) AND pay_month = '190301' AND run_seq = 9", A, other);
            if (prev.isEmpty()) {
                jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ? AND module_id = 'payroll'", T002);
            } else {
                java.util.Map<String, Object> p = prev.get(0);
                jdbc.update("UPDATE tenant_module SET enabled = ?, started_at = ?, ends_at = ? WHERE tenant_id = ?"
                        + " AND module_id = 'payroll'", p.get("enabled"), p.get("started_at"), p.get("ends_at"), T002);
            }
        }
    }

    @Test
    void 내_비밀번호_변경은_세션_계정만_바꾸고_다른_고객사_계정은_그대로다() throws Exception {
        // #255: 법인·계정은 세션에서만 꺼낸다. T002 사용자가 바꿔도 T001 계정 비밀번호는 그대로다.
        Cookie t2 = session(T002, other, otherId);
        mvc.perform(csrf(post("/api/me/password")).cookie(t2).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PW + "\",\"newPassword\":\"it-only-pass-2\"}"))
                .andExpect(status().isNoContent());
        login("T001", A, adminId).andExpect(status().isOk());
        login(T002, other, otherId).andExpect(status().isUnauthorized());
        mvc.perform(csrf(post("/api/auth/login")).cookie(preLogin(T002)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enterCd\":\"" + other + "\",\"loginId\":\"" + otherId + "\",\"password\":\"it-only-pass-2\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void 비밀번호_초기화는_세션_법인_계정만이고_다른_고객사_계정은_404() throws Exception {
        // #256: T001 관리자가 T002 법인 계정 아이디로 불러도 없는 계정과 같이 404, 그 계정 비밀번호는 그대로다.
        mvc.perform(csrf(post("/api/admin/users/" + otherId + "/password-reset")).cookie(session("T001", A, adminId)))
                .andExpect(status().isNotFound());
        login(T002, other, otherId).andExpect(status().isOk()).andExpect(jsonPath("$.passwordMustChange").value(false));
    }

    @Test
    void 로그인_계정_관리는_세션_법인만이고_다른_고객사_사원_계정은_404() throws Exception {
        // #444: 목록에 T002 사원·계정이 없고, T002 사원으로 만들기·T002 계정 사용 중지·잠금 풀기는 404.
        mvc.perform(get("/api/admin/app-users").cookie(session("T001", A, adminId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.loginId == '" + otherId + "')]").isEmpty())
                .andExpect(jsonPath("$[?(@.empId == " + otherEmp + ")]").isEmpty());
        mvc.perform(csrf(post("/api/admin/app-users")).cookie(session("T001", A, adminId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"empId\":" + otherEmp + ",\"loginId\":\"iti-x\"}]}"))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/admin/app-users/" + otherId + "/deactivate")).cookie(session("T001", A, adminId)))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/admin/app-users/" + otherId + "/unlock")).cookie(session("T001", A, adminId)))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT active_yn FROM app_user WHERE enter_cd = ? AND login_id = ?",
                String.class, other, otherId)).isEqualTo("Y");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE emp_id = ?", Integer.class, otherEmp))
                .isZero();
    }

    @Test
    void 비밀번호_찾기_토큰은_발급된_고객사_법인에서만_쓰고_다른_고객사_토큰으론_바꿀_수_없다() throws Exception {
        // #257: T001 법인 계정인데 고객사가 T002 로 적힌 토큰(다른 고객사에서 발급된 것으로 본다)은 무효, 비밀번호는 그대로다.
        String token = "x".repeat(43);
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(token.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        jdbc.update("DELETE FROM password_reset_token WHERE token_hash = ?", hash);
        jdbc.update("INSERT INTO password_reset_token (token_hash, tenant_id, enter_cd, login_id, created_at, expires_at)"
                + " VALUES (?, ?, ?, ?, SYSTIMESTAMP, SYSTIMESTAMP + INTERVAL '30' MINUTE)", hash, T002, A, adminId);
        mvc.perform(csrf(post("/api/password-reset/confirm")).cookie(preLogin(T002))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + token + "\",\"newPassword\":\"it-reset-pass-9\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
        login("T001", A, adminId).andExpect(status().isOk());
        jdbc.update("DELETE FROM password_reset_token WHERE token_hash = ?", hash);
    }

    @Test
    void 고객사_설정은_고객사마다_따로이고_세션_고객사만_바꾼다() throws Exception {
        Cookie t1 = session("T001", A, adminId);
        Cookie t2 = session(T002, other, otherId);
        String before = body(mvc.perform(get("/api/tenant-settings").cookie(t1)).andExpect(status().isOk()));

        mvc.perform(csrf(put("/api/tenant-settings/AUTH_MAX_FAILED_ATTEMPTS")).cookie(t2)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"value\":7}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/tenant-settings").cookie(t2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.settings[?(@.key == 'AUTH_MAX_FAILED_ATTEMPTS')].value")
                        .value(Matchers.hasItem(7)));
        // T002 가 바꿔도 T001 설정은 그대로다.
        assertThat(body(mvc.perform(get("/api/tenant-settings").cookie(t1)).andExpect(status().isOk())))
                .isEqualTo(before);
    }

    @Test
    void 기한_지난_보상휴가_목록에_다른_고객사_법인_내역이_없다() throws Exception {
        // #161: T002 법인의 기한 지난 미사용 보상휴가(합의서 ID 는 FK 가 없어 임의 값)
        jdbc.update("INSERT INTO overtime_request (enter_cd, emp_id, work_kind, work_date, start_at, end_at,"
                + " break_minutes, planned_minutes, reason, status, requested_at, decided_at, comp_method,"
                + " comp_agreement_id) VALUES (?, ?, 'OVERTIME', DATE '2026-01-05', TIMESTAMP '2026-01-05 18:00:00',"
                + " TIMESTAMP '2026-01-05 20:00:00', 0, 120, '시험', 'APPROVED', SYSTIMESTAMP, SYSTIMESTAMP,"
                + " 'COMP_LEAVE', 1)", other, otherEmp);
        long req = jdbc.queryForObject("SELECT request_id FROM overtime_request WHERE enter_cd = ?", Long.class, other);
        jdbc.update("INSERT INTO comp_leave_grant (enter_cd, emp_id, request_id, work_date, work_minutes,"
                + " granted_minutes, expires_on, agreement_id) VALUES (?, ?, ?, DATE '2026-01-05', 120, 180,"
                + " DATE '2026-02-05', 1)", other, otherEmp, req);
        long grant = jdbc.queryForObject("SELECT grant_id FROM comp_leave_grant WHERE enter_cd = ?", Long.class, other);
        // 저장소 질의가 그 법인의 기한 지난 미사용분을 찾는지 확인(기한 당일은 아직 안 지남).
        assertThat(compLeaveGrants.findExpiredUnused(other, java.time.LocalDate.of(2026, 2, 6)))
                .extracting(g -> g.getGrantId()).containsExactly(grant);
        assertThat(compLeaveGrants.findExpiredUnused(other, java.time.LocalDate.of(2026, 2, 5))).isEmpty();

        Cookie t1 = session("T001", A, adminId);
        mvc.perform(get("/api/comp-leaves/expired").param("asOf", "2026-02-06").cookie(t1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.grantId == " + grant + ")]").isEmpty());
    }

    @Test
    void 고객사가_만든_역할은_다른_고객사에_안_보이고_그_권한대로_API를_허용_거부한다() throws Exception {
        Cookie t1 = session("T001", A, adminId);
        Cookie t2 = session(T002, other, otherId);
        String roleName = "IT 격리 역할 " + thirdId;
        String created = body(mvc.perform(csrf(post("/api/admin/roles")).cookie(t2).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"roleName\":\"" + roleName + "\",\"permissions\":[\"ROLE_MANAGE\"]}"))
                .andExpect(status().isCreated()));
        String code = JsonPath.read(created, "$.roleCode");

        // T001 에는 T002 역할이 안 보이고, 같은 코드의 T001 역할이 없으면 404 다.
        assertThat(body(mvc.perform(get("/api/admin/roles").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain(roleName);
        Integer sameCode = jdbc.queryForObject("SELECT COUNT(*) FROM tenant_role WHERE tenant_id = 'T001' AND role_code = ?",
                Integer.class, code);
        if (sameCode != null && sameCode == 0) {
            mvc.perform(get("/api/admin/roles/" + code + "/members").cookie(t1)).andExpect(status().isNotFound());
            mvc.perform(csrf(put("/api/admin/roles/" + code)).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"roleName\":\"x\",\"permissions\":[]}")).andExpect(status().isNotFound());
        }

        // 사번별 권한 목록(#253)은 현재 법인 계정만: T001 에는 T002 계정이 안 보이고, T002 에는 보인다.
        mvc.perform(get("/api/admin/roles/users").param("q", otherId).param("size", "200").cookie(t1))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[?(@.loginId == '" + otherId + "')]").isEmpty());
        mvc.perform(get("/api/admin/roles/users").param("q", otherId).cookie(t2))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows[?(@.loginId == '" + otherId + "')]").isNotEmpty());
        mvc.perform(get("/api/admin/roles/users").cookie(t2).param("role", code)).andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));

        // 역할이 없으면 거부, 새 역할(ROLE_MANAGE)을 받으면 허용, 역할 권한을 빼면 다시 거부.
        mvc.perform(get("/api/admin/roles").cookie(session(T002, other, thirdId))).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/roles/users").cookie(session(T002, other, thirdId))).andExpect(status().isForbidden());
        mvc.perform(csrf(post("/api/admin/roles/" + code + "/members")).cookie(t2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + thirdId + "\"}")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/roles").cookie(session(T002, other, thirdId))).andExpect(status().isOk());
        // 새 역할을 받은 계정은 그 역할 필터에 잡히고, ROLE_MANAGE 의 출처가 그 역할이다.
        mvc.perform(get("/api/admin/roles/users").param("role", code).cookie(t2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0].loginId").value(thirdId))
                .andExpect(jsonPath("$.rows[0].permissions[?(@.permCode == 'ROLE_MANAGE')].fromRoles[0]").value(code));
        // 화면별 조회·저장·삭제 표(#251): 다른 고객사 역할은 표에 없고 바꿀 수 없다(404).
        mvc.perform(get("/api/admin/roles/screen-perms").cookie(t1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.roles." + code).doesNotExist());
        String perms = "[{\"screenId\":\"home\",\"view\":true},{\"screenId\":\"settings\",\"view\":true},"
                + "{\"screenId\":\"tenantRoles\",\"view\":true},{\"screenId\":\"codes\",\"write\":true}]";
        if (sameCode != null && sameCode == 0) {
            mvc.perform(csrf(put("/api/admin/roles/" + code + "/screen-perms")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON).content(perms)).andExpect(status().isNotFound());
        }
        // 체크 → 저장 → 그 역할 사용자의 다음 요청부터 화면·버튼 권한이 바뀐다(저장 켜면 조회 자동).
        mvc.perform(csrf(put("/api/admin/roles/" + code + "/screen-perms")).cookie(t2)
                .contentType(MediaType.APPLICATION_JSON).content(perms)).andExpect(status().isOk())
                .andExpect(jsonPath("$.affectedUsers").value(1))
                .andExpect(jsonPath("$.perms[?(@.screenId == 'codes')].view").value(true));
        mvc.perform(get("/api/auth/me").cookie(session(T002, other, thirdId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.screens.codes", org.hamcrest.Matchers.hasItems("VIEW", "WRITE")));
        mvc.perform(get("/api/admin/roles/screen-perms").cookie(t2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.roles." + code + "[?(@.screenId == 'codes')].write").value(true));
        // 잠금 방지: 그룹 관리자의 역할·권한 화면 권한은 뺄 수 없다(400).
        mvc.perform(csrf(put("/api/admin/roles/GROUP_ADMIN/screen-perms")).cookie(t2)
                .contentType(MediaType.APPLICATION_JSON).content(perms)).andExpect(status().isBadRequest());
        // 사용 중인 역할은 지울 수 없다.
        mvc.perform(csrf(delete("/api/admin/roles/" + code)).cookie(t2)).andExpect(status().isConflict());
        mvc.perform(csrf(put("/api/admin/roles/" + code)).cookie(t2).contentType(MediaType.APPLICATION_JSON)
                .content("{\"roleName\":\"" + roleName + "\",\"permissions\":[]}")).andExpect(status().isOk());
        mvc.perform(get("/api/admin/roles").cookie(session(T002, other, thirdId))).andExpect(status().isForbidden());
    }

    private String issueKey(Cookie admin, String name, String scopes) throws Exception {
        String expires = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Seoul")).plusDays(30).toString();
        return body(mvc.perform(csrf(post("/api/admin/api-keys")).cookie(admin).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"scopes\":[" + scopes + "],\"expiresOn\":\"" + expires + "\"}"))
                .andExpect(status().isCreated()));
    }

    @Test
    void API_키는_발급한_고객사_법인_데이터만_읽고_다른_고객사_키는_관리할_수_없다() throws Exception {
        Cookie t1 = session("T001", A, adminId);
        Cookie t2 = session(T002, other, otherId);
        String issued = issueKey(t2, "IT 격리 키", "\"EMPLOYEE_READ\",\"ORG_READ\",\"ATTENDANCE_READ\"");
        String raw = JsonPath.read(issued, "$.apiKey");
        Integer keyId = JsonPath.read(issued, "$.key.keyId");
        // 원문은 저장하지 않고 해시만 둔다.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_api_key WHERE key_hash = ? OR key_prefix = ?",
                Integer.class, raw, raw)).isZero();
        assertThat(body(mvc.perform(get("/api/admin/api-keys").cookie(t2)).andExpect(status().isOk())))
                .contains("IT 격리 키").doesNotContain(raw);

        // T001 에는 T002 키가 안 보이고, 그 키 ID 로 폐기·기록 조회는 404(키는 그대로).
        assertThat(body(mvc.perform(get("/api/admin/api-keys").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("IT 격리 키");
        mvc.perform(csrf(delete("/api/admin/api-keys/" + keyId)).cookie(t1)).andExpect(status().isNotFound());
        mvc.perform(get("/api/admin/api-keys/" + keyId + "/calls").cookie(t1)).andExpect(status().isNotFound());

        // T002 키로는 T002 법인 사원만 나온다(C001 사원 없음). 쿼리로 법인을 보내도 무시한다.
        String c001EmpNo = jdbc.queryForObject("SELECT MIN(emp_no) FROM employee WHERE enter_cd = ?", String.class, A);
        String emps = body(mvc.perform(get("/open-api/v1/employees").param("enterCd", A).header("Authorization", "Bearer " + raw))
                .andExpect(status().isOk()));
        assertThat(emps).contains("S01-1903-901").contains("예시사원격리");
        if (c001EmpNo != null && !c001EmpNo.equals("S01-1903-901")) {
            assertThat(emps).doesNotContain(c001EmpNo);
        }
        // 개인정보 최소: 주소·생년월일·주민번호·연락처는 내주지 않는다.
        assertThat(emps).doesNotContain("가상시 예시구").doesNotContain("1880-01-01").doesNotContain("address")
                .doesNotContain("birth").doesNotContain("rrn").doesNotContain("phone").doesNotContain("email");
        mvc.perform(get("/open-api/v1/departments").header("Authorization", "Bearer " + raw)).andExpect(status().isOk());
        // 변경분: 미래 시각 뒤로 바뀐 사원은 없다.
        mvc.perform(get("/open-api/v1/employees").param("updatedSince", "2999-01-01T00:00:00+09:00")
                .header("Authorization", "Bearer " + raw)).andExpect(status().isOk())
                .andExpect(jsonPath("$.items", Matchers.hasSize(0)));
        // T002 는 근태 모듈을 껐다 → 범위가 있어도 403.
        mvc.perform(get("/open-api/v1/attendance/monthly").param("month", "2026-11").header("Authorization", "Bearer " + raw))
                .andExpect(status().isForbidden());
        // 호출 기록이 남는다(성공·거부).
        String calls = body(mvc.perform(get("/api/admin/api-keys/" + keyId + "/calls").cookie(t2)).andExpect(status().isOk()));
        assertThat(calls).contains("\"OK\"").contains("MODULE_OFF");

        // 폐기한 키는 401.
        mvc.perform(csrf(delete("/api/admin/api-keys/" + keyId)).cookie(t2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
        mvc.perform(get("/open-api/v1/employees").header("Authorization", "Bearer " + raw))
                .andExpect(status().isUnauthorized());
        // 키 없이·틀린 키도 401.
        mvc.perform(get("/open-api/v1/employees")).andExpect(status().isUnauthorized());
        mvc.perform(get("/open-api/v1/employees").header("Authorization", "Bearer " + raw.substring(0, raw.length() - 1) + "A"))
                .andExpect(status().isUnauthorized());
        // 세션 쿠키로는 Open API 를 못 부른다(키만 믿는다).
        mvc.perform(get("/open-api/v1/employees").cookie(t2)).andExpect(status().isUnauthorized());
    }

    @Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    @Test
    void 웹훅은_등록한_고객사_법인_이벤트만_받고_다른_고객사는_관리할_수_없다() throws Exception {
        Cookie t1 = session("T001", A, adminId);
        Cookie t2 = session(T002, other, otherId);
        // 내부 주소·http 는 등록 거부(SSRF 방지). 문서용 공개 주소(TEST-NET-3)는 DNS 없이 통과한다.
        for (String bad : new String[] {"http://203.0.113.10/hook", "https://10.0.0.1/hook", "https://127.0.0.1/hook",
                "https://169.254.169.254/latest", "https://localhost/hook"}) {
            mvc.perform(csrf(post("/api/admin/webhooks")).cookie(t2).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"url\":\"" + bad + "\",\"events\":[\"employee.updated\"]}"))
                    .andExpect(status().isBadRequest());
        }
        String registered = body(mvc.perform(csrf(post("/api/admin/webhooks")).cookie(t2)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"url\":\"https://203.0.113.10/it-hook\",\"events\":[\"employee.updated\",\"leave.requested\"]}"))
                .andExpect(status().isCreated()));
        String secret = JsonPath.read(registered, "$.secret");
        Integer hookId = JsonPath.read(registered, "$.webhook.webhookId");
        assertThat(secret).startsWith("whsec_");
        assertThat(body(mvc.perform(get("/api/admin/webhooks").cookie(t2)).andExpect(status().isOk())))
                .contains("it-hook").doesNotContain(secret);

        // 이벤트: T002 법인 사원 수정 → 전송 기록 1건(본문에 이름·주소 값 없음). 근태가 꺼진 T002 에는 휴가 이벤트를 넣지 않는다.
        events.publishEvent(new com.glassehr.webhook.WebhookEvent(other, com.glassehr.webhook.WebhookEventType.EMPLOYEE_UPDATED,
                otherEmp, otherEmp, java.util.List.of("name", "address")));
        events.publishEvent(com.glassehr.webhook.WebhookEvent.of(other, com.glassehr.webhook.WebhookEventType.LEAVE_REQUESTED,
                1L, otherEmp));
        // 다른 법인(C001) 이벤트는 T002 웹훅에 들어가지 않는다.
        events.publishEvent(com.glassehr.webhook.WebhookEvent.of(A, com.glassehr.webhook.WebhookEventType.EMPLOYEE_UPDATED,
                1L, 1L));
        String deliveries = body(mvc.perform(get("/api/admin/webhooks/" + hookId + "/deliveries").cookie(t2))
                .andExpect(status().isOk()).andExpect(jsonPath("$", Matchers.hasSize(1))));
        assertThat(deliveries).contains("employee.updated").contains("changedFields").contains("address")
                .doesNotContain("예시사원격리").doesNotContain("가상시 예시구");
        Integer deliveryId = JsonPath.read(deliveries, "$[0].deliveryId");

        // T001 에는 안 보이고, 그 ID 로 해지·기록·재전송은 404.
        assertThat(body(mvc.perform(get("/api/admin/webhooks").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("it-hook");
        mvc.perform(get("/api/admin/webhooks/" + hookId + "/deliveries").cookie(t1)).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/admin/webhooks/" + hookId + "/deliveries/" + deliveryId + "/resend")).cookie(t1))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(delete("/api/admin/webhooks/" + hookId)).cookie(t1)).andExpect(status().isNotFound());
        // 역할 없는 같은 법인 계정은 403.
        mvc.perform(get("/api/admin/webhooks").cookie(session(T002, other, thirdId))).andExpect(status().isForbidden());

        // 해지하면 기다리던 전송은 FAILED.
        mvc.perform(csrf(delete("/api/admin/webhooks/" + hookId)).cookie(t2)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"));
        assertThat(jdbc.queryForObject("SELECT delivery_status FROM tenant_webhook_delivery WHERE delivery_id = ?",
                String.class, deliveryId)).isEqualTo("FAILED");
    }

    @Test
    void SSO_설정은_세션_고객사_것만_보이고_비상용_계정은_다른_고객사_계정을_받지_않는다() throws Exception {
        // #205: T002 에 설정을 두고(암호문 자리는 아무 바이트) T001 관리자는 볼 수 없다.
        jdbc.update("INSERT INTO tenant_sso_config (tenant_id, issuer, client_id, client_secret_enc, secret_key_version,"
                + " match_by, allowed_domains, enabled_yn, updated_by) VALUES (?, 'https://idp.b.example', 'b-client',"
                + " HEXTORAW('00'), 1, 'EMAIL', 'b.example', 'N', ?)", T002, otherId);
        Cookie t1 = session("T001", A, adminId);
        mvc.perform(get("/api/admin/sso").cookie(t1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.config").value(Matchers.nullValue()));
        mvc.perform(get("/api/admin/sso").cookie(session(T002, other, otherId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.config.clientId").value("b-client"))
                .andExpect(jsonPath("$.config.clientSecret").doesNotExist());
        // T001 설정의 비상용 계정으로 T002 그룹 관리자를 넣으면 400(저장 안 됨).
        mvc.perform(csrf(put("/api/admin/sso")).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"issuer\":\"https://idp.a.example\",\"clientId\":\"a\",\"clientSecret\":\"s\","
                        + "\"matchBy\":\"EMAIL\",\"allowedDomains\":[\"a.example\"],\"enabled\":false,\"enforced\":false,"
                        + "\"breakGlassEnterCd\":\"" + other + "\",\"breakGlassLoginId\":\"" + otherId + "\"}"))
                .andExpect(status().isBadRequest());
        // 역할 없는 계정은 403.
        mvc.perform(get("/api/admin/sso").cookie(session(T002, other, thirdId))).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_sso_config WHERE tenant_id = 'T001'", Integer.class))
                .isZero();
    }

    @Test
    void 슬랙_알림_설정은_세션_고객사_것만_보이고_다른_고객사_이벤트는_넣지_않는다() throws Exception {
        // #208: T002 에 설정을 두고(암호문 자리는 아무 바이트) T001 관리자는 볼 수 없다. 주소는 응답에 없다.
        jdbc.update("INSERT INTO tenant_slack_config (tenant_id, webhook_url_enc, url_key_version, events,"
                + " sensitive_leave_label, enabled_yn, updated_by) VALUES (?, HEXTORAW('00'), 1,"
                + " 'leave.requested', '개인 일정', 'Y', ?)", T002, otherId);
        Cookie t1 = session("T001", A, adminId);
        mvc.perform(get("/api/admin/slack").cookie(t1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.config").value(Matchers.nullValue()));
        mvc.perform(get("/api/admin/slack").cookie(session(T002, other, otherId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.config.hasWebhookUrl").value(true))
                .andExpect(jsonPath("$.config.sensitiveLeaveLabel").value("개인 일정"))
                .andExpect(jsonPath("$.config.webhookUrl").doesNotExist());
        // T001 법인(C001) 휴가 이벤트는 T002 슬랙 전송 기록에 들어가지 않는다.
        events.publishEvent(com.glassehr.webhook.WebhookEvent.of(A, com.glassehr.webhook.WebhookEventType.LEAVE_REQUESTED,
                1L, 1L));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_slack_delivery WHERE tenant_id = ?", Integer.class,
                T002)).isZero();
        // 역할 없는 계정은 403.
        mvc.perform(get("/api/admin/slack").cookie(session(T002, other, thirdId))).andExpect(status().isForbidden());
    }

    @Test
    void 가져오기_묶음은_세션_법인_것만_보이고_다른_고객사_묶음은_되돌릴_수_없다() throws Exception {
        // #206: T002 법인의 가져오기 묶음(만든 건 없음)을 T001 관리자가 보거나 되돌리지 못한다(404, 그대로 APPLIED).
        jdbc.update("INSERT INTO import_batch (enter_cd, target, file_name, row_count, status, created_by, created_at)"
                + " VALUES (?, 'EMPLOYEE', 'it-isolation-b.csv', 0, 'APPLIED', ?, SYSTIMESTAMP)", other, otherId);
        Long batchId = jdbc.queryForObject("SELECT MAX(batch_id) FROM import_batch WHERE enter_cd = ?", Long.class, other);
        Cookie t1 = session("T001", A, adminId);
        assertThat(body(mvc.perform(get("/api/employees/import/batches").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("it-isolation-b.csv");
        mvc.perform(csrf(post("/api/employees/import/batches/" + batchId + "/undo")).cookie(t1))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT status FROM import_batch WHERE batch_id = ?", String.class, batchId))
                .isEqualTo("APPLIED");
        assertThat(body(mvc.perform(get("/api/employees/import/batches").cookie(session(T002, other, otherId)))
                .andExpect(status().isOk()))).contains("it-isolation-b.csv");
        // #207: 발령·근로계약 가져오기 묶음과 사원 화면 "가져온 기록"도 세션 법인 것만(다른 고객사 사원·묶음은 404).
        mvc.perform(get("/api/employees/" + otherEmp + "/imported-records").cookie(t1)).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/imports/appointments/batches/" + batchId + "/undo")).cookie(t1))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/imports/contracts/batches/" + batchId + "/undo")).cookie(t1))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT status FROM import_batch WHERE batch_id = ?", String.class, batchId))
                .isEqualTo("APPLIED");
    }

    @Test
    void 연차_지정일_노무수령_거부_수동_통지는_다른_고객사_사원에게_404() throws Exception {
        // #291: 법인은 세션에서만 꺼낸다. 다른 고객사 사원 ID 로 수동 통지·확인을 하면 404, 기록이 생기지 않는다.
        Cookie t1 = session("T001", A, adminId);
        mvc.perform(csrf(post("/api/attendance/leave-promotion-refusals/manual")).cookie(t1)
                .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                .content("{\"empId\":" + otherEmp + "}")).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/attendance/leave-promotion-refusals/999999999/ack")).cookie(t1))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM leave_promo_refusal WHERE emp_id = ?", Integer.class,
                otherEmp)).isZero();
    }

    @Test
    void 연차_촉진_설정은_세션_법인에만_저장되고_다른_법인에_보이지_않는다() throws Exception {
        // #303: 설정 API 는 법인을 요청으로 받지 않는다. 저장은 세션 법인 행·변경 기록만 남기고 다른 법인에는 없다.
        Cookie t1 = session("T001", A, adminId);
        try {
            mvc.perform(csrf(put("/api/attendance/annual-leave-promotions/settings")).cookie(t1)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("{\"effectiveFrom\":\"2099-01-01\",\"enabled\":false,\"underOneYear\":true,"
                            + "\"refusalNotice\":true,\"sendMode\":\"MANUAL\",\"secondDateRule\":\"MANUAL_ONLY\","
                            + "\"remindDays\":7,\"enterCd\":\"" + other + "\"}"))
                    .andExpect(status().isOk());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM leave_promo_setting WHERE enter_cd = ?",
                    Integer.class, other)).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM leave_promo_setting_hist WHERE enter_cd = ?",
                    Integer.class, other)).isZero();
            mvc.perform(get("/api/attendance/annual-leave-promotions/settings").cookie(t1)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.rows[0].effectiveFrom").value("2099-01-01"));
            // 통지문 양식은 세션 법인 양식만 고른다(목록에 없는 양식 = 400). 다른 법인·없는 통지의 PDF = 404.
            mvc.perform(csrf(put("/api/attendance/annual-leave-promotions/settings")).cookie(t1)
                    .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                    .content("{\"effectiveFrom\":\"2099-01-01\",\"enabled\":false,\"underOneYear\":true,"
                            + "\"refusalNotice\":true,\"sendMode\":\"MANUAL\",\"secondDateRule\":\"MANUAL_ONLY\","
                            + "\"remindDays\":7,\"firstTemplateId\":999999999}"))
                    .andExpect(status().isBadRequest());
            mvc.perform(get("/api/attendance/annual-leave-promotions/notices/999999999/pdf").cookie(t1))
                    .andExpect(status().isNotFound());
        } finally {
            jdbc.update("DELETE FROM leave_promo_setting_hist WHERE enter_cd = ? AND effective_from = DATE '2099-01-01'", A);
            jdbc.update("DELETE FROM leave_promo_setting WHERE enter_cd = ? AND effective_from = DATE '2099-01-01'", A);
        }
    }

    @Test
    void 대상자_조건_미리보기는_세션_법인_사원만_보고_다른_법인_사원은_넣을_수_없다() throws Exception {
        // #212: 조건 없는 미리보기에 다른 고객사 사원이 나오지 않고, 포함 목록에 넣으면 없는 사원(400).
        Cookie t1 = session("T001", A, adminId);
        String res = body(mvc.perform(csrf(post("/api/target-rules/preview")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"rule\":{\"version\":1},\"size\":200}"))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<Integer>>read(res, "$.items[*].empId")).doesNotContain((int) otherEmp);
        mvc.perform(csrf(post("/api/target-rules/preview")).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"rule\":{\"version\":1,\"include\":[" + otherEmp + "]}}"))
                .andExpect(status().isBadRequest());
        // 사업장 선택지도 세션 법인 것만(다른 고객사 사업장 이름이 나오지 않음)
        assertThat(body(mvc.perform(get("/api/target-rules/sites").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("B 본사(예시)");
    }

    @Test
    void 신청서_양식은_세션_법인_것만_보이고_다른_고객사_양식은_404다() throws Exception {
        // #217: T002 법인 양식을 T001 관리자가 목록에서 보지 못하고, 버전·수정·제출은 없는 양식(404).
        jdbc.update("INSERT INTO form_def (enter_cd, form_key, form_name, created_by, updated_by)"
                + " VALUES (?, 'ITOTHER', 'IT 다른 고객사 양식', ?, ?)", other, otherId, otherId);
        Long formId = jdbc.queryForObject("SELECT form_id FROM form_def WHERE enter_cd = ? AND form_key = 'ITOTHER'",
                Long.class, other);
        Cookie t1 = session("T001", A, adminId);
        assertThat(body(mvc.perform(get("/api/forms").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("ITOTHER");
        mvc.perform(get("/api/forms/" + formId + "/versions").cookie(t1)).andExpect(status().isNotFound());
        mvc.perform(csrf(put("/api/forms/" + formId)).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"가로채기\"}")).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/forms/" + formId + "/versions")).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"effectiveFrom\":\"2099-01-01\",\"fields\":[{\"key\":\"a\",\"label\":\"가\",\"type\":\"TEXT\"}]}"))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/form-requests")).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"formId\":" + formId + ",\"values\":{}}")).andExpect(status().isNotFound());
        // #294: 다른 고객사 신청서의 결재자 확인 칸도 체크하지 못한다(없는 신청서와 같이 404).
        jdbc.update("INSERT INTO form_def_version (enter_cd, form_id, version_no, fields_json, link_type,"
                + " effective_from, created_by) VALUES (?, ?, 1, '[]', 'NONE', DATE '2026-01-01', ?)",
                other, formId, otherId);
        Long versionId = jdbc.queryForObject("SELECT version_id FROM form_def_version WHERE enter_cd = ? AND form_id = ?",
                Long.class, other, formId);
        jdbc.update("INSERT INTO form_request (enter_cd, form_id, version_id, emp_id, title, values_json, status,"
                + " submitted_at) VALUES (?, ?, ?, ?, 'IT 다른 고객사 신청', '{}', 'IN_PROGRESS', SYSTIMESTAMP)",
                other, formId, versionId, otherEmp);
        Long requestId = jdbc.queryForObject("SELECT request_id FROM form_request WHERE enter_cd = ? AND form_id = ?",
                Long.class, other, formId);
        mvc.perform(csrf(put("/api/form-requests/" + requestId + "/checks")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"checks\":{\"taxFree\":true}}"))
                .andExpect(status().isNotFound());
        // #298: 다른 고객사 양식의 신청서 목록·승인 후 취소도 없는 양식(404)이고, 급여항목 목록에 그 법인 항목이 없다.
        mvc.perform(get("/api/forms/" + formId + "/requests").cookie(t1)).andExpect(status().isNotFound());
        jdbc.update("UPDATE form_request SET status = 'APPROVED', decided_at = SYSTIMESTAMP WHERE request_id = ?",
                requestId);
        mvc.perform(csrf(post("/api/forms/" + formId + "/requests/" + requestId + "/cancel")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"가로채기\"}"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT status FROM form_request WHERE request_id = ?", String.class,
                requestId)).isEqualTo("APPROVED");
        assertThat(body(mvc.perform(get("/api/forms/pay-items").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("IT_OTHER_ITEM");
        assertThat(jdbc.queryForObject("SELECT form_name FROM form_def WHERE form_id = ?", String.class, formId))
                .isEqualTo("IT 다른 고객사 양식");
    }

    @Test
    void 문서_양식과_발급_문서는_세션_법인_것만_보이고_다른_고객사_것은_404다() throws Exception {
        // #221: T002 법인 문서 양식·발급본을 T001 관리자가 보거나 고치거나 내려받을 수 없고, T002 사원으로 발급할 수 없다.
        String body = "<p>{{document.no}} {{employee.name}} {{enter.name}}</p>";
        jdbc.update("INSERT INTO doc_template (enter_cd, doc_kind, template_name, created_by, updated_by)"
                + " VALUES (?, 'EMPLOYMENT_CERT', 'IT 다른 고객사 문서', ?, ?)", other, otherId, otherId);
        Long otherTpl = jdbc.queryForObject("SELECT template_id FROM doc_template WHERE enter_cd = ?"
                + " AND template_name = 'IT 다른 고객사 문서'", Long.class, other);
        jdbc.update("INSERT INTO doc_template_version (enter_cd, template_id, version_no, body_html, effective_from,"
                + " created_by) VALUES (?, ?, 1, ?, DATE '2000-01-01', ?)", other, otherTpl, body, otherId);
        Long otherVer = jdbc.queryForObject("SELECT version_id FROM doc_template_version WHERE enter_cd = ?"
                + " AND template_id = ?", Long.class, other, otherTpl);
        byte[] otherPdf = "%PDF-it-other".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        jdbc.update("INSERT INTO doc_issue (enter_cd, doc_no, template_id, version_id, doc_kind, emp_id, pdf_content,"
                + " pdf_sha256, issued_by, issued_at) VALUES (?, 'DOC-IT-OTHER', ?, ?, 'EMPLOYMENT_CERT', ?, ?, ?, ?,"
                + " SYSTIMESTAMP)", other, otherTpl, otherVer, otherEmp, otherPdf,
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(otherPdf)),
                otherId);
        Long otherIssue = jdbc.queryForObject("SELECT issue_id FROM doc_issue WHERE enter_cd = ? AND doc_no = 'DOC-IT-OTHER'",
                Long.class, other);
        Cookie t1 = session("T001", A, adminId);
        assertThat(body(mvc.perform(get("/api/document-templates").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("IT 다른 고객사 문서");
        mvc.perform(get("/api/document-templates/" + otherTpl + "/versions").cookie(t1)).andExpect(status().isNotFound());
        mvc.perform(csrf(put("/api/document-templates/" + otherTpl)).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"가로채기\"}")).andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/document-templates/" + otherTpl + "/versions")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"effectiveFrom\":\"2099-01-01\",\"bodyHtml\":\"" + body + "\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/document-templates/" + otherTpl + "/issues")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"empId\":" + otherEmp + "}"))
                .andExpect(status().isNotFound());
        // 자기 법인 양식이라도 다른 고객사 사원으로는 발급하지 못한다.
        String mine = body(mvc.perform(csrf(post("/api/document-templates")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"kind\":\"EMPLOYMENT_CERT\",\"name\":\"IT 내 양식\"}")).andExpect(status().isCreated()));
        long myTpl = ((Number) JsonPath.read(mine, "$.templateId")).longValue();
        mvc.perform(csrf(post("/api/document-templates/" + myTpl + "/versions")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"effectiveFrom\":\"2000-01-01\",\"bodyHtml\":\"" + body + "\"}"))
                .andExpect(status().isCreated());
        mvc.perform(csrf(post("/api/document-templates/" + myTpl + "/issues")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"empId\":" + otherEmp + "}"))
                .andExpect(status().isNotFound());
        assertThat(body(mvc.perform(get("/api/document-issues").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("DOC-IT-OTHER");
        mvc.perform(get("/api/document-issues/" + otherIssue + "/pdf").cookie(t1)).andExpect(status().isNotFound());
        // #222 셀프 발급: 내 발급 기록·내려받기에도 다른 고객사 문서는 없다.
        assertThat(body(mvc.perform(get("/api/document-issues/mine").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("DOC-IT-OTHER");
        mvc.perform(get("/api/document-issues/mine/" + otherIssue + "/pdf").cookie(t1)).andExpect(status().isNotFound());
        mvc.perform(csrf(multipart("/api/document-issues/verify").file(
                new org.springframework.mock.web.MockMultipartFile("file", "x.pdf", "application/pdf", otherPdf)))
                .cookie(t1)).andExpect(status().isOk()).andExpect(jsonPath("$.valid").value(false));
        assertThat(jdbc.queryForObject("SELECT template_name FROM doc_template WHERE template_id = ?", String.class,
                otherTpl)).isEqualTo("IT 다른 고객사 문서");
    }

    @Test
    void 작업_기간_단계와_마감_후_수정_요청은_세션_법인_것만_다룬다() throws Exception {
        // #219: T002 법인의 근태 월 마감·수정 요청을 T001 관리자가 보거나 되돌리거나 처리할 수 없다.
        jdbc.update("INSERT INTO work_period (enter_cd, period_kind, period_month, stage, updated_by)"
                + " VALUES (?, 'ATTENDANCE_MONTH', '209811', 'CLOSED', ?)", other, otherId);
        jdbc.update("INSERT INTO work_period_correction (enter_cd, period_kind, period_month, requester_emp_id,"
                + " requester_login_id, content, status) VALUES (?, 'ATTENDANCE_MONTH', '209811', ?, ?, 'IT 다른 고객사 요청',"
                + " 'APPROVED')", other, otherEmp, otherId);
        Long corrId = jdbc.queryForObject("SELECT correction_id FROM work_period_correction WHERE enter_cd = ?",
                Long.class, other);
        Cookie t1 = session("T001", A, adminId);
        mvc.perform(get("/api/work-periods/ATTENDANCE_MONTH/2098-11").cookie(t1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("OPEN"));
        mvc.perform(csrf(post("/api/work-periods/ATTENDANCE_MONTH/2098-11/revert")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"from\":\"CLOSED\",\"reason\":\"가로채기\"}"))
                .andExpect(status().isConflict());
        assertThat(body(mvc.perform(get("/api/work-periods/corrections").cookie(t1)).andExpect(status().isOk())))
                .doesNotContain("IT 다른 고객사 요청");
        mvc.perform(csrf(post("/api/work-periods/corrections/" + corrId + "/resolve")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"resolution\":\"RETRO\"}"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT stage FROM work_period WHERE enter_cd = ? AND period_month = '209811'",
                String.class, other)).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("SELECT status FROM work_period_correction WHERE correction_id = ?",
                String.class, corrId)).isEqualTo("APPROVED");
        jdbc.update("DELETE FROM work_period WHERE enter_cd = ? AND period_month = '209811'", A);
        // #220: 마감 기간 일정도 세션 법인 것만 보고 바꾼다.
        jdbc.update("INSERT INTO work_period_schedule (enter_cd, period_kind, review_day, close_day, auto_advance,"
                + " updated_by) VALUES (?, 'ATTENDANCE_MONTH', 2, 9, 'Y', ?)", other, otherId);
        jdbc.update("DELETE FROM work_period_schedule WHERE enter_cd = ?", A);
        mvc.perform(get("/api/work-periods/ATTENDANCE_MONTH/schedule").cookie(t1)).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false));
        mvc.perform(csrf(put("/api/work-periods/ATTENDANCE_MONTH/schedule")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reviewDay\":1,\"closeDay\":5}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.closeDay").value(5));
        assertThat(jdbc.queryForObject("SELECT close_day FROM work_period_schedule WHERE enter_cd = ?",
                Integer.class, other)).isEqualTo(9);
        assertThat(jdbc.queryForObject("SELECT close_day FROM work_period_schedule WHERE enter_cd = ?",
                Integer.class, A)).isEqualTo(5);
        jdbc.update("DELETE FROM work_period_schedule WHERE enter_cd IN (?, ?)", A, other);
    }

    @Test
    void 급여_입력_원장은_세션_법인_것만_보이고_다른_고객사_행과_사원은_다룰_수_없다() throws Exception {
        // #216: T002 법인의 원장 행을 T001 관리자가 보거나 취소하거나, T002 사원에게 수기 입력할 수 없다.
        jdbc.update("INSERT INTO payroll_input (enter_cd, emp_id, pay_month, item_code, quantity, unit, source_type,"
                + " source_ref, reason, created_by) VALUES (?, ?, '209811', 'OVERTIME_MIN', 60, 'MINUTE', 'MANUAL',"
                + " '209811', 'IT 다른 고객사 원장', ?)", other, otherEmp, otherId);
        Long inputId = jdbc.queryForObject("SELECT input_id FROM payroll_input WHERE enter_cd = ?", Long.class, other);
        Cookie t1 = session("T001", A, adminId);
        assertThat(body(mvc.perform(get("/api/payroll-inputs/2098-11").param("includeCancelled", "true").cookie(t1))
                .andExpect(status().isOk()))).doesNotContain("IT 다른 고객사 원장");
        mvc.perform(csrf(post("/api/payroll-inputs/" + inputId + "/cancel")).cookie(t1)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"가로채기\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(csrf(post("/api/payroll-inputs")).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"empId\":" + otherEmp + ",\"payMonth\":\"2098-11\",\"itemCode\":\"OVERTIME_MIN\","
                        + "\"value\":60,\"reason\":\"가로채기\"}"))
                .andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT status FROM payroll_input WHERE input_id = ?", String.class, inputId))
                .isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payroll_input WHERE emp_id = ?", Integer.class, otherEmp))
                .isEqualTo(1);
        jdbc.update("DELETE FROM work_period WHERE enter_cd = ? AND period_month = '209811'", A);
        // #426: 연차 미사용 일수 반영은 세션 법인 사원만 본다 — 다른 고객사 퇴직자의 남은 연차를 넣지 않는다.
        jdbc.update("UPDATE employee SET retire_date = DATE '2026-11-15', retire_reason_code = 'VOLUNTARY',"
                + " record_retention_until = DATE '2029-11-15' WHERE emp_id = ?", otherEmp);
        try {
            mvc.perform(csrf(post("/api/payroll-inputs/2026-11/annual-leave-unused")).cookie(t1))
                    .andExpect(status().isOk());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payroll_input WHERE emp_id = ?"
                    + " AND item_code = 'ANNUAL_LEAVE_UNUSED_DAY'", Integer.class, otherEmp)).isZero();
        } finally {
            jdbc.update("UPDATE employee SET retire_date = NULL, retire_reason_code = NULL,"
                    + " record_retention_until = NULL WHERE emp_id = ?", otherEmp);
            jdbc.update("DELETE FROM payroll_input WHERE enter_cd = ? AND item_code = 'ANNUAL_LEAVE_UNUSED_DAY'", A);
            jdbc.update("DELETE FROM work_period WHERE enter_cd = ? AND period_month = '202611'", A);
        }
    }

    @Test
    void 급여항목은_세션_법인_것만_보이고_다른_고객사_항목은_고치거나_지울_수_없다() throws Exception {
        // #297: T002 법인의 급여항목을 T001 관리자가 보거나 수정·삭제할 수 없다(404).
        jdbc.update("INSERT INTO pay_item (enter_cd, item_code, item_name, item_kind, effective_from, created_by)"
                + " VALUES (?, 'IT_OTHER_PAY', 'IT 다른 고객사 항목', 'PAY', DATE '2098-01-01', ?)", other, otherId);
        Long id = jdbc.queryForObject("SELECT pay_item_id FROM pay_item WHERE enter_cd = ? AND item_code = 'IT_OTHER_PAY'",
                Long.class, other);
        try {
            Cookie t1 = session("T001", A, adminId);
            assertThat(body(mvc.perform(get("/api/pay-items").cookie(t1)).andExpect(status().isOk())))
                    .doesNotContain("IT 다른 고객사 항목");
            mvc.perform(csrf(put("/api/pay-items/" + id)).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"itemName\":\"가로채기\",\"itemKind\":\"PAY\",\"effectiveFrom\":\"2098-01-01\"}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(delete("/api/pay-items/" + id)).cookie(t1)).andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT item_name FROM pay_item WHERE pay_item_id = ?", String.class, id))
                    .isEqualTo("IT 다른 고객사 항목");
        } finally {
            jdbc.update("DELETE FROM pay_item WHERE enter_cd = ? AND item_code = 'IT_OTHER_PAY'", other);
        }
    }

    @Test
    void 급여_차수는_세션_법인_것만_보이고_다른_고객사_차수는_보거나_바꿀_수_없다() throws Exception {
        // #416: T002 법인의 급여 차수를 T001 관리자가 보거나 수정·진행·되돌리기·삭제할 수 없다(404).
        jdbc.update("INSERT INTO pay_run (enter_cd, pay_month, run_seq, run_kind, run_name, pay_date, created_by)"
                + " VALUES (?, '209801', 1, 'BONUS', 'IT 다른 고객사 차수', DATE '2098-01-25', ?)", other, otherId);
        Long id = jdbc.queryForObject("SELECT run_id FROM pay_run WHERE enter_cd = ? AND pay_month = '209801'",
                Long.class, other);
        try {
            Cookie t1 = session("T001", A, adminId);
            assertThat(body(mvc.perform(get("/api/pay-runs?from=2097-01&to=2099-01").cookie(t1))
                    .andExpect(status().isOk()))).doesNotContain("IT 다른 고객사 차수");
            jdbc.update("UPDATE pay_run SET stage = 'CONFIRMED' WHERE enter_cd = ? AND run_id = ?", other, id);
            try {
                mvc.perform(get("/api/pay-runs/archive?from=2098-01&to=2098-01").cookie(t1))
                        .andExpect(status().isNotFound());
            } finally {
                jdbc.update("UPDATE pay_run SET stage = 'INPUT' WHERE enter_cd = ? AND run_id = ?", other, id);
            }
            mvc.perform(get("/api/pay-runs/" + id).cookie(t1)).andExpect(status().isNotFound());
            mvc.perform(csrf(put("/api/pay-runs/" + id)).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"runName\":\"가로채기\",\"payDate\":\"2098-01-25\"}")).andExpect(status().isNotFound());
            mvc.perform(csrf(post("/api/pay-runs/" + id + "/targets/reload")).cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(post("/api/pay-runs/" + id + "/advance")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"from\":\"INPUT\"}"))
                    .andExpect(status().isNotFound());
            // #417: 다른 고객사 차수 계산·결과 조회도 404
            mvc.perform(csrf(post("/api/pay-runs/" + id + "/calculate")).cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(get("/api/pay-runs/" + id + "/results").cookie(t1)).andExpect(status().isNotFound());
            // #420: 다른 고객사 차수 급여대장·엑셀 내려받기도 404
            mvc.perform(get("/api/pay-runs/" + id + "/ledger").cookie(t1)).andExpect(status().isNotFound());
            mvc.perform(get("/api/pay-runs/" + id + "/ledger/export").cookie(t1)).andExpect(status().isNotFound());
            for (String path : List.of("choices", "compare", "compare/export")) {
                mvc.perform(get("/api/pay-runs/" + id + "/ledger/" + path).param("baseId", "1").cookie(t1))
                        .andExpect(status().isNotFound());
            }
            // #421: 다른 고객사 차수 명세서 공개 상태·공개·공개 취소, 본인 명세서·PDF 로 열기도 404
            mvc.perform(get("/api/pay-runs/" + id + "/slips").cookie(t1)).andExpect(status().isNotFound());
            mvc.perform(csrf(post("/api/pay-runs/" + id + "/slips/publish")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"acknowledged\":true}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(delete("/api/pay-runs/" + id + "/slips/publish")).cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(get("/api/me/payslips/" + id).cookie(t1)).andExpect(status().isNotFound());
            mvc.perform(get("/api/me/payslips/" + id + "/pdf").cookie(t1)).andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_slip_publish WHERE enter_cd = ? AND run_id = ?",
                    Integer.class, other, id)).isZero();
            // #423: 다른 고객사 차수의 외부 결과 묶음·대조표·내려받기·가져오기도 404
            mvc.perform(csrf(put("/api/pay-runs/" + id + "/calc-mode")).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                    .content("{\"calcMode\":\"EXTERNAL\",\"batchId\":1}")).andExpect(status().isNotFound());
            mvc.perform(get("/api/pay-runs/" + id + "/ext-results").cookie(t1)).andExpect(status().isNotFound());
            mvc.perform(get("/api/pay-runs/" + id + "/ext-results/reconciliation").cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(get("/api/pay-runs/" + id + "/ext-results/reconciliation/export").cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(multipart("/api/pay-runs/" + id + "/ext-results")
                    .file(new org.springframework.mock.web.MockMultipartFile("file", "ext.csv", "text/csv",
                            "사번\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)))).cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(delete("/api/pay-runs/" + id)).cookie(t1)).andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT run_name FROM pay_run WHERE enter_cd = ? AND run_id = ?",
                    String.class, other, id)).isEqualTo("IT 다른 고객사 차수");
        } finally {
            jdbc.update("DELETE FROM pay_run WHERE enter_cd = ? AND pay_month = '209801'", other);
        }
    }

    @Test
    void 사원_급여_정보는_다른_고객사_사원_것을_보거나_고치거나_계좌_원문을_볼_수_없다() throws Exception {
        // #415: T002 법인 사원의 임금 이력·지급 계좌를 T001 관리자가 상세·수정·삭제·원문 보기 → 404, 값 불변.
        jdbc.update("INSERT INTO pay_emp_wage (enter_cd, emp_id, wage_type, amount, effective_from, created_by)"
                + " VALUES (?, ?, 'MONTHLY', 1, DATE '2098-01-01', ?)", other, otherEmp, otherId);
        jdbc.update("INSERT INTO pay_emp_account (enter_cd, emp_id, bank_code, account_no_enc, key_version,"
                + " account_no_masked, holder_name, effective_from, created_by) VALUES (?, ?, 'IT_BANK',"
                + " HEXTORAW('00112233445566778899AABBCCDDEEFF00112233445566778899'), 1, '****0000', 'IT 예금주',"
                + " DATE '2098-01-01', ?)", other, otherEmp, otherId);
        Long wageId = jdbc.queryForObject("SELECT wage_id FROM pay_emp_wage WHERE enter_cd = ? AND emp_id = ?",
                Long.class, other, otherEmp);
        Long acctId = jdbc.queryForObject("SELECT account_id FROM pay_emp_account WHERE enter_cd = ? AND emp_id = ?",
                Long.class, other, otherEmp);
        // #570: 외국인근로자 단일세율 신청도 다른 고객사 것은 고치거나 지울 수 없다.
        jdbc.update("INSERT INTO pay_emp_foreign_flat (enter_cd, emp_id, pay_kind, first_work_date, applied_on,"
                + " effective_from, created_by) VALUES (?, ?, 'REGULAR', DATE '2098-01-01', DATE '2098-01-01',"
                + " DATE '2098-01-01', ?)", other, otherEmp, otherId);
        Long flatId = jdbc.queryForObject("SELECT foreign_flat_id FROM pay_emp_foreign_flat WHERE enter_cd = ?"
                + " AND emp_id = ?", Long.class, other, otherEmp);
        try {
            Cookie t1 = session("T001", A, adminId);
            mvc.perform(csrf(post("/api/pay-emp-info/" + otherEmp + "/foreign-flats")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"firstWorkDate\":\"2098-01-01\",\"appliedOn\":\"2098-01-01\",\"effectiveFrom\":\"2099-01-01\"}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(put("/api/pay-emp-info/foreign-flats/" + flatId)).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"firstWorkDate\":\"2098-01-01\",\"appliedOn\":\"2098-01-01\",\"effectiveFrom\":\"2098-06-01\"}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(delete("/api/pay-emp-info/foreign-flats/" + flatId)).cookie(t1))
                    .andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_foreign_flat WHERE foreign_flat_id = ?"
                    + " AND effective_from = DATE '2098-01-01'", Integer.class, flatId)).isEqualTo(1);
            assertThat(body(mvc.perform(get("/api/pay-emp-info").param("asOf", "2098-01-02").cookie(t1))
                    .andExpect(status().isOk()))).doesNotContain("IT 예금주");
            mvc.perform(get("/api/pay-emp-info/" + otherEmp).cookie(t1)).andExpect(status().isNotFound());
            String severance = "/api/pay-emp-info/" + otherEmp + "/severance";
            mvc.perform(get(severance).cookie(t1)).andExpect(status().isNotFound());
            mvc.perform(csrf(put(severance)).cookie(t1).contentType("application/json").content("{}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(post(severance + "/calculate")).cookie(t1).contentType("application/json").content("{}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(post("/api/pay-emp-info/" + otherEmp + "/wages")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"wageType\":\"MONTHLY\",\"amount\":2,\"effectiveFrom\":\"2099-01-01\"}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(put("/api/pay-emp-info/wages/" + wageId)).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"wageType\":\"ANNUAL\",\"amount\":2,\"effectiveFrom\":\"2098-01-01\"}"))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(delete("/api/pay-emp-info/accounts/" + acctId)).cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(post("/api/pay-emp-info/accounts/" + acctId + "/reveal")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"가로채기 시도\"}"))
                    .andExpect(status().isNotFound());
            // #514: 연봉 구성·인상 시뮬레이션·승인 반영도 다른 법인 사원은 404, 임금 이력 불변.
            mvc.perform(get("/api/pay-salary-raise/" + otherEmp + "/composition").cookie(t1))
                    .andExpect(status().isNotFound());
            String raise = "{\"effectiveFrom\":\"2099-01-01\",\"targets\":[{\"empId\":" + otherEmp
                    + "}],\"mode\":\"RATE\",\"value\":5,\"expectedAfterTotal\":12}";
            mvc.perform(csrf(post("/api/pay-salary-raise/simulate")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON).content(raise)).andExpect(status().isNotFound());
            mvc.perform(csrf(post("/api/pay-salary-raise/apply")).cookie(t1)
                    .contentType(MediaType.APPLICATION_JSON).content(raise)).andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT wage_type FROM pay_emp_wage WHERE wage_id = ?", String.class,
                    wageId)).isEqualTo("MONTHLY");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_wage WHERE emp_id = ?", Integer.class,
                    otherEmp)).isEqualTo(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_emp_account WHERE account_id = ?",
                    Integer.class, acctId)).isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM pay_emp_foreign_flat WHERE enter_cd = ? AND emp_id = ?", other, otherEmp);
            jdbc.update("DELETE FROM pay_emp_account WHERE enter_cd = ? AND emp_id = ?", other, otherEmp);
            jdbc.update("DELETE FROM pay_emp_wage WHERE enter_cd = ? AND emp_id = ?", other, otherEmp);
        }
    }

    @Test
    void 급여_기초_데이터는_다른_고객사_묶음을_보거나_되돌릴_수_없다() throws Exception {
        // #422: T002 법인의 기초 데이터(올해 누계)와 그 가져오기 묶음을 T001 관리자가 안내 개수·묶음 목록에서 보거나 되돌리지 못한다(404).
        jdbc.update("INSERT INTO pay_opening_month (enter_cd, emp_id, pay_month, taxable, created_by)"
                + " VALUES (?, ?, '209801', 1, ?)", other, otherEmp, otherId);
        jdbc.update("INSERT INTO import_batch (enter_cd, target, file_name, row_count, status, created_by, created_at)"
                + " VALUES (?, 'PAY_OPENING_MONTH', 'it-opening-b.csv', 1, 'APPLIED', ?, SYSTIMESTAMP)", other, otherId);
        Long batchId = jdbc.queryForObject("SELECT MAX(batch_id) FROM import_batch WHERE enter_cd = ?"
                + " AND target = 'PAY_OPENING_MONTH'", Long.class, other);
        try {
            Cookie t1 = session("T001", A, adminId);
            mvc.perform(get("/api/pay-opening/readiness").cookie(t1)).andExpect(status().isOk())
                    .andExpect(jsonPath("$.openingMonths").value(0));
            assertThat(body(mvc.perform(get("/api/pay-opening/months/import/batches").cookie(t1))
                    .andExpect(status().isOk()))).doesNotContain("it-opening-b.csv");
            mvc.perform(csrf(post("/api/pay-opening/months/import/batches/" + batchId + "/undo")).cookie(t1))
                    .andExpect(status().isNotFound());
            mvc.perform(csrf(post("/api/pay-opening/wages/import/batches/" + batchId + "/undo")).cookie(t1))
                    .andExpect(status().isNotFound());
            assertThat(jdbc.queryForObject("SELECT status FROM import_batch WHERE batch_id = ?", String.class,
                    batchId)).isEqualTo("APPLIED");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM pay_opening_month WHERE enter_cd = ?",
                    Integer.class, other)).isEqualTo(1);
        } finally {
            jdbc.update("DELETE FROM import_batch WHERE batch_id = ?", batchId);
            jdbc.update("DELETE FROM pay_opening_month WHERE enter_cd = ?", other);
        }
    }

    @Test
    void 근태_정정은_다른_고객사_사원에게_직권으로_넣거나_이력을_볼_수_없다() throws Exception {
        // #32: T001 관리자가 T002 법인 사원 번호로 직권 정정·이력 조회 → 없는 사원(404), 행이 생기지 않는다.
        Cookie t1 = session("T001", A, adminId);
        mvc.perform(csrf(post("/api/attendance/corrections/direct")).cookie(t1).contentType(MediaType.APPLICATION_JSON)
                .content("{\"empId\":" + otherEmp + ",\"workDate\":\"2020-03-02\",\"inAt\":\"2020-03-02T09:00:00\","
                        + "\"outAt\":\"2020-03-02T18:00:00\",\"reason\":\"가로채기\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/attendance/corrections").cookie(t1).param("empId", String.valueOf(otherEmp))
                .param("from", "2020-03-01").param("to", "2020-03-31")).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM attendance_correction WHERE emp_id = ?", Integer.class,
                otherEmp)).isZero();
    }

    @Test
    void 휴가_신청은_다른_고객사_사원의_캘린더와_잔여를_볼_수_없다() throws Exception {
        // #34: T001 관리자가 T002 법인 사원 번호로 휴가 캘린더·잔여 조회 → 없는 사원(404).
        Cookie t1 = session("T001", A, adminId);
        mvc.perform(get("/api/attendance/leaves").cookie(t1).param("empId", String.valueOf(otherEmp))
                .param("from", "2020-03-01").param("to", "2020-03-31")).andExpect(status().isNotFound());
        mvc.perform(get("/api/attendance/leaves/balance").cookie(t1).param("empId", String.valueOf(otherEmp)))
                .andExpect(status().isNotFound());
    }

    @Test
    void 집계_수정과_취소_이력은_서울_시각으로_저장한다() {
        var store = new WorkSummaryOverrideStore(jdbc);
        var date = java.time.LocalDate.of(2099, 3, 2);
        String now = "SELECT CAST(SYSTIMESTAMP AT TIME ZONE 'Asia/Seoul' AS TIMESTAMP) FROM dual";
        var before = jdbc.queryForObject(now, java.sql.Timestamp.class).toLocalDateTime();
        try {
            store.insert(A, adminEmp, date, WorkSummaryOverrideItem.WORKED, 540, 480, false, "정정", "MANUAL", "it");
            store.insert(A, adminEmp, date, WorkSummaryOverrideItem.WORKED, null, 480, true, "취소", "MANUAL", "it");
            var after = jdbc.queryForObject(now, java.sql.Timestamp.class).toLocalDateTime();
            assertThat(store.history(A, adminEmp, date)).hasSize(2)
                    .allSatisfy(entry -> assertThat(entry.createdAt()).isBetween(before, after));
        } finally {
            jdbc.update("DELETE FROM work_summary_override WHERE enter_cd = ? AND emp_id = ?", A, adminEmp);
        }
    }

    @Test
    void 월근태_API는_수정과_취소를_각각_변경분으로_반환한다() throws Exception {
        String raw = JsonPath.read(issueKey(session("T001", A, adminId), "IT 근태 키", "\"ATTENDANCE_READ\""), "$.apiKey");
        try {
            jdbc.update("""
                    INSERT INTO attendance_daily_summary (enter_cd, emp_id, work_date, day_kind, contract_minutes,
                        break_minutes, worked_minutes, recognized_minutes, regular_minutes, extra_minutes,
                        overtime_minutes, night_minutes, holiday_minutes, holiday_excess_minutes, overtime_rate,
                        night_rate, holiday_rate, holiday_excess_rate, calculated_by, calculated_at)
                    VALUES (?, ?, DATE '2099-03-02', 'WORKDAY', 480, 60, 540, 540, 480, 0, 60, 0, 0, 0,
                            0, 0, 0, 0, 'it', TIMESTAMP '2099-03-02 18:00:00')
                    """, A, adminEmp);
            String edit = """
                    INSERT INTO work_summary_override (enter_cd, emp_id, work_date, item, value_minutes,
                        cancel_yn, reason, source, created_by, created_at)
                    VALUES (?, ?, DATE '2099-03-02', 'OVERTIME', ?, ?, '테스트', 'MANUAL', 'it', ?)
                    """;
            jdbc.update(edit, A, adminEmp, 90, "N", java.sql.Timestamp.valueOf("2099-03-02 19:00:00"));
            mvc.perform(get("/open-api/v1/attendance/monthly").param("month", "2099-03")
                    .param("updatedSince", "2099-03-02T18:00:00+09:00").header("Authorization", "Bearer " + raw))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].overtimeMinutes").value(90));
            jdbc.update(edit, A, adminEmp, null, "Y", java.sql.Timestamp.valueOf("2099-03-02 20:00:00"));
            mvc.perform(get("/open-api/v1/attendance/monthly").param("month", "2099-03")
                    .param("updatedSince", "2099-03-02T19:00:00+09:00").header("Authorization", "Bearer " + raw))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].overtimeMinutes").value(60));
        } finally {
            jdbc.update("DELETE FROM work_summary_override WHERE enter_cd = ? AND emp_id = ?", A, adminEmp);
            jdbc.update("DELETE FROM attendance_daily_summary WHERE enter_cd = ? AND emp_id = ?", A, adminEmp);
        }
    }

    @Test
    void 급여_연계_자료는_세션_법인의_마감_확정본만_내보낸다() throws Exception {
        // #427: 다른 고객사(T002) 법인이 마감한 달이라도 세션 법인(C001)이 마감하지 않았으면 409, 마감하면 C001 사원만.
        Cookie t1 = session("T001", A, adminId);
        String period = "INSERT INTO work_period (enter_cd, period_kind, period_month, stage, updated_by)"
                + " VALUES (?, 'ATTENDANCE_MONTH', '209904', 'CLOSED', 'it')";
        String head = "INSERT INTO attendance_month_close (enter_cd, period_month, close_seq, emp_count, closed_by)"
                + " VALUES (?, '209904', 1, 1, 'it')";
        String row = "INSERT INTO attendance_month_close_emp (enter_cd, period_month, close_seq, emp_id, scheduled_days,"
                + " worked_days, leave_minutes, recognized_minutes, regular_minutes, extra_minutes, overtime_minutes,"
                + " night_minutes, holiday_minutes, holiday_excess_minutes) VALUES (?, '209904', 1, ?, 20, 20, 0, 9600,"
                + " 9600, 0, 0, 0, 0, 0)";
        String otherNo = jdbc.queryForObject("SELECT emp_no FROM employee WHERE enter_cd = ? AND emp_id = ?",
                String.class, other, otherEmp);
        String adminNo = jdbc.queryForObject("SELECT emp_no FROM employee WHERE enter_cd = ? AND emp_id = ?",
                String.class, A, adminEmp);
        try {
            jdbc.update(period, other);
            jdbc.update(head, other);
            jdbc.update(row, other, otherEmp);
            mvc.perform(get("/api/attendance/month-close/2099-04/payroll-export").cookie(t1))
                    .andExpect(status().isConflict());
            jdbc.update(period, A);
            jdbc.update(head, A);
            jdbc.update(row, A, adminEmp);
            String csv = mvc.perform(get("/api/attendance/month-close/2099-04/payroll-export").cookie(t1))
                    .andExpect(status().isOk()).andReturn().getResponse()
                    .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(csv).contains(adminNo + ",").doesNotContain(otherNo + ",");
        } finally {
            for (String enter : List.of(A, other)) {
                jdbc.update("DELETE FROM attendance_month_close_emp WHERE enter_cd = ? AND period_month = '209904'", enter);
                jdbc.update("DELETE FROM attendance_month_close WHERE enter_cd = ? AND period_month = '209904'", enter);
                jdbc.update("DELETE FROM work_period WHERE enter_cd = ? AND period_month = '209904'", enter);
            }
        }
    }

    @Test
    void API_키_범위_밖_항목은_내주지_않는다() throws Exception {
        Cookie t1 = session("T001", A, adminId);
        String raw = JsonPath.read(issueKey(t1, "IT 범위 키", "\"ORG_READ\""), "$.apiKey");
        mvc.perform(get("/open-api/v1/departments").header("Authorization", "Bearer " + raw)).andExpect(status().isOk());
        mvc.perform(get("/open-api/v1/employees").header("Authorization", "Bearer " + raw))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.items").doesNotExist());
        mvc.perform(get("/open-api/v1/attendance/monthly").param("month", "2026-11").header("Authorization", "Bearer " + raw))
                .andExpect(status().isForbidden());
        // 문서는 키 없이 볼 수 있고 Open API 경로만 들어간다.
        String doc = body(mvc.perform(get("/open-api/v1/openapi.json")).andExpect(status().isOk()));
        assertThat(doc).contains("/open-api/v1/employees").contains("/open-api/v1/attendance/monthly")
                .doesNotContain("/api/admin");
    }
}
