package com.glassehr.menu;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.menu.ScreenCatalog.GroupDef;
import com.glassehr.menu.ScreenCatalog.ScreenDef;
import com.glassehr.tenant.TenantModules;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** 서버 화면 목록(ScreenCatalog)이 프론트 nav.ts 의 NAV·MODULES 와 같은 id·이름·모듈·순서인지(#245, 설계 3.1). */
class ScreenCatalogNavSyncTest {

    private static String block(String nav, String start) {
        Matcher m = Pattern.compile(Pattern.quote(start) + "(.*?)\\n];", Pattern.DOTALL).matcher(nav);
        assertThat(m.find()).as(start).isTrue();
        return m.group(1);
    }

    private static String nav() throws IOException {
        return Files.readString(Path.of("../frontend/src/nav.ts"), StandardCharsets.UTF_8);
    }

    @Test
    void 화면_목록은_nav_ts_NAV_와_같은_순서_이름_모듈이다() throws IOException {
        Matcher item = Pattern.compile("\\{ id: '(\\w+)', label: '([^']+)', short: '([^']+)', icon: \\w+, module: '(\\w+)'")
                .matcher(block(nav(), "export const NAV: NavItem[] = ["));
        List<String> fromNav = new ArrayList<>();
        while (item.find()) {
            fromNav.add(item.group(1) + "|" + item.group(2) + "|" + item.group(3) + "|" + item.group(4));
        }
        List<String> fromCatalog = ScreenCatalog.ALL.stream()
                .map(s -> s.id() + "|" + s.label() + "|" + s.shortLabel() + "|" + s.module()).toList();
        assertThat(fromNav).containsExactlyElementsOf(fromCatalog);
    }

    @Test
    void 첫_대메뉴는_nav_ts_MODULES_와_같고_모듈_순서와_같다() throws IOException {
        Matcher m = Pattern.compile("\\{ id: '(\\w+)', label: '([^']+)'")
                .matcher(block(nav(), "export const MODULES: NavModule[] = ["));
        List<String> fromNav = new ArrayList<>();
        while (m.find()) {
            fromNav.add(m.group(1) + "|" + m.group(2));
        }
        assertThat(fromNav).containsExactlyElementsOf(
                ScreenCatalog.DEFAULT_GROUPS.stream().map(g -> g.iconKey() + "|" + g.name()).toList());
        assertThat(ScreenCatalog.DEFAULT_GROUPS.stream().map(GroupDef::iconKey).toList())
                .containsExactlyElementsOf(TenantModules.ALL);
    }

    @Test
    void 필수_화면은_홈_설정_역할권한_메뉴관리다() {
        // 설계 2장: 메뉴 관리(menus)는 #246 에서 더하면서 필수 화면이 된다.
        assertThat(ScreenCatalog.ALL.stream().filter(ScreenDef::required).map(ScreenDef::id))
                .containsExactlyInAnyOrder("home", "settings", "tenantRoles", "menus");
    }
}
