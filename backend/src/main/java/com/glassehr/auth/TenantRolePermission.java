package com.glassehr.auth;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import org.hibernate.annotations.Immutable;

/**
 * 고객사 역할별 권한(읽기 전용). 테이블: V063 tenant_role_permission(#180).
 * 쓰기는 {@link TenantRoleService}(JdbcTemplate)가 한다.
 */
@Entity
@Immutable
@Table(name = "tenant_role_permission")
public class TenantRolePermission {

    @Embeddable
    public record Id(@Column(name = "tenant_id", nullable = false) String tenantId,
            @Column(name = "role_code", nullable = false) String roleCode,
            @Column(name = "perm_code", nullable = false) String permCode) implements Serializable {
    }

    @EmbeddedId
    private Id id;

    protected TenantRolePermission() {
    }

    public String getRoleCode() {
        return id.roleCode();
    }

    public String getPermCode() {
        return id.permCode();
    }
}
