package com.glassehr.menu;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * V097(#245) 정적 검사. 첫 배포 초기값이 지금 메뉴(nav.ts = ScreenCatalog, ScreenCatalogNavSyncTest)와 같은지 본다.
 * DB 없이 돈다.
 */
class MenuSchemaScriptTest {

    /** V097 다음 이슈에서 코드에 더한 화면(마이그레이션 행 없음). 메뉴 관리(#246). */
    private static final List<String> ADDED_AFTER_V097 = List.of("menus", "leaveGrants", "payItems", "payEmpInfo", "payRuns", "socialInsurance",
            "withholdingTax", "simplePayStmt", "yearEndSettlement", "payLaborCost", "appUsers");

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V097__menu_config.sql").getContentAsString(StandardCharsets.UTF_8);
    }

    private static String block(String sql, String name) {
        Matcher m = Pattern.compile("-- " + name + " BEGIN(.*?)-- " + name + " END", Pattern.DOTALL).matcher(sql);
        assertThat(m.find()).as(name).isTrue();
        return m.group(1);
    }

    @Test
    void DDL에_중괄호가_없다() throws IOException {
        // Oracle JDBC 가 {..}를 SQL92 escape 로 해석한다(V006 참고).
        assertThat(sql()).doesNotContain("{").doesNotContain("}");
    }

    @Test
    void 초기_대메뉴는_nav_ts_MODULES_와_같은_순서_이름_아이콘이다() throws IOException {
        Matcher m = Pattern.compile("SELECT '(\\w+)'(?: AS icon_key)?, '([^']+)'(?: AS group_name)?, (\\d+)")
                .matcher(block(sql(), "MENU_GROUPS"));
        List<String> rows = new ArrayList<>();
        int last = 0;
        while (m.find()) {
            rows.add(m.group(1) + "|" + m.group(2));
            assertThat(Integer.parseInt(m.group(3))).isGreaterThan(last);
            last = Integer.parseInt(m.group(3));
        }
        assertThat(rows).containsExactlyElementsOf(
                ScreenCatalog.DEFAULT_GROUPS.stream().map(g -> g.iconKey() + "|" + g.name()).toList());
    }

    @Test
    void 초기_화면_배치는_nav_ts_NAV_와_같은_대메뉴_순서다() throws IOException {
        Matcher m = Pattern.compile("SELECT '(\\w+)'(?: AS icon_key)?, '(\\w+)'(?: AS screen_id)?, (\\d+)")
                .matcher(block(sql(), "MENU_ITEMS"));
        List<String> rows = new ArrayList<>();
        String group = "";
        int last = 0;
        while (m.find()) {
            if (!m.group(1).equals(group)) {
                group = m.group(1);
                last = 0;
            }
            rows.add(m.group(2) + "|" + m.group(1));
            assertThat(Integer.parseInt(m.group(3))).as(m.group(2)).isGreaterThan(last);
            last = Integer.parseInt(m.group(3));
        }
        // V097 뒤에 코드에 더한 화면은 행 없이 기본 대메뉴 끝에 보인다(설계 2장). V097 초기값 자체는 그대로 비교한다.
        assertThat(rows).containsExactlyElementsOf(ScreenCatalog.ALL.stream()
                .filter(s -> !ADDED_AFTER_V097.contains(s.id())).map(s -> s.id() + "|" + s.module()).toList());
    }

    @Test
    void 화면_배치는_법인_대메뉴를_참조하고_법인마다_화면이_하나다() throws IOException {
        assertThat(sql()).contains("PRIMARY KEY (enter_cd, screen_id)")
                .contains("REFERENCES menu_group (enter_cd, group_id)")
                .contains("UNIQUE (enter_cd, group_name)")
                .contains("CHECK (hidden_yn IN ('Y', 'N'))");
    }
}
