package com.glassehr.code;

import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

/** 발령코드별 사유 규칙. 법인별 테이블이라 첫 인자로 enterCd 를 받는 메서드만 쓴다. */
public interface AppointmentTypeRuleRepository extends JpaRepository<AppointmentTypeRule, AppointmentTypeRule.Key> {

    Optional<AppointmentTypeRule> findByEnterCdAndCode(String enterCd, String code);

    List<AppointmentTypeRule> findByEnterCd(String enterCd);
}
