package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class SupportLoginSessionRepositoryTest {

    @Test
    @SuppressWarnings("unchecked")
    void 민감정보_열람_요약은_일반_로그와_주민등록번호_로그를_함께_센다() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        SupportLoginSessionRepository repository = new SupportLoginSessionRepository(jdbc);

        repository.privacyCounts("C001", 42L);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), eq("C001"), eq(42L), eq("C001"), eq(42L));
        String query = sql.getValue().replaceAll("\\s+", " ");
        assertThat(query).contains("FROM privacy_access_log WHERE enter_cd = ? AND support_id = ? AND result = 'SUCCESS'",
                "UNION ALL SELECT 'RRN' AS item_code FROM rrn_access_log",
                "WHERE enter_cd = ? AND support_id = ? AND result = 'SUCCESS'", "GROUP BY item_code");
    }
}
