package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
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
 * 모듈 목록 일치(#154): 서버 {@link TenantModules}, 프론트 nav.ts {@code ModuleId}, V054 CHECK 가 같은 값이다.
 * 필수 모듈은 DB 행이 없어도 켠 것으로 본다.
 */
class TenantModulesTest {

    private static List<String> quoted(String s) {
        List<String> out = new ArrayList<>();
        Matcher m = Pattern.compile("'([a-z]+)'").matcher(s);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    @Test
    void 서버_목록은_프론트_nav_ts_의_ModuleId_와_같은_순서_같은_값이다() throws IOException {
        String nav = Files.readString(Path.of("../frontend/src/nav.ts"), StandardCharsets.UTF_8);
        Matcher type = Pattern.compile("export type ModuleId\\s*=([^;]+);").matcher(nav);
        assertThat(type.find()).as("nav.ts 의 ModuleId 타입").isTrue();
        assertThat(quoted(type.group(1))).containsExactlyElementsOf(TenantModules.ALL);
        Matcher modules = Pattern.compile("export const MODULES: NavModule\\[] = \\[(.*?)\\];", Pattern.DOTALL).matcher(nav);
        assertThat(modules.find()).as("nav.ts 의 MODULES").isTrue();
        List<String> ids = new ArrayList<>();
        Matcher id = Pattern.compile("id: '([a-z]+)'").matcher(modules.group(1));
        while (id.find()) {
            ids.add(id.group(1));
        }
        assertThat(ids).containsExactlyElementsOf(TenantModules.ALL);
    }

    @Test
    void 서버_목록은_V054_CHECK_와_같고_필수_모듈도_같다() throws IOException {
        String sql = new ClassPathResource("db/oracle/V054__tenant_module.sql").getContentAsString(StandardCharsets.UTF_8);
        Matcher ids = Pattern.compile("ck_tenant_module_id CHECK \\(module_id IN\\s*\\(([^)]+)\\)").matcher(sql);
        assertThat(ids.find()).isTrue();
        assertThat(quoted(ids.group(1))).containsExactlyElementsOf(TenantModules.ALL);
        Matcher req = Pattern.compile("ck_tenant_module_required CHECK \\(module_id NOT IN \\(([^)]+)\\)").matcher(sql);
        assertThat(req.find()).isTrue();
        assertThat(quoted(req.group(1))).containsExactlyInAnyOrderElementsOf(TenantModules.REQUIRED);
    }

    @Test
    void 필수_모듈은_행이_없어도_켜져_있고_결과는_대메뉴_순서다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), any(), any(), any())).thenReturn(List.of("messages", "attendance"));
        DbTenantModuleResolver r = new DbTenantModuleResolver(jdbc);
        assertThat(r.enabledModules("T002", LocalDate.of(2099, 1, 1)))
                .containsExactly("home", "hr", "attendance", "messages", "system", "settings");
        assertThat(r.enabledModules(null, LocalDate.of(2099, 1, 1))).containsExactly("home", "hr", "system", "settings");
    }
}
