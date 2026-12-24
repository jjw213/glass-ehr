package com.glassehr.auth;

/**
 * API 권한. V013·V033 app_permission 코드와 같아야 한다(AuthSchemaScriptTest). 역할별 부여는 app_role_permission.
 */
public enum Permission {
    /** 법인 전환 — 그룹 관리자(V033, docs/tenant-design.md 4.3) */
    ENTER_SWITCH,
    /** 법인 관리(목록·추가·사용 중지) — 그룹 관리자(V052, #130) */
    ENTER_COMPANY_MANAGE,
    /** 고객사 역할·권한 관리 — 그룹 관리자(V063, #180). GROUP_ADMIN 권한은 고객사가 바꿀 수 없다 */
    ROLE_MANAGE,
    /** 고객사 API 키 발급·폐기 — 그룹 관리자(V065, #203) */
    API_KEY_MANAGE,
    /** 사용자 지원 전환 — 기본 관리자·그룹 관리자(V067, #197). docs/support-login-design.md 1장 */
    USER_SUPPORT_LOGIN,
    /** 전체 사원 조회 */
    EMP_READ_ALL,
    /** 자기 부서(하위 포함) 사원 조회 — 부서장 */
    EMP_READ_DEPT,
    /** 본인 정보 조회 — 모든 사용자 */
    EMP_READ_SELF,
    /** 다른 사원 인적사항(생년월일·주소·이력·메모) 원문 보기 */
    EMP_PERSONAL_VIEW,
    /** 사원 등록·수정·퇴직 처리·주민등록번호 등록 */
    EMP_WRITE,
    /** 사원 목록 내려받기 */
    EMP_EXPORT,
    /** 주민등록번호 원문 조회 */
    RRN_REVEAL,
    /** 부서 신설·변경·폐지 */
    ORG_WRITE,
    /** 공통코드 추가·수정 */
    CODE_WRITE,
    /** 개인정보 조회 로그 보기 */
    PRIVACY_LOG_READ,
    /** 근태 월 마감 단계 진행·마감 후 수정 요청 처리 — 관리자·인사(V077, #219). docs/common-parts-design.md 5장 */
    ATTENDANCE_CLOSE,
    /** 근태 월 마감 되돌리기(사유 필수) — 관리자(V077, #219) */
    ATTENDANCE_CLOSE_REVERT,
    /** 급여 월 단계 진행·마감 후 수정 요청 처리 — 관리자·급여(V077, #219) */
    PAYROLL_CLOSE,
    /** 급여 월 단계 되돌리기(사유 필수) — 관리자(V077, #219) */
    PAYROLL_CLOSE_REVERT,
    /** 휴가 발생 규칙 관리·수동/일괄 부여·조정 — 관리자·인사(V084, #160) */
    LEAVE_GRANT_MANAGE,
    /** 근태 실적 기준(간주·타각 정책) 관리 — 관리자·인사(V089, #284) */
    ATTENDANCE_RECORD_POLICY_ADMIN,
    /** 타각 좌표 원문 열람(사유 필수, 한 건씩, 조회 기록) — 기본 역할에 없음, 역할·권한 화면에서 부여(V123, #395) */
    PUNCH_LOCATION_VIEW
}
