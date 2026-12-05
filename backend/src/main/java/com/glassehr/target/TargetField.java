package com.glassehr.target;

import com.glassehr.code.CodeGroups;

/**
 * 대상자 조건 항목(docs/common-parts-design.md 1.1). 고객사가 임의 항목을 만들지 않고 여기에만 추가한다.
 * <p>1차 구현에서 뺀 항목: GENDER(설계 결정 필요 2 — 추천안대로 조건 항목에서 뺌),
 * WORKER_TYPE·WORK_PATTERN(사원별 서비스 계산이라 대량 평가 경로가 필요, 첫 사용처가 생길 때 추가).
 */
public enum TargetField {
    /** 직군 — employee.job_family_code */
    JOB_FAMILY(CodeGroups.JOB_FAMILY),
    /** 고용형태 — employee.employment_type_code */
    EMPLOYMENT_TYPE(CodeGroups.EMPLOYMENT_TYPE),
    /** 직급 — 기준일 발령 이력 */
    JOB_GRADE(CodeGroups.JOB_GRADE),
    /** 직책 — 기준일 발령 이력 */
    JOB_TITLE(CodeGroups.JOB_TITLE),
    /** 조직 — 기준일 발령 이력 소속 부서(부서코드), includeChildren 이면 기준일 조직의 하위 부서 포함 */
    DEPT(null),
    /** 근무지 — employee.work_location_code */
    WORK_LOCATION(CodeGroups.WORK_LOCATION),
    /** 사업장 — employee.site_code (biz_site) */
    SITE(null),
    /** 재직 상태 — 기준일 발령 이력(ACTIVE·ON_LEAVE·RETIRED) */
    EMP_STATUS(null),
    /** 재직기간 — 입사일부터 기준일까지 */
    TENURE(null);

    private final String codeGroup;

    TargetField(String codeGroup) {
        this.codeGroup = codeGroup;
    }

    /** 공통코드 그룹(공통코드 항목이 아니면 null). */
    public String codeGroup() {
        return codeGroup;
    }

    public boolean isTenure() {
        return this == TENURE;
    }
}
