package com.glassehr.code;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 공통코드 참조 목록(그룹 → 테이블·컬럼). 코드 삭제·사용처 조회는 이 목록 한 곳만 본다(#140).
 * 새 테이블이 공통코드를 참조하게 되면 여기에 추가한다. 마이그레이션의 *_code 컬럼이 이 목록이나
 * 공통코드가 아닌 컬럼 목록 중 어디에도 없으면 CodeReferencesSchemaScriptTest 가 실패한다.
 * 모든 테이블은 enter_cd 를 가진 법인별 테이블이다. 같은 법인 행만 센다.
 */
public final class CodeReferences {

    /**
     * 참조 테이블 하나.
     *
     * @param table       테이블 이름(SQL 에 그대로 들어가므로 이 클래스의 상수만 쓴다)
     * @param label       화면 이름
     * @param columns     코드값을 담는 컬럼(하나라도 같으면 참조)
     * @param dateColumn  사용처 행 목록에 보일 일자 컬럼
     * @param dateLabel   일자 컬럼 화면 이름
     * @param employeeScoped 사원과 연결된 사용처인지 여부
     */
    public record Ref(String table, String label, List<String> columns, String dateColumn, String dateLabel,
            boolean employeeScoped) {
        public Ref(String table, String label, List<String> columns, String dateColumn, String dateLabel) {
            this(table, label, columns, dateColumn, dateLabel, true);
        }

        /** 사원 테이블 자신이면 사원 조인 없이 사번·이름을 읽는다. 나머지는 emp_id 로 사원을 조인한다. */
        public boolean isEmployeeTable() {
            return "employee".equals(table);
        }
    }

    private static Ref employee(String... columns) {
        return new Ref("employee", "사원", List.of(columns), "hire_date", "입사일");
    }

    private static Ref appointment(String... columns) {
        return new Ref("hr_appointment", "발령 이력", List.of(columns), "effective_date", "발령일");
    }

    private static final Ref CONTRACT = new Ref("employment_contract", "근로계약", List.of("contract_type_code"),
            "start_date", "계약 시작일");

    private static final Ref RETIREMENT = new Ref("retirement_case", "퇴직 처리", List.of("retire_reason_code"),
            "retire_date", "퇴직일");

    /** 그룹별 참조. 화면에서 만든 사용자 그룹은 참조하는 테이블이 없다. */
    static final Map<String, List<Ref>> BY_GROUP = Map.ofEntries(
            Map.entry(CodeGroups.JOB_GRADE, List.of(employee("job_grade_code"),
                    appointment("before_job_grade_code", "after_job_grade_code"),
                    // 급여표(V170, #513): 직급×호봉 금액과 '급여표 따름' 임금 이력
                    new Ref("pay_salary_table_amount", "급여표", List.of("job_grade_code"), "effective_from",
                            "적용 시작일", false),
                    new Ref("pay_emp_wage", "임금 이력(급여표 따름)", List.of("job_grade_code"), "effective_from",
                            "적용 시작일"))),
            Map.entry(CodeGroups.JOB_TITLE, List.of(employee("job_title_code"),
                    appointment("before_job_title_code", "after_job_title_code"))),
            Map.entry(CodeGroups.JOB_FAMILY, List.of(employee("job_family_code"))),
            Map.entry(CodeGroups.EMPLOYMENT_TYPE, List.of(employee("employment_type_code"), CONTRACT)),
            Map.entry(CodeGroups.WORK_LOCATION, List.of(employee("work_location_code"))),
            Map.entry(CodeGroups.RETIREMENT_REASON, List.of(employee("retire_reason_code"), RETIREMENT,
                    appointment("retire_reason_code"))),
            Map.entry(CodeGroups.APPOINTMENT_TYPE, List.of(appointment("appt_type_code"))),
            Map.entry(CodeGroups.LEAVE_OF_ABSENCE_TYPE, List.of(appointment("leave_type_code"),
                    // 휴직 종류별 급여 지급률(V172, #571): 법인 설정
                    new Ref("pay_leave_rate", "휴직 지급률", List.of("leave_type_code"), "effective_from",
                            "적용 시작일", false))),
            Map.entry(CodeGroups.LEAVE_TYPE, List.of(new Ref("leave_request", "휴가 신청", List.of("leave_type_code"),
                    "start_date", "휴가 시작일"),
                    new Ref("leave_ledger", "휴가 원장", List.of("leave_type_code"), "entry_date", "원장 일자"),
                    new Ref("leave_grant_rule", "휴가 발생 규칙", List.of("leave_type_code"),
                            "valid_from", "적용 시작일", false))),
            // 근태 예외 신청(#286 V103)이 신청 당시 근태코드를 남긴다. 신청에 쓴 코드는 지우지 않는다.
            // 근태 구분 신청(#374 V117)도 신청한 근태코드를 남긴다.
            Map.entry(CodeGroups.ATTENDANCE_TYPE, List.of(new Ref("attendance_exception_request", "근태 예외 신청",
                    List.of("exception_code"), "work_date", "근무일"),
                    new Ref("attendance_type_request", "근태 구분 신청", List.of("type_code"), "from_date", "시작일"),
                    // 근태 구분 사용 기록(#357 V119, 출장·외근·재택·교육 등)
                    new Ref("attendance_type_use", "근태 구분 사용 기록", List.of("attendance_type_code"), "work_date",
                            "근무일"))),
            Map.entry(CodeGroups.FAMILY_RELATION,
                    List.of(new Ref("hr_family", "가족 정보", List.of("relation_code"), "birth_date", "생년월일"))),
            Map.entry(CodeGroups.SCHOOL_TYPE, List.of(new Ref("hr_education", "학력 정보", List.of("school_type_code"),
                    "enter_ym", "입학 연월"))),
            Map.entry(CodeGroups.GRADUATION_TYPE,
                    List.of(new Ref("hr_education", "학력 정보", List.of("graduate_type_code"), "grad_ym",
                            "졸업 연월"))),
            Map.entry(CodeGroups.LICENSE_TYPE,
                    List.of(new Ref("hr_license", "자격 정보", List.of("license_type_code"), "acquired_date", "취득일"))),
            // 급여 지급 계좌(#415 V130)의 은행
            Map.entry(CodeGroups.PAY_BANK, List.of(new Ref("pay_emp_account", "급여 지급 계좌", List.of("bank_code"),
                    "effective_from", "적용 시작일"))));

    private CodeReferences() {
    }

    public static List<Ref> of(String groupCode) {
        return BY_GROUP.getOrDefault(groupCode, List.of());
    }

    public static Optional<Ref> find(String groupCode, String table) {
        return of(groupCode).stream().filter(r -> r.table().equals(table)).findFirst();
    }
}
