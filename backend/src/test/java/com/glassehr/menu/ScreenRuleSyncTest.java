package com.glassehr.menu;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.Permission;
import com.glassehr.menu.ScreenCatalog.ScreenDef;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/**
 * 화면 권한 첫 배포 초기값(#247, 설계 3.5)이 지금 동작과 같은지. ScreenCatalog.Rule 이 nav.ts 의 roles·permission 과
 * 같고, V098 의 SCREEN_RULES 표와 같다. 저장·삭제 권한(writePerm)은 ControllerScreenCoverageTest 가 API 권한과 맞춰 본다.
 */
class ScreenRuleSyncTest {

    /** nav.ts 에서 상수로 쓴 permission(문자열이 아닌 것)의 값. */
    private static final String ATTENDANCE_CLOSING_MENU = "ATTENDANCE_CLOSE,ATTENDANCE_CLOSE_REVERT,EMP_READ_ALL";
    /** V098 다음에 코드에 더한 화면. 기존 법인 행은 그 화면의 마이그레이션이 넣는다(leaveGrants = V111). */
    private static final List<String> ADDED_AFTER_V098 = List.of("leaveGrants", "payItems", "payEmpInfo", "payRuns", "socialInsurance",
            "withholdingTax", "simplePayStmt", "yearEndSettlement", "payLaborCost", "appUsers");

    private static String sorted(String csv) {
        return String.join(",", new TreeSet<>(Arrays.stream(csv.split(",")).map(String::strip)
                .map(s -> s.replace("'", "")).filter(s -> !s.isEmpty()).toList()));
    }

    @Test
    void 조회_규칙은_nav_ts_의_roles_permission_과_같다() throws IOException {
        String nav = Files.readString(Path.of("../frontend/src/nav.ts"), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("\\{ id: '(\\w+)', label: '[^']+', short: [^\\n]*").matcher(nav);
        List<String> fromNav = new ArrayList<>();
        Pattern roles = Pattern.compile("roles: \\[([^\\]]*)]");
        Pattern perm = Pattern.compile("permission: (\\[[^\\]]*]|'\\w+'|\\w+)");
        while (m.find()) {
            String line = m.group();
            Matcher r = roles.matcher(line);
            Matcher p = perm.matcher(line);
            String ps = p.find() ? p.group(1) : "";
            if (ps.equals("ATTENDANCE_CLOSING_MENU")) {
                ps = ATTENDANCE_CLOSING_MENU;
            }
            fromNav.add(m.group(1) + "|" + (r.find() ? sorted(r.group(1)) : "") + "|" + sorted(ps.replace("[", "")
                    .replace("]", "")));
        }
        List<String> fromCatalog = ScreenCatalog.ALL.stream()
                .map(s -> s.id() + "|" + s.rule().rolesCsv() + "|" + s.rule().permsCsv()).toList();
        assertThat(fromNav).containsExactlyElementsOf(fromCatalog);
    }

    @Test
    void V098_초기값_표는_ScreenCatalog_규칙과_같다() throws IOException {
        String sql = new ClassPathResource("db/oracle/V098__role_screen_perm.sql").getContentAsString(StandardCharsets.UTF_8);
        Matcher block = Pattern.compile("SCREEN_RULES BEGIN.*?\\n(.*?)-- SCREEN_RULES END", Pattern.DOTALL).matcher(sql);
        assertThat(block.find()).isTrue();
        Matcher row = Pattern.compile("SELECT '(\\w+)'(?: AS screen_id)?, '([^']*)'(?: AS view_roles)?, '([^']*)'"
                + "(?: AS view_perms)?, '([^']*)'").matcher(block.group(1));
        List<String> fromSql = new ArrayList<>();
        while (row.find()) {
            fromSql.add(row.group(1) + "|" + dash(row.group(2)) + "|" + dash(row.group(3)) + "|" + dash(row.group(4)));
        }
        List<String> fromCatalog = new ArrayList<>();
        for (ScreenDef s : ScreenCatalog.ALL) {
            if (ADDED_AFTER_V098.contains(s.id())) {
                continue;
            }
            Permission w = s.rule().writePerm();
            fromCatalog.add(s.id() + "|" + s.rule().rolesCsv() + "|" + s.rule().permsCsv() + "|" + (w == null ? "" : w.name()));
        }
        assertThat(fromSql).containsExactlyElementsOf(fromCatalog);
    }

    /** V111(#343): 휴가 부여 관리 화면 권한은 LEAVE_GRANT_MANAGE 역할에만, 저장·삭제 추가 권한 없음(= 카탈로그 규칙). */
    @Test
    void V111_휴가_부여_관리_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        ScreenDef s = ScreenCatalog.find("leaveGrants").orElseThrow();
        assertThat(s.rule().rolesCsv()).isEmpty();
        assertThat(s.rule().permsCsv()).isEqualTo("LEAVE_GRANT_MANAGE");
        assertThat(s.rule().writePerm()).isNull();
        String sql = new ClassPathResource("db/oracle/V111__leave_grants_screen.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).contains("p.perm_code = 'LEAVE_GRANT_MANAGE'").contains("'leaveGrants', 'Y', 'Y', 'Y'")
                .contains("c.screen_id = 'attendanceCodes'");
    }

    /** V124(#297): 급여항목 관리 화면 권한은 PAYROLL_CLOSE 역할에만, 저장·삭제 추가 권한 없음(= 카탈로그 규칙). */
    @Test
    void V124_급여항목_관리_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        ScreenDef s = ScreenCatalog.find("payItems").orElseThrow();
        assertThat(s.rule().rolesCsv()).isEmpty();
        assertThat(s.rule().permsCsv()).isEqualTo("PAYROLL_CLOSE");
        assertThat(s.rule().writePerm()).isNull();
        String sql = new ClassPathResource("db/oracle/V124__pay_item.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).contains("p.perm_code = 'PAYROLL_CLOSE'").contains("'payItems', 'Y', 'Y', 'Y'")
                .contains("g.icon_key = 'payroll'").doesNotContain("{").doesNotContain("}");
    }

    /** V130(#415): 사원 급여 정보 화면 권한은 PAYROLL_CLOSE 역할에만, 저장·삭제 추가 권한 없음(= 카탈로그 규칙). */
    @Test
    void V130_사원_급여_정보_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        ScreenDef s = ScreenCatalog.find("payEmpInfo").orElseThrow();
        assertThat(s.rule().rolesCsv()).isEmpty();
        assertThat(s.rule().permsCsv()).isEqualTo("PAYROLL_CLOSE");
        assertThat(s.rule().writePerm()).isNull();
        String sql = new ClassPathResource("db/oracle/V130__pay_emp_info.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).contains("p.perm_code = 'PAYROLL_CLOSE'").contains("'payEmpInfo', 'Y', 'Y', 'Y'")
                .contains("g.icon_key = 'payroll'").doesNotContain("{").doesNotContain("}");
    }

    /** V131(#416): 급여 차수 화면 권한은 PAYROLL_CLOSE 역할에만, 저장·삭제 추가 권한 없음(= 카탈로그 규칙). */
    @Test
    void V131_급여_차수_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        ScreenDef s = ScreenCatalog.find("payRuns").orElseThrow();
        assertThat(s.rule().rolesCsv()).isEmpty();
        assertThat(s.rule().permsCsv()).isEqualTo("PAYROLL_CLOSE");
        assertThat(s.rule().writePerm()).isNull();
        String sql = new ClassPathResource("db/oracle/V131__pay_run.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).contains("p.perm_code = 'PAYROLL_CLOSE'").contains("'payRuns', 'Y', 'Y', 'Y'")
                .contains("g.icon_key = 'payroll'");
    }

    /** V133(#444): 로그인 계정 화면 권한은 ROLE_MANAGE 역할에만(역할·권한 화면과 같음), 시스템관리 대메뉴 끝. */
    @Test
    void V133_로그인_계정_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        ScreenDef s = ScreenCatalog.find("appUsers").orElseThrow();
        assertThat(s.rule().rolesCsv()).isEmpty();
        assertThat(s.rule().permsCsv()).isEqualTo("ROLE_MANAGE");
        assertThat(s.rule().writePerm()).isNull();
        String sql = new ClassPathResource("db/oracle/V133__app_user_admin.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).contains("p.perm_code = 'ROLE_MANAGE'").contains("'appUsers', 'Y', 'Y', 'Y'")
                .contains("g.icon_key = 'system'").contains("'APP_USER'");
    }

    /** V171(#554): 원천세·간이지급명세서 화면 권한은 PAYROLL_CLOSE 역할에만, 급여관리 대메뉴 끝. */
    @Test
    void V171_원천세_간이지급_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        String sql = new ClassPathResource("db/oracle/V171__pay_payment_data.sql").getContentAsString(StandardCharsets.UTF_8);
        for (String id : List.of("withholdingTax", "simplePayStmt")) {
            ScreenDef s = ScreenCatalog.find(id).orElseThrow();
            assertThat(s.rule().rolesCsv()).isEmpty();
            assertThat(s.rule().permsCsv()).isEqualTo("PAYROLL_CLOSE");
            assertThat(s.rule().writePerm()).isNull();
            assertThat(sql).contains("'" + id + "'");
        }
        assertThat(sql).contains("p.perm_code = 'PAYROLL_CLOSE'").contains("s.screen_id, 'Y', 'Y', 'Y'")
                .contains("g.icon_key = 'payroll'");
    }

