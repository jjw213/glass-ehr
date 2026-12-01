package com.glassehr.tenant;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 고객사 설정(tenant 의 설정 열, V056). 모든 쿼리는 tenant_id 조건을 건다. 열 이름은 {@link TenantSettingKey#column} 만 쓴다. */
@Repository
public class TenantSettingRepository {

    /** 고객사의 설정 값(NULL = 기본값)과 마지막 변경자. */
    public record Row(Map<TenantSettingKey, Integer> values, String updatedBy) {
    }

    private final JdbcTemplate jdbc;

    public TenantSettingRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 그 고객사의 값. 값이 없거나(NULL) 없는 고객사면 empty. */
    public Optional<Integer> find(String tenantId, TenantSettingKey key) {
        List<Integer> rows = jdbc.query("SELECT " + key.column + " FROM tenant WHERE tenant_id = ?",
                (rs, i) -> rs.getObject(1) == null ? null : rs.getInt(1), tenantId);
        return rows.stream().filter(v -> v != null).findFirst();
    }

    /** 그 고객사의 모든 설정 값. 없는 고객사면 empty. */
    public Optional<Row> findRow(String tenantId) {
        StringBuilder cols = new StringBuilder();
        for (TenantSettingKey k : TenantSettingKey.values()) {
            cols.append(k.column).append(", ");
        }
        return jdbc.query("SELECT " + cols + "settings_updated_by FROM tenant WHERE tenant_id = ?", (rs, i) -> {
            Map<TenantSettingKey, Integer> m = new EnumMap<>(TenantSettingKey.class);
            for (TenantSettingKey k : TenantSettingKey.values()) {
                Object v = rs.getObject(k.column);
                if (v != null) {
                    m.put(k, rs.getInt(k.column));
                }
            }
            return new Row(m, rs.getString("settings_updated_by"));
        }, tenantId).stream().findFirst();
    }

    /** 고객사 행을 잠그고 지금 값을 읽는다(동시 수정 직렬화). 없는 고객사면 empty. */
    public Optional<Row> lockRow(String tenantId) {
        jdbc.queryForList("SELECT tenant_id FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class, tenantId);
        return findRow(tenantId);
    }

    public void update(String tenantId, TenantSettingKey key, int value, String actor, LocalDateTime now) {
        jdbc.update("UPDATE tenant SET " + key.column + " = ?, settings_updated_by = ?, updated_at = ? WHERE tenant_id = ?",
                value, actor, Timestamp.valueOf(now), tenantId);
    }
}
