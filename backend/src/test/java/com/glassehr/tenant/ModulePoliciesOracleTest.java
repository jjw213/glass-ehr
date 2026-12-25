package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.ops.OpsAudit;
import com.glassehr.tenant.ModulePolicies.Item;
import com.glassehr.tenant.ModulePolicies.Source;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 모듈 구독 정책(#414) DB 확인. 실행 조건: {@code ORACLE_IT=true}.
 * 초기값(운영자가 바꾸기 전 = 지금 동작) → 기본값 변경 → 고객사 덮어쓰기 → 비우기(기본값으로) 순서와 출처를 본다.
 * 기본값은 서비스 전체 행이라 테스트 전 값을 저장해 두었다가 끝나면 되돌린다. 가짜 고객사만 쓴다.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class ModulePoliciesOracleTest {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ModulePolicies policies;

    @Autowired
    private OpsAudit audit;

    private String tenant;
    private List<Map<String, Object>> savedDefaults;

    @BeforeEach
    void setUp() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        tenant = "ZM" + suffix;
        jdbc.update("INSERT INTO tenant (tenant_id, tenant_name, slug, status) VALUES (?, 'IT 정책 고객사(예시)', ?, 'ACTIVE')",
                tenant, "itm-" + suffix.toLowerCase());
        savedDefaults = jdbc.queryForList("SELECT module_id, policy_key, policy_value, updated_by FROM module_policy_default");
        jdbc.update("DELETE FROM module_policy_default");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM tenant_module_policy WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM ops_audit_log WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM tenant WHERE tenant_id = ?", tenant);
        jdbc.update("DELETE FROM module_policy_default");
        for (Map<String, Object> r : savedDefaults) {
            jdbc.update("INSERT INTO module_policy_default (module_id, policy_key, policy_value, updated_by) VALUES (?, ?, ?, ?)",
                    r.get("MODULE_ID"), r.get("POLICY_KEY"), r.get("POLICY_VALUE"), r.get("UPDATED_BY"));
        }
    }

    private Item item(String tenantId, String module, String key) {
        return policies.items(tenantId).orElseThrow().stream()
                .filter(i -> i.moduleId().equals(module) && i.policyKey().equals(key)).findFirst().orElseThrow();
    }

    @Test
    void 운영자가_바꾸기_전에는_내보내기_막음_읽기전용_0일_민감정보_유지() {
        ModulePolicies.Policy p = policies.policy(tenant, TenantModules.PAYROLL);
        assertThat(p.exportWithoutPayroll()).isFalse();
        assertThat(p.readOnlyDays()).isZero();
        assertThat(p.deleteSensitiveAfter()).isFalse();
        Item i = item(tenant, TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS);
        assertThat(i.value()).isEqualTo("0");
        assertThat(i.source()).isEqualTo(Source.INITIAL);
        assertThat(i.tenantValue()).isNull();
        // 필수 모듈은 정책 대상이 아니다(해지되지 않음)
        assertThat(policies.items(null).orElseThrow()).noneMatch(x -> TenantModules.isRequired(x.moduleId()));
    }

    @Test
    void 기본값을_바꾸면_덮어쓰기_없는_고객사에_적용되고_덮어쓰기가_우선하며_비우면_기본값으로_돌아간다() {
        ModulePolicies.Change d = policies.setDefault(TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "30", "fake-ops");
        assertThat(d.before()).isEqualTo("0");
        assertThat(d.after()).isEqualTo("30");
        assertThat(policies.policy(tenant, TenantModules.PAYROLL).readOnlyDays()).isEqualTo(30);
        assertThat(item(tenant, TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS).source()).isEqualTo(Source.DEFAULT);
        // 다른 모듈은 그대로
        assertThat(policies.policy(tenant, TenantModules.ATTENDANCE).readOnlyDays()).isZero();

        ModulePolicies.Change t = policies.setTenant(tenant, TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "90",
                "fake-ops");
        assertThat(t.before()).isNull();
        assertThat(policies.policy(tenant, TenantModules.PAYROLL).readOnlyDays()).isEqualTo(90);
        Item i = item(tenant, TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS);
        assertThat(i.source()).isEqualTo(Source.TENANT);
        assertThat(i.defaultValue()).isEqualTo("30");
        // 기본값을 다시 바꿔도 덮어쓴 고객사는 그대로
        policies.setDefault(TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "60", "fake-ops");
        assertThat(policies.policy(tenant, TenantModules.PAYROLL).readOnlyDays()).isEqualTo(90);

        ModulePolicies.Change clear = policies.setTenant(tenant, TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, " ",
                "fake-ops");
        assertThat(clear.before()).isEqualTo("90");
        assertThat(clear.after()).isNull();
        assertThat(policies.policy(tenant, TenantModules.PAYROLL).readOnlyDays()).isEqualTo(60);
        assertThat(item(tenant, TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS).source()).isEqualTo(Source.DEFAULT);
    }

    @Test
    void 내보내기와_민감정보_삭제를_고객사별로_정한다() {
        policies.setTenant(tenant, TenantModules.PAYROLL, ModulePolicies.EXPORT_WITHOUT_PAYROLL, "Y", "fake-ops");
        policies.setTenant(tenant, TenantModules.PAYROLL, ModulePolicies.SENSITIVE_AFTER_READONLY, "DELETE", "fake-ops");
        ModulePolicies.Policy p = policies.policy(tenant, TenantModules.PAYROLL);
        assertThat(p.exportWithoutPayroll()).isTrue();
        assertThat(p.deleteSensitiveAfter()).isTrue();
        assertThat(policies.policy(tenant, TenantModules.ATTENDANCE).deleteSensitiveAfter()).isFalse();
    }

    @Test
    void 없는_고객사_모듈_정책과_잘못된_값은_막고_DB_검사도_막는다() {
        assertThat(policies.items("ZZNONE")).isEmpty();
        assertThatThrownBy(() -> policies.setTenant("ZZNONE", TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "1", "x"))
                .isInstanceOf(ModulePolicies.NotFoundException.class);
        assertThatThrownBy(() -> policies.setDefault(TenantModules.HR, ModulePolicies.READONLY_DAYS, "1", "x"))
                .isInstanceOf(ModulePolicies.NotFoundException.class);
        assertThatThrownBy(() -> policies.setDefault(TenantModules.ATTENDANCE, ModulePolicies.EXPORT_WITHOUT_PAYROLL, "Y", "x"))
                .isInstanceOf(ModulePolicies.NotFoundException.class);
        assertThatThrownBy(() -> policies.setDefault(TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "-1", "x"))
                .isInstanceOf(ModulePolicies.InvalidException.class);
        assertThatThrownBy(() -> policies.setDefault(TenantModules.PAYROLL, ModulePolicies.READONLY_DAYS, "", "x"))
                .isInstanceOf(ModulePolicies.InvalidException.class);
        assertThatThrownBy(() -> jdbc.update("INSERT INTO tenant_module_policy (tenant_id, module_id, policy_key,"
                + " policy_value, updated_by) VALUES (?, 'attendance', 'EXPORT_WITHOUT_PAYROLL', 'Y', 'x')", tenant))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 운영자_감사_기록에_정책_변경_종류를_남길_수_있다() {
        audit.record("fake-ops", tenant, OpsAudit.Action.MODULE_POLICY_CHANGE, "고객사 payroll.READONLY_DAYS (기본값)→30",
                "127.0.0.1");
        assertThat(audit.recent(tenant)).anyMatch(e -> e.action().equals("MODULE_POLICY_CHANGE")
                && e.detail().contains("(기본값)→30"));
    }
}
