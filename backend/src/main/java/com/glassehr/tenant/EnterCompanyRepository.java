package com.glassehr.tenant;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** 법인 마스터 조회. enter_company 는 전체 공통 테이블이라 법인 조건을 걸지 않는다(tenant-design.md 3.1). */
public interface EnterCompanyRepository extends JpaRepository<EnterCompany, String> {

    /** 한 고객사의 사용 중인 법인만, 정렬 순서·법인 코드 순(#152 전환 목록, #153 로그인 화면 회사 선택). */
    List<EnterCompany> findByTenantIdAndActiveTrueOrderBySortOrderAscEnterCdAsc(String tenantId);

    /** 사용 중인 모든 법인, 법인 코드 순(#291 법인별로 도는 배치). */
    List<EnterCompany> findByActiveTrueOrderByEnterCdAsc();

    /** 있고 사용 중인 법인인가. */
    boolean existsByEnterCdAndActiveTrue(String enterCd);
}
