package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** 데모 데이터 다시 만들기: 데모 서버·확인 문구 검사와 지울 테이블 고르기. 실제 지우기·만들기는 DemoDataOracleTest. */
class DemoDataServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final TenantDataTables tables = mock(TenantDataTables.class);

    private DemoDataService service(String password) {
        return new DemoDataService(jdbc, tables, mock(PlatformTransactionManager.class), null, null, null, null, null, null,
                null, null, null, mock(OpsAudit.class), null, password);
    }

    @Test
    void 데모_비밀번호가_없는_서버에서는_거부한다() {
        assertThat(service("").enabled()).isFalse();
        assertThatThrownBy(() -> service("").rebuild(new OpsUser("ops"), "T001",
                new DemoDataService.Request(null, null, "T001 데모"), "127.0.0.1"))
                .isInstanceOfSatisfying(DemoDataService.RebuildException.class, e -> assertThat(e.status()).isEqualTo(409));
        verifyNoInteractions(tables);
    }

    @Test
    void 확인_문구가_틀리면_거부한다() {
        DemoDataService s = service("demo-pass-1234");
        assertThat(s.enabled()).isTrue();
        for (String c : new String[] {null, "", "T001", "T002 데모"}) {
            assertThatThrownBy(() -> s.rebuild(new OpsUser("ops"), "T001", new DemoDataService.Request(null, null, c),
                    "127.0.0.1")).isInstanceOfSatisfying(DemoDataService.RebuildException.class,
                            e -> assertThat(e.status()).isEqualTo(400));
        }
        verifyNoInteractions(tables);
    }

    @Test
    void 사원_조직과_그_자식을_지우고_계정_휴일_기준_데이터는_남긴다() {
        when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of("EMPLOYEE", "APP_USER", "HR_FAMILY",
                "WORKER_REP_AGREEMENT", "LEAVE_REQUEST", "PAY_RESULT"));
        Set<String> tenant = new HashSet<>(Set.of("EMPLOYEE", "ORG_DEPT", "ORG_DEPT_HIST", "APP_USER", "APP_USER_ROLE", "HR_FAMILY",
                "HOLIDAY", "WORKER_REP_AGREEMENT", "LEAVE_REQUEST", "LEAVE_REQUEST_DAY", "PAY_RUN", "PAY_RUN_TARGET",
                "PAY_RESULT", "COMMON_CODE", "PAY_ITEM", "FORM_DEF", "FORM_REQUEST", "WORK_PATTERN"));
        List<TenantDataTables.ForeignKey> fks = List.of(
                new TenantDataTables.ForeignKey("F1", "ORG_DEPT_HIST", "ORG_DEPT", List.of()),
                new TenantDataTables.ForeignKey("F2", "LEAVE_REQUEST_DAY", "LEAVE_REQUEST", List.of()),
                new TenantDataTables.ForeignKey("F3", "PAY_RUN_TARGET", "PAY_RUN", List.of()),
                new TenantDataTables.ForeignKey("F4", "HOLIDAY", "WORKER_REP_AGREEMENT", List.of("AGREEMENT_ID")),
                new TenantDataTables.ForeignKey("F5", "APP_USER_ROLE", "APP_USER", List.of()),
                new TenantDataTables.ForeignKey("F6", "FORM_REQUEST", "FORM_DEF", List.of()));
        Set<String> purge = service("demo-pass-1234").purgeTables(tenant, fks);
        assertThat(purge).contains("EMPLOYEE", "ORG_DEPT", "ORG_DEPT_HIST", "HR_FAMILY", "LEAVE_REQUEST", "LEAVE_REQUEST_DAY",
                "PAY_RUN", "PAY_RUN_TARGET", "PAY_RESULT");
        assertThat(purge).doesNotContain("APP_USER", "APP_USER_ROLE", "HOLIDAY", "WORKER_REP_AGREEMENT", "COMMON_CODE",
                "PAY_ITEM", "FORM_DEF", "WORK_PATTERN");
    }

    @Test
    void 데모_데이터_내용은_가족_수와_가족_목록이_맞고_부서장이_사원이다() {
        for (DemoDataSet.Emp e : DemoDataSet.EMPS) {
            if (e.familyCount() > 1) {
                assertThat(DemoDataSet.family(e)).as(e.name()).hasSize(e.familyCount() - 1);
            }
            assertThat(DemoDataSet.DEPTS).as(e.name()).anyMatch(d -> d.code().equals(e.dept()));
            assertThat(e.hire()).isBefore(LocalDate.of(2026, 12, 26));
            e.events().forEach(ev -> assertThat(ev.date()).as(e.name()).isAfterOrEqualTo(e.hire()));
        }
        for (String[] h : DemoDataSet.HEADS) {
            assertThat(DemoDataSet.EMPS).anyMatch(e -> e.name().equals(h[1]));
        }
        assertThat(DemoDataSet.EMPS).extracting(DemoDataSet.Emp::login).contains("hr", "payroll", "head", "emp");
    }
}
