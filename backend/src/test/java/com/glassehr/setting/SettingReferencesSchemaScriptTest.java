package com.glassehr.setting;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.code.CodeReferences.Ref;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * 설정 참조 목록({@link SettingReferences}) 누락 검사(#223, docs/common-parts-design.md 7.3, Oracle 없이).
 * 마이그레이션의 CREATE TABLE·ALTER TABLE ADD 에서 설정 ID 이름의 컬럼(pattern_id·work_pattern_id·form_id)을 모아,
 * 참조 목록이나 설정의 일부 목록({@link #NOT_USAGE}) 중 한 곳에 있는지 본다.
 */
class SettingReferencesSchemaScriptTest {

    /** 설정 ID 컬럼 이름 → 설정 종류. */
    static final Map<String, String> ID_COLUMNS = Map.of(
            "pattern_id", SettingReferences.WORK_PATTERN,
            "work_pattern_id", SettingReferences.WORK_PATTERN,
            "form_id", SettingReferences.FORM);

    /** 설정 자신이거나 설정의 일부(설정과 함께 지워지는 것)라 사용처가 아닌 컬럼. */
    static final Set<String> NOT_USAGE = Set.of(
            "work_pattern.pattern_id", "form_def.form_id", "form_def_version.form_id");

    private static final Pattern CREATE = Pattern.compile("(?is)^\\s*CREATE TABLE\\s+\"?(\\w+)\"?\\s*\\((.*)$");
    private static final Pattern ALTER_ADD = Pattern.compile("(?is)^\\s*ALTER TABLE\\s+(\\w+)\\s+ADD\\b(.*)$");
    private static final Pattern ID_COLUMN = Pattern.compile("(?i)(?:^|[\\s(,])(\\w+_id)\\s+NUMBER\\b");

    static Set<String> idColumns() throws IOException {
        Set<String> out = new TreeSet<>();
        Resource[] rs = new PathMatchingResourcePatternResolver().getResources("classpath:db/oracle/V*.sql");
        for (Resource r : rs) {
            StringBuilder sb = new StringBuilder();
            for (String line : r.getContentAsString(StandardCharsets.UTF_8).split("\n")) {
                if (!line.strip().startsWith("--")) {
                    sb.append(line).append('\n');
                }
            }
            for (String stmt : sb.toString().split(";")) {
                Matcher m = CREATE.matcher(stmt);
                if (!m.find()) {
                    m = ALTER_ADD.matcher(stmt);
                    if (!m.find()) {
                        continue;
                    }
                }
                String table = m.group(1).toLowerCase(Locale.ROOT);
                Matcher c = ID_COLUMN.matcher(m.group(2));
                while (c.find()) {
                    String col = c.group(1).toLowerCase(Locale.ROOT);
                    if (ID_COLUMNS.containsKey(col)) {
                        out.add(table + "." + col);
                    }
                }
            }
        }
        return out;
    }

    static Set<String> referenced(String kind) {
        Set<String> out = new TreeSet<>();
        for (Ref ref : SettingReferences.of(kind)) {
            ref.columns().forEach(col -> out.add(ref.table() + "." + col));
        }
        return out;
    }

    @Test
    void 마이그레이션의_설정_ID_컬럼은_참조_목록이나_사용처_아님_목록에_있다() throws IOException {
        Set<String> missing = new TreeSet<>(idColumns());
        missing.removeAll(NOT_USAGE);
        missing.removeAll(referenced(SettingReferences.WORK_PATTERN));
        missing.removeAll(referenced(SettingReferences.FORM));
        assertThat(missing).as("설정을 참조하면 SettingReferences 에, 아니면 NOT_USAGE 에 추가").isEmpty();
    }

    @Test
    void 참조_목록의_컬럼은_스키마에_있다() throws IOException {
        Set<String> all = new TreeSet<>(idColumns());
        all.addAll(NOT_USAGE);
        assertThat(all).containsAll(referenced(SettingReferences.WORK_PATTERN))
                .containsAll(referenced(SettingReferences.FORM));
        // rule_id 는 여러 규칙 테이블이 같이 쓰는 이름이라 이름 검사 대신 휴가 원장만 직접 본다
        assertThat(SettingReferences.of(SettingReferences.LEAVE_GRANT_RULE)).extracting(Ref::table)
                .containsExactly("leave_ledger");
    }
}
