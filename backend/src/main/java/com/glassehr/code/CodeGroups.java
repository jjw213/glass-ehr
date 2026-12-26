package com.glassehr.code;

import java.util.List;

/**
 * 로직이 참조하는 공통코드 그룹코드. 시드(V007__common_code_seed.sql, V014__hr_appointment.sql,
 * V094__hr_family_education_license.sql)와 같아야 한다(CommonCodeSeedScriptTest).
 * 그룹은 마이그레이션으로만 추가한다. 화면에서는 그룹 안의 코드만 추가·수정한다.
 */
public final class CodeGroups {

    /** 직급 */
    public static final String JOB_GRADE = "JOB_GRADE";
    /** 직책 */
    public static final String JOB_TITLE = "JOB_TITLE";
    /** 직군 */
    public static final String JOB_FAMILY = "JOB_FAMILY";
    /** 고용형태. 기간제 및 단시간근로자 보호 등에 관한 법률 제2조 제1호·제2호의 구분을 따른다. */
    public static final String EMPLOYMENT_TYPE = "EMPLOYMENT_TYPE";
    /** 근무지 */
    public static final String WORK_LOCATION = "WORK_LOCATION";
    /** 퇴직사유 */
    public static final String RETIREMENT_REASON = "RETIREMENT_REASON";

    /** 인사발령 유형(V014__hr_appointment.sql). 코드값은 com.glassehr.appointment.AppointmentType 과 같다. */
    public static final String APPOINTMENT_TYPE = "APPOINTMENT_TYPE";

    /** 휴직 유형(V078, #115). 처리방식은 CodeSysTypes.LeaveOfAbsenceType. */
    public static final String LEAVE_OF_ABSENCE_TYPE = "LEAVE_OF_ABSENCE_TYPE";

    /** 휴가 종류(V041, #143). 근태관리 > 근태코드 관리에서 편집한다(edit_page='attendanceCodes'). */
    public static final String LEAVE_TYPE = "LEAVE_TYPE";
    /** 근태 구분(V041, #143). 근무로 인정되는(근로시간에 넣는) 구분. 근태관리 > 근태코드 관리에서 편집한다. */
    public static final String ATTENDANCE_TYPE = "ATTENDANCE_TYPE";

    /** 근태코드 그룹(V041). ALL 과 따로 둔다(ALL 은 V007·V014 시드 비교용). */
    public static final List<String> ATTENDANCE = List.of(LEAVE_TYPE, ATTENDANCE_TYPE);

    /** 가족 관계(V094, #292). 인사기록카드 가족 정보(hr_family.relation_code). */
    public static final String FAMILY_RELATION = "FAMILY_RELATION";
    /** 학교 구분(V094, #292). hr_education.school_type_code. */
    public static final String SCHOOL_TYPE = "SCHOOL_TYPE";
    /** 졸업 구분(V094, #292). hr_education.graduate_type_code. */
    public static final String GRADUATION_TYPE = "GRADUATION_TYPE";
    /** 자격 종류(V094, #292). hr_license.license_type_code. */
    public static final String LICENSE_TYPE = "LICENSE_TYPE";

    /** 은행(V130, #415). 급여 지급 계좌(pay_emp_account.bank_code). 기본 코드 없음 — ALL 과 따로 둔다. */
    public static final String PAY_BANK = "PAY_BANK";

    /** 시드 파일 순서(V007 → V014 → V094)대로. */
    public static final List<String> ALL = List.of(JOB_GRADE, JOB_TITLE, JOB_FAMILY, EMPLOYMENT_TYPE, WORK_LOCATION,
            RETIREMENT_REASON, APPOINTMENT_TYPE, FAMILY_RELATION, SCHOOL_TYPE, GRADUATION_TYPE, LICENSE_TYPE);

    /** 그룹코드·코드값 형식. DB CHECK(ck_common_code_code)와 같다. */
    public static final String CODE_PATTERN = "^[A-Z][A-Z0-9_]{0,29}$";

    private CodeGroups() {
    }
}
