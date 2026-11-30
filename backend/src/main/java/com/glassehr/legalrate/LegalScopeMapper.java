package com.glassehr.legalrate;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** SQL: resources/mapper/legalrate/LegalScopeMapper.xml */
@Mapper
public interface LegalScopeMapper {

    /** 조회일에 유효한 행을 모두 돌려준다. 정상 데이터라면 0건 또는 1건이며, 2건 이상은 기간 겹침 데이터 오류다. */
    List<LegalScopeRow> findEffective(
            @Param("scopeKey") String scopeKey,
            @Param("asOfDate") LocalDate asOfDate);

    /** 그 키의 가장 이른 적용시작일. 행이 없으면 null. */
    LocalDate findFirstEffectiveFrom(@Param("scopeKey") String scopeKey);
}
