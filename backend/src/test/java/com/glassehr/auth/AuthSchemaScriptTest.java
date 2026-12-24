package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** V013 정적 검사(Oracle 없이). 코드의 enum·권한 원칙과 마이그레이션이 어긋나지 않는지 본다. */
class AuthSchemaScriptTest {

    private static String sql() throws IOException {
        return new ClassPathResource("db/oracle/V013__auth_role_privacy_log.sql").getContentAsString(StandardCharsets.UTF_8);
    }

    private static Set<String> all(String sql, String regex) {
        Matcher m = Pattern.compile(regex).matcher(sql);
        Set<String> out = new LinkedHashSet<>();
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static Set<String> names(Class<? extends Enum<?>> e) {
        return Arrays.stream(e.getEnumConstants()).map(Enum::name).collect(Collectors.toSet());
    }

    private static Set<String> checkList(String sql, String constraint) {
        Matcher m = Pattern.compile(constraint + " CHECK \\(\\w+ IN \\(([^)]*)\\)\\)").matcher(sql);
        assertThat(m.find()).as(constraint).isTrue();
        return Arrays.stream(m.group(1).split(",")).map(s -> s.strip().replace("'", "")).collect(Collectors.toSet());
    }

    @Test
    void 권한_코드는_Permission_enum과_같다() throws IOException {
        Set<String> perms = all(TestAuthUsers.roleSql(),
                "INSERT INTO app_permission \\(perm_code, perm_name\\) VALUES \\('([A-Z_]+)'");
        assertThat(perms).isEqualTo(names(Permission.class));
    }

    @Test
    void V033은_그룹_관리자_역할만_추가하고_법인_전환은_그룹_관리자만() throws IOException {
        String v033 = new ClassPathResource("db/oracle/V033__group_admin_enter_switch.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        Set<String> roles = all(v033, "INSERT INTO app_role \\(role_code, role_name, sort_order\\) VALUES \\('([A-Z_]+)'");
        assertThat(roles).containsExactly(AuthUser.ROLE_GROUP_ADMIN);
        assertThat(v033).doesNotContain("{").doesNotContain("}");
        assertThat(v033.toUpperCase()).doesNotContain("DELETE ").doesNotContain("TRUNCATE ");
        TestAuthUsers.v011Matrix().forEach((role, ps) -> assertThat(ps.contains(Permission.ENTER_SWITCH))
                .as(role).isEqualTo(role.equals(AuthUser.ROLE_GROUP_ADMIN)));
        // V052(#130)가 법인 관리 권한을, V063(#180)이 역할·권한 관리, V065(#203)가 API 키 관리,
        // V067(#197)이 사용자 지원 전환 권한을 더한다.
        assertThat(TestAuthUsers.v011Matrix().get(AuthUser.ROLE_GROUP_ADMIN))
                .containsExactlyInAnyOrder(Permission.ENTER_SWITCH, Permission.ENTER_COMPANY_MANAGE, Permission.ROLE_MANAGE,
                        Permission.API_KEY_MANAGE, Permission.USER_SUPPORT_LOGIN);
    }

    @Test
    void V067은_지원_전환_권한을_관리자와_그룹_관리자에게만_주고_전환_세션은_지우지_않는다() throws IOException {
        String v067 = new ClassPathResource("db/oracle/V067__support_login_session.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(v067).doesNotContain("{").doesNotContain("}");
        assertThat(v067.toUpperCase()).doesNotContain("DELETE ").doesNotContain("TRUNCATE ");
        assertThat(all(v067, "INSERT INTO app_role \\(role_code, role_name, sort_order\\) VALUES \\('([A-Z_]+)'")).isEmpty();
        TestAuthUsers.v011Matrix().forEach((role, ps) -> assertThat(ps.contains(Permission.USER_SUPPORT_LOGIN))
                .as(role).isEqualTo(role.equals(AuthUser.ROLE_ADMIN) || role.equals(AuthUser.ROLE_GROUP_ADMIN)));
        // 기존 고객사의 같은 역할에도 준다(V063 규칙), 진행 중 전환은 관리자당 하나, 사유 5자 이상, 종료 방식 목록.
        assertThat(v067).contains("FROM tenant_role WHERE role_code IN ('ADMIN', 'GROUP_ADMIN')")
                .contains("CASE WHEN ended_at IS NULL THEN actor_login_id END")
                .contains("CHECK (LENGTH(TRIM(reason)) >= 5)")
                .contains("('MANUAL', 'EXPIRED', 'LOGOUT', 'ROLE_CHANGED', 'SESSION_LOST')");
    }

    @Test
    void V063은_역할_관리_권한을_그룹_관리자에게만_주고_기본_역할을_고객사마다_복사한다() throws IOException {
        String v063 = new ClassPathResource("db/oracle/V063__tenant_role.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(v063).doesNotContain("{").doesNotContain("}");
        assertThat(v063.toUpperCase()).doesNotContain("DELETE ").doesNotContain("TRUNCATE ");
        assertThat(all(v063, "INSERT INTO app_role \\(role_code, role_name, sort_order\\) VALUES \\('([A-Z_]+)'")).isEmpty();
        TestAuthUsers.v011Matrix().forEach((role, ps) -> assertThat(ps.contains(Permission.ROLE_MANAGE))
                .as(role).isEqualTo(role.equals(AuthUser.ROLE_GROUP_ADMIN)));
        // 그룹 관리자·자동 역할은 권한을 바꿀 수 없다(마지막 그룹 관리자가 스스로 잠그지 않게).
        assertThat(v063).contains("CASE WHEN r.role_code IN ('GROUP_ADMIN', 'DEPT_HEAD', 'EMPLOYEE') THEN 'N' ELSE 'Y' END")
                .contains("FROM tenant t CROSS JOIN app_role r").contains("FROM tenant t CROSS JOIN app_role_permission p");    }

    @Test
    void V052는_법인_관리_권한을_그룹_관리자에게만_준다() throws IOException {
        String v052 = new ClassPathResource("db/oracle/V052__enter_company_manage.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(v052).doesNotContain("{").doesNotContain("}");
        assertThat(v052.toUpperCase()).doesNotContain("DELETE ").doesNotContain("TRUNCATE ");
        assertThat(all(v052, "INSERT INTO app_role \\(role_code, role_name, sort_order\\) VALUES \\('([A-Z_]+)'")).isEmpty();
        TestAuthUsers.v011Matrix().forEach((role, ps) -> assertThat(ps.contains(Permission.ENTER_COMPANY_MANAGE))
                .as(role).isEqualTo(role.equals(AuthUser.ROLE_GROUP_ADMIN)));
    }

    @Test
    void 역할은_다섯_가지이고_자동_역할은_직접_부여할_수_없다() throws IOException {
        String sql = sql();
        Set<String> roles = all(sql, "INSERT INTO app_role \\(role_code, role_name, sort_order\\) VALUES \\('([A-Z_]+)'");
        assertThat(roles).containsExactlyInAnyOrder("ADMIN", "HR", "PAYROLL", "DEPT_HEAD", "EMPLOYEE");
        assertThat(sql).contains("CHECK (role_code NOT IN ('DEPT_HEAD', 'EMPLOYEE'))");
    }

    @Test
    void 역할별_권한_원칙() {
        Map<String, Set<Permission>> m = TestAuthUsers.v011Matrix();
        // 주민등록번호 원문은 인사·급여 담당만(docs/rrn-design.md 3장, RequestActor.canRevealRrn 과 같음)
        m.forEach((role, ps) -> assertThat(ps.contains(Permission.RRN_REVEAL))
                .as(role).isEqualTo(role.equals("HR") || role.equals("PAYROLL")));
        // 로그 조회는 관리자만
        m.forEach((role, ps) -> assertThat(ps.contains(Permission.PRIVACY_LOG_READ))
                .as(role).isEqualTo(role.equals("ADMIN")));
        assertThat(m.get("DEPT_HEAD")).containsExactly(Permission.EMP_READ_DEPT);
        assertThat(m.get("EMPLOYEE")).containsExactly(Permission.EMP_READ_SELF);
        assertThat(m.get("PAYROLL")).doesNotContain(Permission.EMP_WRITE, Permission.ORG_WRITE, Permission.CODE_WRITE);
    }

    @Test
    void 로그_CHECK_값은_enum과_같다() throws IOException {
        String sql = sql();
        // 항목 CHECK 는 V123(#395, PUNCH_LOCATION 추가)이 다시 만든 것이 최종이다.
        String v123 = new ClassPathResource("db/oracle/V123__punch_location_view.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(checkList(v123, "ck_privacy_log_item")).isEqualTo(names(PrivacyAccessLog.Item.class));
        assertThat(checkList(sql, "ck_privacy_log_action")).isEqualTo(names(PrivacyAccessLog.Action.class));
        assertThat(checkList(sql, "ck_privacy_log_result")).isEqualTo(names(PrivacyAccessLog.Result.class));
    }

    @Test
    void 로그는_지우는_구문이_없고_중괄호를_쓰지_않는다() throws IOException {
        String sql = sql();
        assertThat(sql).doesNotContain("{").doesNotContain("}");
        assertThat(sql.toUpperCase()).doesNotContain("DELETE ").doesNotContain("TRUNCATE ");
        // 대상 사원에 FK 가 없어야 존재하지 않는 사원 조회 시도도 남길 수 있다.
        int start = sql.indexOf("CREATE TABLE privacy_access_log");
        String table = sql.substring(start, sql.indexOf(");", start));
        assertThat(table).doesNotContain("FOREIGN KEY");
    }
}
