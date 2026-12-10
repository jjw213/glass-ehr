package com.glassehr.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * 예전 Node 서버 HR_ 테이블 정리 스크립트(#82, db/oracle/cleanup/drop_hr_legacy.sql) 정적 검사(Oracle 없이).
 * Spring 에도 hr_ 로 시작하는 테이블(hr_appointment 등)이 있으므로, 스크립트가 Node 테이블 13개만 지우는지 본다.
 */
class HrLegacyCleanupScriptTest {

    /** 삭제한 server/sql/schema.oracle.sql 의 CREATE TABLE 13개. */
    static final Set<String> NODE_TABLES = Set.of(
            "HR_DEPTS", "HR_EMPLOYEES", "HR_SESSIONS", "HR_ATTENDANCE", "HR_APPROVALS", "HR_APPROVAL_STEPS",
            "HR_LEAVES", "HR_PAYSLIPS", "HR_PAYSLIP_ITEMS", "HR_THREADS", "HR_MESSAGES", "HR_NOTICES", "HR_EVENTS");

    private static String read(Resource r) throws IOException {
        return new String(r.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    }

    private static String script() throws IOException {
        return read(new ClassPathResource("db/oracle/cleanup/drop_hr_legacy.sql"));
    }

    /** 주석을 뺀 본문. */
    private static String body(String sql) {
        return sql.replaceAll("(?m)--.*$", "");
    }

    @Test
    void 지우는_테이블은_Node_테이블_13개뿐이다() throws IOException {
        String sql = body(script());
        Matcher m = Pattern.compile("'(HR_[A-Z_]+)'").matcher(sql);
        Set<String> named = new TreeSet<>();
        while (m.find()) named.add(m.group(1));
        assertThat(named).containsExactlyInAnyOrderElementsOf(NODE_TABLES);
        // 패턴 삭제 금지: Spring 의 hr_appointment 등까지 지울 수 있다.
        assertThat(sql.toUpperCase(Locale.ROOT)).doesNotContain("LIKE");
        assertThat(sql).contains("CASCADE CONSTRAINTS PURGE");
    }

    @Test
    void 실행_전_백업_안내가_있다() throws IOException {
        String sql = script();
        assertThat(sql).contains("실행 전에 반드시 백업").contains("expdp").contains("마이그레이션 파일이 아니다");
    }

    @Test
    void 마이그레이션이_만든_테이블과_겹치지_않는다() throws IOException {
        Resource[] migrations = new PathMatchingResourcePatternResolver().getResources("classpath:db/oracle/V*.sql");
        assertThat(migrations).isNotEmpty();
        Pattern create = Pattern.compile("(?i)CREATE\\s+TABLE\\s+(\\w+)");
        Set<String> springTables = new TreeSet<>();
        for (Resource r : migrations) {
            Matcher m = create.matcher(read(r));
            while (m.find()) springTables.add(m.group(1).toUpperCase(Locale.ROOT));
        }
        assertThat(springTables).contains("HR_APPOINTMENT");
        assertThat(springTables).doesNotContainAnyElementsOf(NODE_TABLES);
    }
}
