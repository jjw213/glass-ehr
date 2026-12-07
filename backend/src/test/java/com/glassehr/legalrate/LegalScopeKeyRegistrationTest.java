package com.glassehr.legalrate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

/** V055 의 legal_scope_item 등록과 {@link LegalScopeKey}가 어긋나지 않는지 검사한다. DB 없이 돈다. 법정 수치는 검증하지 않는다. */
class LegalScopeKeyRegistrationTest {

    private static final Pattern KEY_INSERT = Pattern.compile(
            "INSERT INTO legal_scope_item \\(scope_key, scope_name\\) VALUES \\('([A-Z0-9_]+)',");

    @Test
    void 마이그레이션_등록_키와_enum이_같다() throws IOException {
        String sql = new ClassPathResource("db/oracle/V055__legal_scope.sql").getContentAsString(StandardCharsets.UTF_8);
        Matcher m = KEY_INSERT.matcher(sql);
        Set<String> registered = new java.util.HashSet<>();
        while (m.find()) {
            registered.add(m.group(1));
        }
        Set<String> keys = Arrays.stream(LegalScopeKey.values()).map(Enum::name).collect(Collectors.toSet());
        assertThat(registered).isEqualTo(keys);
    }

    @Test
    void 마이그레이션은_적용_규모_값을_넣지_않는다() throws IOException {
        String sql = new ClassPathResource("db/oracle/V055__legal_scope.sql").getContentAsString(StandardCharsets.UTF_8);
        assertThat(sql).doesNotContain("INSERT INTO legal_scope (");
    }
}
