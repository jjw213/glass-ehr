package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;

/** 근태만 중간 해지(#430): 모듈 사용 기간 판정. 고객사·법인은 가짜 값. */
class ModuleWindowTest {

    private static final String ENTER = "E01";
    private static final LocalDate END = LocalDate.of(2099, 3, 15);

    private static ModuleWindow window(boolean on, boolean readOnly, LocalDate lastOn, List<ModuleGap> gaps) {
        EnterCompanyGate companies = mock(EnterCompanyGate.class);
        when(companies.tenantOf(ENTER)).thenReturn("T002");
        return new ModuleWindow(companies, new TenantModuleResolver() {
            @Override
            public Set<String> enabledModules(String tenantId) {
                return on ? Set.of("hr", TenantModules.ATTENDANCE) : Set.of("hr");
            }

            @Override
            public Map<String, LocalDate> readOnlyModules(String tenantId) {
                return readOnly ? Map.of(TenantModules.ATTENDANCE, END.plusDays(30)) : Map.of();
            }

            @Override
            public LocalDate lastOnDay(String tenantId, String moduleId) {
                return lastOn;
            }

            @Override
            public List<ModuleGap> gaps(String tenantId, String moduleId) {
                return gaps;
            }
        });
    }

    @Test
    void 읽기_전용_기간에는_종료일이_속한_달까지만_마감할_수_있다() {
        ModuleWindow w = window(false, true, END, List.of());
        assertThat(w.enabled(ENTER, TenantModules.ATTENDANCE)).isFalse();
        assertThat(w.readOnly(ENTER, TenantModules.ATTENDANCE)).isTrue();
        assertThat(w.finalCloseAllowed(ENTER, TenantModules.ATTENDANCE, YearMonth.of(2099, 2))).isTrue();
        assertThat(w.finalCloseAllowed(ENTER, TenantModules.ATTENDANCE, YearMonth.of(2099, 3))).isTrue();
        assertThat(w.finalCloseAllowed(ENTER, TenantModules.ATTENDANCE, YearMonth.of(2099, 4))).isFalse();
        // 켜져 있으면 늘 허용
        assertThat(window(true, false, END, List.of())
                .finalCloseAllowed(ENTER, TenantModules.ATTENDANCE, YearMonth.of(2099, 4))).isTrue();
    }

    @Test
    void 종료일_뒤와_빈_기간만_쓰지_않는_날이다() {
        Predicate<LocalDate> off = window(false, true, END, List.of()).offDays(ENTER, TenantModules.ATTENDANCE);
        assertThat(off.test(END)).isFalse();
        assertThat(off.test(END.plusDays(1))).isTrue();

        // 재구독: 3/16~5/31 빈 기간, 그 앞뒤는 쓰는 날(결근으로 만들지 않는 건 빈 기간뿐)
        Predicate<LocalDate> gap = window(true, false, null,
                List.of(new ModuleGap(END.plusDays(1), LocalDate.of(2099, 5, 31)))).offDays(ENTER, TenantModules.ATTENDANCE);
        assertThat(gap.test(END)).isFalse();
        assertThat(gap.test(END.plusDays(1))).isTrue();
        assertThat(gap.test(LocalDate.of(2099, 5, 31))).isTrue();
        assertThat(gap.test(LocalDate.of(2099, 6, 1))).isFalse();
    }

    @Test
    void 고객사를_모르는_법인은_늘_켜진_것으로_본다() {
        EnterCompanyGate companies = mock(EnterCompanyGate.class);
        ModuleWindow w = new ModuleWindow(companies, t -> Set.of());
        assertThat(w.enabled(ENTER, TenantModules.ATTENDANCE)).isTrue();
        assertThat(w.offDays(ENTER, TenantModules.ATTENDANCE).test(END)).isFalse();
    }
}
