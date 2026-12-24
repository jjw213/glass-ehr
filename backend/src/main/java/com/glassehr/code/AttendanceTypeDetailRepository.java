package com.glassehr.code;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** 근태 구분 코드별 속성(#373). 법인별 테이블이므로 enterCd 를 받는 메서드만 쓴다(docs/tenant-design.md 5.2). */
public interface AttendanceTypeDetailRepository extends JpaRepository<AttendanceTypeDetail, AttendanceTypeDetail.Key> {

    Optional<AttendanceTypeDetail> findByEnterCdAndCode(String enterCd, String code);

    List<AttendanceTypeDetail> findByEnterCd(String enterCd);
}
