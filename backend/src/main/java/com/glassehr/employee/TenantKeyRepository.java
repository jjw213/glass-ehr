package com.glassehr.employee;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * 고객사 주민등록번호 키(V062 tenant_key). 감싼 키만 읽고 쓴다(평문 키는 DB 에 가지 않는다). #179.
 * 단위 테스트는 이 클래스를 상속한 메모리 가짜를 쓴다.
 */
@Repository
public class TenantKeyRepository {

    /** tenant_key 한 행. 파기된 행은 wrapped 값과 masterVersion 이 null. */
    public record Row(String tenantId, int keyVersion, byte[] wrappedDek, byte[] wrappedHmac, Integer masterVersion,
            String status) {
    }

    private static final RowMapper<Row> MAPPER = (rs, i) -> {
        int mv = rs.getInt("master_version");
        return new Row(rs.getString("tenant_id"), rs.getInt("key_version"), rs.getBytes("wrapped_dek"),
                rs.getBytes("wrapped_hmac"), rs.wasNull() ? null : mv, rs.getString("status"));
    };
    private static final String COLS = "tenant_id, key_version, wrapped_dek, wrapped_hmac, master_version, status";

    private final JdbcTemplate jdbc;

    public TenantKeyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 그 고객사의 모든 키 버전(파기 포함), 새 버전부터. */
    public List<Row> findByTenant(String tenantId) {
        return jdbc.query("SELECT " + COLS + " FROM tenant_key WHERE tenant_id = ? ORDER BY key_version DESC", MAPPER,
                tenantId);
    }

    public Optional<Row> find(String tenantId, int keyVersion) {
        return jdbc.query("SELECT " + COLS + " FROM tenant_key WHERE tenant_id = ? AND key_version = ?", MAPPER,
                tenantId, keyVersion).stream().findFirst();
    }

    /** 감싼 마스터 키 버전이 현재와 다른 파기 전 키(마스터 키 교체 뒤 다시 감쌀 대상). */
    public List<Row> findNeedingRewrap(int currentMasterVersion) {
        return jdbc.query("SELECT " + COLS + " FROM tenant_key WHERE status <> 'DESTROYED' AND master_version <> ?"
                + " ORDER BY tenant_id, key_version", MAPPER, currentMasterVersion);
    }

    /** 한 고객사에서 현재 마스터 키로 다시 감쌀 파기 전 키. */
    public List<Row> findNeedingRewrap(String tenantId, int currentMasterVersion) {
        return jdbc.query("SELECT " + COLS + " FROM tenant_key WHERE tenant_id = ? AND status <> 'DESTROYED'"
                + " AND master_version <> ? ORDER BY key_version", MAPPER, tenantId, currentMasterVersion);
    }

    /** 고객사 ID 전체(기동 배치용). */
    public List<String> tenantIds() {
        return jdbc.queryForList("SELECT tenant_id FROM tenant ORDER BY tenant_id", String.class);
    }

    /** 고객사가 있는가. 없으면 운영자 API 404. */
    public boolean tenantExists(String tenantId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM tenant WHERE tenant_id = ?", Integer.class, tenantId);
        return n != null && n > 0;
    }

    /** 고객사 상태(TRIAL·ACTIVE·SUSPENDED·TERMINATED). 없으면 빈 값. */
    public Optional<String> tenantStatus(String tenantId) {
        return jdbc.queryForList("SELECT status FROM tenant WHERE tenant_id = ?", String.class, tenantId).stream()
                .findFirst();
    }

    /** 키 교체·저장·재암호화를 고객사 단위로 직렬화한다. 호출 트랜잭션이 끝날 때까지 잠금을 유지한다. */
    public void lockTenant(String tenantId) {
        jdbc.queryForObject("SELECT tenant_id FROM tenant WHERE tenant_id = ? FOR UPDATE", String.class, tenantId);
    }

    /** 새 ACTIVE 키. 같은 고객사에 ACTIVE 가 이미 있으면 ux_tenant_key_active 로 DuplicateKeyException. */
    public void insertActive(String tenantId, int keyVersion, byte[] wrappedDek, byte[] wrappedHmac, int masterVersion) {
        jdbc.update("INSERT INTO tenant_key (tenant_id, key_version, wrapped_dek, wrapped_hmac, master_version, status)"
                + " VALUES (?, ?, ?, ?, ?, 'ACTIVE')", tenantId, keyVersion, wrappedDek, wrappedHmac, masterVersion);
    }

    /** ACTIVE 키를 RETIRED 로(교체). 바뀐 행 수. */
    public int retireActive(String tenantId) {
        return jdbc.update("UPDATE tenant_key SET status = 'RETIRED', retired_at = SYSTIMESTAMP"
                + " WHERE tenant_id = ? AND status = 'ACTIVE'", tenantId);
    }

    public void rewrap(String tenantId, int keyVersion, byte[] wrappedDek, byte[] wrappedHmac, int masterVersion) {
        jdbc.update("UPDATE tenant_key SET wrapped_dek = ?, wrapped_hmac = ?, master_version = ?"
                + " WHERE tenant_id = ? AND key_version = ? AND status <> 'DESTROYED'", wrappedDek, wrappedHmac,
                masterVersion, tenantId, keyVersion);
    }

    /** 감싼 키를 지운다(암호학적 파기). activeToo 가 false 면 RETIRED 만. 바뀐 행 수. */
    public int destroy(String tenantId, boolean activeToo) {
        return jdbc.update("UPDATE tenant_key SET status = 'DESTROYED', wrapped_dek = NULL, wrapped_hmac = NULL,"
                + " master_version = NULL, destroyed_at = SYSTIMESTAMP WHERE tenant_id = ? AND status "
                + (activeToo ? "<> 'DESTROYED'" : "= 'RETIRED'"), tenantId);
    }

    /** 특정 ACTIVE 버전보다 오래된 RETIRED 키만 파기한다. 이후 생긴 키는 절대 건드리지 않는다. */
    public int destroyRetiredBefore(String tenantId, int activeVersion) {
        return jdbc.update("UPDATE tenant_key SET status = 'DESTROYED', wrapped_dek = NULL, wrapped_hmac = NULL,"
                + " master_version = NULL, destroyed_at = SYSTIMESTAMP WHERE tenant_id = ? AND status = 'RETIRED'"
                + " AND key_version < ?", tenantId, activeVersion);
    }
}
