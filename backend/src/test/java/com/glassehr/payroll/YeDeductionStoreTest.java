package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantKeyedData.Batch;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.employee.TenantRrnKeys.DataKey;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.KeyHolder;

class YeDeductionStoreTest {
    private static String testKey() {
        byte[] key = new byte[32];
        new java.security.SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    private final RrnCrypto crypto = new RrnCrypto("1:" + testKey(), "1", testKey());
    private final TenantRrnKeys keys = mock(TenantRrnKeys.class);
    private final ResultSet row = mock(ResultSet.class);
    private final PreparedStatement ps = mock(PreparedStatement.class);
    private final JdbcTemplate jdbc = spy(new JdbcTemplate() {
        @Override
        public int update(PreparedStatementCreator creator, KeyHolder holder) {
            try {
                Connection con = mock(Connection.class);
                when(con.prepareStatement(anyString(), any(String[].class))).thenReturn(ps);
                creator.createPreparedStatement(con);
                holder.getKeyList().add(Map.of("evidence_id", 5L));
                return 1;
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }

        @Override
        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            try {
                return List.of(mapper.mapRow(row, 0));
            } catch (SQLException e) {
                throw new AssertionError(e);
            }
        }
    });
    private final YeDeductionStore store = new YeDeductionStore(jdbc, keys, crypto);

    @Test
    void 증빙은_암호문과_키_버전을_저장하고_다른_정산으로_옮기면_열리지_않는다() throws Exception {
        DataKey old = new DataKey("T", 2, crypto.newDataKey(), null);
        when(keys.tenantOf("C001")).thenReturn("T");
        when(keys.current("T")).thenReturn(old);
        when(keys.find("T", 2)).thenReturn(Optional.of(old));
        byte[] pdf = YeDeductionServiceTest.PDF;
        store.insertEvidence("C001", 1, "가짜병원", null, 1000, "a.pdf", "application/pdf", pdf, "sha", "emp7");
        verify(keys).lockTenant("T");
        var sealed = ArgumentCaptor.forClass(byte[].class);
        verify(ps).setBytes(eq(8), sealed.capture());
        verify(ps).setInt(11, 2);
        assertThat(sealed.getValue()).isNotEqualTo(pdf);
        when(row.getBytes(3)).thenReturn(sealed.getValue());
        when(row.getInt(4)).thenReturn(2);
        when(row.getLong(5)).thenReturn(1L);
        when(row.getString(6)).thenReturn("sha");
        assertThat(store.evidenceFile("C001", 5).orElseThrow().content()).isEqualTo(pdf);
        when(row.getLong(5)).thenReturn(9L);
        assertThatThrownBy(() -> store.evidenceFile("C001", 5)).isInstanceOf(IllegalStateException.class);

        DataKey current = new DataKey("T", 3, crypto.newDataKey(), null);
        when(row.getString(1)).thenReturn("C001");
        when(row.getLong(2)).thenReturn(5L);
        when(row.getLong(3)).thenReturn(1L);
        when(row.getString(4)).thenReturn("sha");
        when(row.getInt(5)).thenReturn(2);
        doReturn(sealed.getValue()).when(jdbc).queryForObject(anyString(), eq(byte[].class), eq("C001"), eq(5L));
        doReturn(1).when(jdbc).update(anyString(), any(byte[].class), eq(3), eq("C001"), eq(5L));
        assertThat(store.reencrypt("T", keys, current, 0, 10)).isEqualTo(new Batch(5, 1, 0));
        verify(jdbc).update(anyString(), sealed.capture(), eq(3), eq("C001"), eq(5L));
        assertThat(crypto.openData(current.dek(), "ye_evidence:C001:1:sha", sealed.getValue())).isEqualTo(pdf);
    }
}
