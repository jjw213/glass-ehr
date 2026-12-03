package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.glassehr.auth.AuthInterceptor;
import com.glassehr.tenant.TenantModules;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * 계약 해지 고객사 데이터 내보내기·파기(#181) Oracle 통합 테스트. 실행 조건: {@code ORACLE_IT=true}.
 * 시험용 고객사 둘(A: 해지·내보내기·파기 대상, B: 영향이 없어야 하는 다른 고객사)을 만든다.
 * 완료 기준: 내보내기 zip 에 고객사 A 데이터만 있음, 파기 후 A 행 0건, B 행은 그대로.
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = "glassehr.tenant.multi-company-enabled=true")
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class TenantTerminationOracleTest {

    private static final String COOKIE = "GHR_SESSION";
    private static final String OPS_PW = "it-only-ops-pass-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private OpsAccountService accounts;

    @Autowired
    private TenantTerminationService service;

    @Autowired
    private TenantDataTables tables;

    @Autowired
    private ObjectMapper json;

    private String opsId;
    private String secret;
    private String tenantA;
    private String tenantB;
    private String enterA;
    private String enterB;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        opsId = "it-opsx-" + suffix.toLowerCase();
        secret = accounts.create(opsId, OPS_PW).totpSecret();
        tenantA = "XA" + suffix;
        tenantB = "XB" + suffix;
        enterA = "QA" + suffix;
        enterB = "QB" + suffix;
        insertTenant(tenantA, enterA, "갑", suffix);
        insertTenant(tenantB, enterB, "을", suffix);
    }

    /** 고객사·법인·사업장·사원·서면합의와 첨부 파일(모두 가짜 값). */
    private void insertTenant(String tenant, String enter, String mark, String suffix) {
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, ?, ?, 'ACTIVE')",
                tenant, "IT 해지 고객사 " + mark + suffix + "(예시)", "it-x-" + tenant.toLowerCase());
        com.glassehr.auth.TenantRoleService.copyDefaults(jdbc, tenant);
        for (String m : TenantModules.ALL) {
            jdbc.update("INSERT INTO tenant_module (tenant_id, module_id, enabled, started_at)"
                    + " VALUES (?, ?, 'Y', DATE '2026-01-01')", tenant, m);
        }
        jdbc.update("INSERT INTO enter_company (enter_cd, enter_name, biz_reg_no, use_yn, sort_order, tenant_id)"
                + " VALUES (?, ?, ?, 'Y', 0, ?)", enter, "IT 해지 법인 " + mark + suffix + "(예시)",
                "95" + String.format("%08d", (long) (Math.random() * 100_000_000L)), tenant);
        jdbc.update("INSERT INTO biz_site (enter_cd, site_code, site_name) VALUES (?, 'S01', ?)", enter,
                mark + " 본사(예시)");
        jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                + " job_description, hire_date, employment_type_code) VALUES (?, 'S01-1903-901', 'S01', ?, 'M',"
                + " DATE '1880-01-01', '가상시 예시구 샘플로 0', '시험', DATE '1903-01-01', 'REGULAR')", enter,
                "예시사원" + mark + suffix);
        jdbc.update("INSERT INTO worker_rep_agreement (enter_cd, agreement_kind, title, rep_type, signed_date,"
                + " effective_from, document_ref, created_by, updated_by) VALUES (?, 'HOLIDAY_SUBSTITUTION', ?,"
                + " 'MAJORITY_REP', DATE '1904-01-01', DATE '1904-01-01', '가상 문서', 'it-hr', 'it-hr')", enter,
                "IT 합의서 " + mark);
        long agreement = jdbc.queryForObject("SELECT agreement_id FROM worker_rep_agreement WHERE enter_cd = ?",
                Long.class, enter);
        byte[] content = ("첨부-" + mark + suffix).getBytes(StandardCharsets.UTF_8);
        jdbc.update("INSERT INTO worker_rep_agreement_file (enter_cd, agreement_id, file_name, content_type, file_size,"
                + " content, sha256, uploaded_by) VALUES (?, ?, ?, 'text/plain', ?, ?, RPAD('0', 64, '0'), 'it-hr')",
                enter, agreement, "합의서" + mark + ".txt", content.length, content);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM SPRING_SESSION WHERE PRINCIPAL_NAME = ?", "ops:" + opsId);
        for (String[] te : new String[][] { { tenantA, enterA }, { tenantB, enterB } }) {
            String tenant = te[0];
            String enter = te[1];
            jdbc.update("DELETE FROM worker_rep_agreement_file WHERE enter_cd = ?", enter);
            jdbc.update("DELETE FROM worker_rep_agreement WHERE enter_cd = ?", enter);
            jdbc.update("DELETE FROM employee WHERE enter_cd = ?", enter);
            jdbc.update("DELETE FROM biz_site WHERE enter_cd = ?", enter);
            jdbc.update("DELETE FROM privacy_access_log WHERE enter_cd = ?", enter);
            jdbc.update("DELETE FROM enter_company WHERE enter_cd = ?", enter);
            jdbc.update("DELETE FROM tenant_module WHERE tenant_id = ?", tenant);
            jdbc.update("DELETE FROM tenant_role_permission WHERE tenant_id = ?", tenant);
            jdbc.update("DELETE FROM tenant_role WHERE tenant_id = ?", tenant);
            jdbc.update("DELETE FROM tenant_destruction_cert WHERE tenant_id = ?", tenant);
            jdbc.update("DELETE FROM tenant_export WHERE tenant_id = ?", tenant);
            jdbc.update("DELETE FROM ops_audit_log WHERE tenant_id = ?", tenant);
            jdbc.update("DELETE FROM tenant_key WHERE tenant_id = ?", tenant);
            jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", tenant);
        }
        jdbc.update("DELETE FROM ops_audit_log WHERE ops_login_id = ?", opsId);
        jdbc.update("DELETE FROM ops_account WHERE login_id = ?", opsId);
    }

    private static MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder b) {
        return b.header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE);
    }

    private Cookie opsSession() throws Exception {
        String code = Totp.code(secret, Totp.stepOf(System.currentTimeMillis()));
        Cookie c = mvc.perform(csrf(post("/api/ops/auth/login")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"loginId\":\"" + opsId + "\",\"password\":\"" + OPS_PW + "\",\"totpCode\":\"" + code + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie(COOKIE);
        assertThat(c).isNotNull();
        return c;
    }

    private Map<String, Long> countsB() {
        return tables.counts(tenantB, List.of(enterB));
    }

    @Test
    void 해지_내보내기_1회_내려받기_파기_후_그_고객사_행은_0건이고_다른_고객사는_그대로다() throws Exception {
        Cookie ops = opsSession();
        Map<String, Long> before = countsB();
        assertThat(before.get("EMPLOYEE")).isEqualTo(1L);

        // 해지 전에는 내보낼 수 없고, 해지 사유는 필수다.
        mvc.perform(csrf(post("/api/ops/tenants/" + tenantA + "/exports")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isConflict());
        mvc.perform(csrf(post("/api/ops/tenants/" + tenantA + "/terminate")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\" \"}")).andExpect(status().isBadRequest());
        mvc.perform(csrf(post("/api/ops/tenants/" + tenantA + "/terminate")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"계약 종료(시험)\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("TERMINATED"))
                .andExpect(jsonPath("$.retentionDays").value(30));
        mvc.perform(csrf(post("/api/ops/tenants/" + tenantA + "/terminate")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"다시\"}")).andExpect(status().isConflict());
        // 없는 고객사는 404.
        mvc.perform(get("/api/ops/tenants/ZZNONE/termination").cookie(ops)).andExpect(status().isNotFound());

        // 내보내기(주민등록번호 포함 선택 → 감사 기록).
        JsonNode created = json.readTree(mvc.perform(csrf(post("/api/ops/tenants/" + tenantA + "/exports")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"includeRrn\":true}")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        String password = created.get("password").asText();
        String path = created.get("downloadPath").asText();
        assertThat(path).startsWith(TenantTerminationService.DOWNLOAD_PATH);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ops_audit_log WHERE tenant_id = ? AND action_code ="
                + " 'TENANT_EXPORT_CREATE' AND detail LIKE '%평문 포함%'", Integer.class, tenantA)).isEqualTo(1);
        // 암호·토큰은 저장하지 않는다(토큰은 해시만).
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_export WHERE tenant_id = ? AND token_hash = ?",
                Integer.class, tenantA, TenantTerminationService.sha256(path.substring(path.lastIndexOf('/') + 1))))
                .isEqualTo(1);

        // 내려받기 전에는 보관 기간이 지나도 파기하지 않는다(근로기준법 제42조 보존 대상을 고객사가 가져갔는지 확인).
        LocalDateTime later = LocalDateTime.now().plusDays(31);
        assertThatThrownBy(() -> service.destroy(tenantA, later, "it"))
                .isInstanceOf(TenantTerminationService.ConflictException.class);
        assertThat(service.dueForDestruction(later)).doesNotContain(tenantA);

        // 링크는 운영자 세션 없이 한 번만 열린다.
        byte[] zip = mvc.perform(get(path)).andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        mvc.perform(get(path)).andExpect(status().isNotFound());
        mvc.perform(get(TenantTerminationService.DOWNLOAD_PATH + "not-a-token")).andExpect(status().isNotFound());

        Map<String, byte[]> entries = TenantTerminationUnitTest.unzip(zip, password);
        assertThat(entries).containsKeys("README.txt", "tables/employee.csv", "tables/enter_company.csv",
                "tables/worker_rep_agreement_file.csv", "rrn/emp_rrn_plain.csv");
        String employees = new String(entries.get("tables/employee.csv"), StandardCharsets.UTF_8);
        assertThat(employees).contains("예시사원갑").doesNotContain("예시사원을");
        assertThat(new String(entries.get("tables/app_user.csv") == null ? new byte[0]
                : entries.get("tables/app_user.csv"), StandardCharsets.UTF_8)).doesNotContainIgnoringCase("password");
        assertThat(entries.keySet().stream().filter(k -> k.startsWith("attachments/")).toList()).hasSize(1);
        String attachment = entries.keySet().stream().filter(k -> k.startsWith("attachments/")).findFirst().orElseThrow();
        assertThat(new String(entries.get(attachment), StandardCharsets.UTF_8)).startsWith("첨부-갑");
        // 어느 파일에도 고객사 B 의 법인·고객사 코드가 없다.
        entries.forEach((name, bytes) -> assertThat(new String(bytes, StandardCharsets.UTF_8))
                .as(name).doesNotContain(enterB).doesNotContain(tenantB));

        // 보관 기간 전에는 파기하지 않는다.
        assertThatThrownBy(() -> service.destroy(tenantA, LocalDateTime.now().plusDays(1), "it"))
                .isInstanceOf(TenantTerminationService.ConflictException.class);
        assertThat(service.dueForDestruction(later)).contains(tenantA).doesNotContain(tenantB);

        TenantTerminationService.Certificate cert = service.destroy(tenantA, later, "it");
        assertThat(tables.counts(tenantA, List.of(enterA)).values()).allMatch(n -> n == 0);
        assertThat(cert.totalRows()).isPositive();
        assertThat(cert.tableCounts()).containsEntry("employee", 1L).containsEntry("enter_company", 1L)
                .containsEntry("worker_rep_agreement_file", 1L);
        assertThat(cert.enterCds()).containsExactly(enterA);
        assertThat(cert.backupNotice()).contains("백업 보관기간");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ? AND destroyed_at IS NOT NULL",
                Integer.class, tenantA)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM tenant_export WHERE tenant_id = ? AND zip_file IS NOT NULL",
                Integer.class, tenantA)).isZero();
        assertThatThrownBy(() -> service.destroy(tenantA, later, "it"))
                .isInstanceOf(TenantTerminationService.ConflictException.class);

        // 다른 고객사는 그대로.
        assertThat(countsB()).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT status FROM tenant WHERE tenant_id = ?", String.class, tenantB))
                .isEqualTo("ACTIVE");

        // 파기 확인서는 해지 정보 조회로 볼 수 있다.
        mvc.perform(get("/api/ops/tenants/" + tenantA + "/termination").cookie(ops)).andExpect(status().isOk())
                .andExpect(jsonPath("$.certificate.tenantId").value(tenantA))
                .andExpect(jsonPath("$.exportDownloaded").value(true));
    }

    @Test
    void 만료된_내보내기_파일은_지우고_링크는_열리지_않는다() throws Exception {
        Cookie ops = opsSession();
        mvc.perform(csrf(post("/api/ops/tenants/" + tenantA + "/terminate")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"계약 종료(시험)\"}"))
                .andExpect(status().isOk());
        JsonNode created = json.readTree(mvc.perform(csrf(post("/api/ops/tenants/" + tenantA + "/exports")).cookie(ops)
                .contentType(MediaType.APPLICATION_JSON).content("{\"includeRrn\":false}")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertThat(service.expireExportFiles(LocalDateTime.now().plusHours(25))).isPositive();
        mvc.perform(get(created.get("downloadPath").asText())).andExpect(status().isNotFound());
        assertThat(service.dueForDestruction(LocalDateTime.now().plusDays(31))).doesNotContain(tenantA);
    }
}
