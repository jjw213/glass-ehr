package com.glassehr.hrrecord;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** 가족 정보 저장소(#292). 모든 조회는 enterCd(사원 법인)로 시작한다 — 다른 법인 행이 섞이지 않게(#124). */
public interface HrFamilyRepository extends JpaRepository<HrFamily, Long> {

    List<HrFamily> findByEnterCdAndEmpIdOrderByFamilyIdAsc(String enterCd, long empId);

    Optional<HrFamily> findByEnterCdAndFamilyId(String enterCd, long familyId);
}