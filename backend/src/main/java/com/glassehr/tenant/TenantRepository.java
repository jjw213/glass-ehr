package com.glassehr.tenant;

import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** 고객사 마스터 조회(V051). */
public interface TenantRepository extends JpaRepository<Tenant, String> {

    /** 서브도메인·회사 코드(slug, 소문자)로 고객사를 찾는다(#153). */
    Optional<Tenant> findBySlug(String slug);
}
