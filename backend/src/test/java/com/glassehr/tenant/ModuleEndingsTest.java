package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 해지 예약(#429) 진행 중 작업 모음과 읽기 전용 마지막 날 계산. DB 조회 부분은 OpsModuleTerminationOracleTest. */
class ModuleEndingsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    private static ModulePendingWork work(String moduleId, String key, long count) {
        return new ModulePendingWork() {
            @Override
            public String moduleId() {
                return moduleId;
            }

            @Override
            public List<Item> pending(String tenantId, LocalDate today) {
                return List.of(new Item(key, key, count));
            }
        };
    }

    @Test
    void 진행_중_작업은_그_모듈_구현만_모은다() {
        ModuleEndings e = new ModuleEndings(null, mock(ModulePolicies.class), List.of(
                work(TenantModules.PAYROLL, "P", 2), work(TenantModules.ATTENDANCE, "A", 1),
                work(TenantModules.PAYROLL, "P2", 0)));
        assertThat(e.pending("T-FAKE", TenantModules.PAYROLL, TODAY)).extracting(ModulePendingWork.Item::key)
                .containsExactly("P", "P2");
        assertThat(e.pending("T-FAKE", TenantModules.MESSAGES, TODAY)).isEmpty();
    }

    @Test
    void 읽기_전용_마지막_날은_종료일_더하기_정책_일수이고_0일이면_없다() {
        ModulePolicies policies = mock(ModulePolicies.class);
        when(policies.policy("T-FAKE", TenantModules.PAYROLL))
                .thenReturn(new ModulePolicies.Policy(TenantModules.PAYROLL, false, 30, false));
        when(policies.policy("T-FAKE", TenantModules.ATTENDANCE))
                .thenReturn(new ModulePolicies.Policy(TenantModules.ATTENDANCE, false, 0, false));
        ModuleEndings e = new ModuleEndings(null, policies, List.of());
        // 2월 말(평년) 경계: 1월 31일 + 30일 = 3월 2일.
        assertThat(e.readOnlyUntil("T-FAKE", TenantModules.PAYROLL, LocalDate.of(2027, 1, 31)))
                .isEqualTo(LocalDate.of(2027, 3, 2));
        assertThat(e.readOnlyUntil("T-FAKE", TenantModules.ATTENDANCE, LocalDate.of(2027, 1, 31))).isNull();
        assertThat(e.scheduled(null, TODAY)).isEmpty();
    }
}
