package com.glassehr.hrrecord;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** 자격 정보 저장소(#292). 모든 조회는 enterCd(사원 법인)로 시작한다 — 다른 법인 행이 섞이지 않게(#124). */
public interface HrLicenseRepository extends JpaRepository<HrLicense, Long> {

    List<HrLicense> findByEnterCdAndEmpIdOrderByExpiryDateAscLicenseIdAsc(String enterCd, long empId);

    Optional<HrLicense> findByEnterCdAndLicenseId(String enterCd, long licenseId);

    /** 만료 앞목록(#292): 만료일이 ${\tt until} 이하(지난 만료 포함)인 자격. 만료일 오름차순. */
    List<HrLicense> findByEnterCdAndExpiryDateLessThanEqualOrderByExpiryDateAscLicenseIdAsc(String enterCd,
            LocalDate until);
}