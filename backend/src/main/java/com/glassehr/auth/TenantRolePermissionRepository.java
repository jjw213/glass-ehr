package com.glassehr.auth;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

/** 고객사 역할별 권한 조회 전용(#180). 고객사는 세션(주체 법인의 고객사)에서만 받는다. */
public interface TenantRolePermissionRepository extends Repository<TenantRolePermission, TenantRolePermission.Id> {

    @Query("select p.id.permCode from TenantRolePermission p where p.id.tenantId = :tenantId and p.id.roleCode in :roles")
    List<String> findPermCodes(@Param("tenantId") String tenantId, @Param("roles") Collection<String> roles);
}
