package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 모듈 하위 옵션 목록 일치(#283): 서버 {@link TenantModuleOptions}, 프론트 nav.ts {@code MODULE_OPTIONS}, V088 CHECK 가
 * 같은 값이다. 옵션은 부모 모듈이 꺼지면 꺼진 것으로 본다. 기간·DB 행 검사는 TenantModuleOptionOracleTest.
 */
class TenantModuleOptionsTest {

    private static final LocalDate DAY = LocalDate.of(2099, 1, 1);

    private static List<String> all(Pattern p, String s) {
        List<String> out = new ArrayList<>();
        Matcher m = p.matcher(s);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    @Test
    void 서버_목록은_프론트_nav_ts_의_MODULE_OPTIONS_와_같고_부모_모듈도_같다() throws IOException {
        String nav = Files.readString(Path.of("../frontend/src/nav.ts"), StandardCharsets.UTF_8);
        Matcher type = Pattern.compile("export type ModuleOptionKey\\s*=([^;]+);").matcher(nav);
        assertThat(type.find()).as("nav.ts 의 ModuleOptionKey 타입").isTrue();
        assertThat(all(Pattern.compile("'([a-z_.]+)'"), type.group(1))).containsExactlyElementsOf(TenantModuleOptions.ALL);
        Matcher opts = Pattern.compile("export const MODULE_OPTIONS: NavModuleOption\\[] = \\[(.*?)\\];", Pattern.DOTALL)
                .matcher(nav);
        assertThat(opts.find()).as("nav.ts 의 MODULE_OPTIONS").isTrue();
        assertThat(all(Pattern.compile("key: '([a-z_.]+)'"), opts.group(1))).containsExactlyElementsOf(TenantModuleOptions.ALL);
        assertThat(all(Pattern.compile("module: '([a-z]+)'"), opts.group(1)))
                .containsExactlyElementsOf(TenantModuleOptions.ALL.stream().map(TenantModuleOptions::moduleOf).toList());
    }

    @Test
    void 서버_목록은_V088_CHECK_와_같고_부모는_끌_수_있는_모듈이다() throws IOException {
        String sql = new ClassPathResource("db/oracle/V088__tenant_module_option.sql").getContentAsString(StandardCharsets.UTF_8);
        Matcher keys = Pattern.compile("ck_tenant_module_option_key CHECK \\(option_key IN\\s*\\(([^)]+)\\)").matcher(sql);
        assertThat(keys.find()).isTrue();
        assertThat(all(Pattern.compile("'([a-z_.]+)'"), keys.group(1))).containsExactlyElementsOf(TenantModuleOptions.ALL);
        for (String o : TenantModuleOptions.ALL) {
            assertThat(TenantModules.ALL).as(o).contains(TenantModuleOptions.moduleOf(o));
        }
        assertThat(TenantModuleOptions.moduleOf(TenantModuleOptions.ATTENDANCE_DEMO_OPTION)).isEqualTo(TenantModules.ATTENDANCE);
        assertThatThrownBy(() -> TenantModuleOptions.moduleOf("nodot")).isInstanceOf(IllegalArgumentException.class);
    }

    private static DbTenantModuleResolver resolver(List<String> modules, List<String> options) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(contains("FROM tenant_module WHERE"), eq(String.class), any(), any(), any())).thenReturn(modules);
        when(jdbc.queryForList(contains("FROM tenant_module_option"), eq(String.class), any(), any(), any())).thenReturn(options);
        return new DbTenantModuleResolver(jdbc);
    }

    @Test
    void 옵션_행이_켜져_있고_부모_모듈이_켜져_있을_때만_켜진_것이다() {
        assertThat(resolver(List.of("attendance"), List.of(TenantModuleOptions.ATTENDANCE_DEMO_OPTION))
                .enabledOptions("T002", DAY)).containsExactly(TenantModuleOptions.ATTENDANCE_DEMO_OPTION);
        // 부모 모듈(근태)이 꺼졌거나 기간이 끝나 조회되지 않으면 옵션 행이 켜져 있어도 꺼진 것
        assertThat(resolver(List.of("payroll"), List.of(TenantModuleOptions.ATTENDANCE_DEMO_OPTION))
                .enabledOptions("T002", DAY)).isEmpty();
        // 옵션 행이 없거나 꺼져 있으면(조회 결과 없음) 꺼진 것
        assertThat(resolver(List.of("attendance"), List.of()).enabledOptions("T002", DAY)).isEmpty();
        // 고객사를 모르면 빈 목록
        assertThat(resolver(List.of("attendance"), List.of(TenantModuleOptions.ATTENDANCE_DEMO_OPTION))
                .enabledOptions(null, DAY)).isEmpty();
    }
}