    /** V178(#563): 연말정산 화면 권한은 PAYROLL_CLOSE 역할에만, 급여관리 대메뉴 끝. */
    @Test
    void V178_연말정산_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        ScreenDef s = ScreenCatalog.find("yearEndSettlement").orElseThrow();
        assertThat(s.rule().rolesCsv()).isEmpty();
        assertThat(s.rule().permsCsv()).isEqualTo("PAYROLL_CLOSE");
        assertThat(s.rule().writePerm()).isNull();
        String sql = new ClassPathResource("db/oracle/V178__ye_settlement_base.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).contains("p.perm_code = 'PAYROLL_CLOSE'").contains("'yearEndSettlement', 'Y', 'Y', 'Y'")
                .contains("g.icon_key = 'payroll'");
    }

    /** V181(#516): 인건비 통계 화면 권한은 PAYROLL_CLOSE 역할에만, 급여관리 대메뉴 끝. */
    @Test
    void V181_인건비_통계_화면_권한은_카탈로그_규칙과_같다() throws IOException {
        ScreenDef s = ScreenCatalog.find("payLaborCost").orElseThrow();
        assertThat(s.rule().rolesCsv()).isEmpty();
        assertThat(s.rule().permsCsv()).isEqualTo("PAYROLL_CLOSE");
        assertThat(s.rule().writePerm()).isNull();
        String sql = new ClassPathResource("db/oracle/V181__pay_labor_cost_stats.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).contains("p.perm_code = 'PAYROLL_CLOSE'").contains("'payLaborCost', 'Y', 'Y', 'Y'")
                .contains("g.icon_key = 'payroll'");
    }

    private static String dash(String v) {
        return "-".equals(v) ? "" : v;
    }
}
