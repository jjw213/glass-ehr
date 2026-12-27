package com.glassehr.payroll;

import java.sql.Date;
import java.sql.ResultSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PayEmpInfoStoreTest {
    @Test
    void 주_소정근로시간_미입력과_0분을_구분한다() throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        ResultSet rs = mock(ResultSet.class);
        when(rs.getLong(1)).thenReturn(1L, 2L);
        when(rs.getDate(2)).thenReturn(Date.valueOf("1990-01-01"));
        when(rs.getObject(3, Integer.class)).thenReturn(null, 0);
        when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<PayEmpInfoStore.InsuranceProfile>>any(),
                eq("C001"))).thenAnswer(inv -> {
                    RowMapper<PayEmpInfoStore.InsuranceProfile> mapper = inv.getArgument(1);
                    return List.of(mapper.mapRow(rs, 0), mapper.mapRow(rs, 1));
                });

        assertThat(new PayEmpInfoStore(jdbc).insuranceProfiles("C001"))
                .extracting(PayEmpInfoStore.InsuranceProfile::weeklyContractMinutes).containsExactly(null, 0);
    }
}
