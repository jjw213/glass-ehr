package com.glassehr.hrrecord;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

/** 가족·학력·자격 변경 이력 저장소(#292). append only — 수정·삭제 메서드를 두지 않는다. */
public interface HrRecordChangeLogRepository extends JpaRepository<HrRecordChangeLog, Long> {

    List<HrRecordChangeLog> findByEnterCdAndEmpIdOrderByLogIdDesc(String enterCd, long empId);

    List<HrRecordChangeLog> findByEnterCdAndEmpIdAndRecordKindOrderByLogIdDesc(String enterCd, long empId,
            HrRecordChangeLog.Kind kind);
}