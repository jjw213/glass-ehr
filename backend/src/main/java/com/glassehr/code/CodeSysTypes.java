package com.glassehr.code;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 공통코드 처리방식(sys_type, #141). 로직은 코드값이 아니라 그 코드의 처리방식을 보고 판단한다.
 * 관리자는 같은 처리방식의 코드를 새로 만들 수 있지만 처리방식 목록 자체는 바꾸지 않는다(서버 고정).
 *
 * <p>저장 컬럼은 #143 이 만든 {@code common_code.process_type}이다(같은 개념이라 컬럼을 하나 더 두지 않는다).
 * 목록은 DB CHECK {@code ck_common_code_process}(V050)와 같아야 한다(CodeSysTypesSchemaScriptTest).
 * 근태코드 그룹(LEAVE_TYPE·ATTENDANCE_TYPE)의 처리방식은 {@link AttendanceCodeService#PROCESS_TYPES}가 정하고
 * 근태코드 관리 화면에서 다룬다.
 */
public final class CodeSysTypes {

    /** 화면에 보일 처리방식 한 개. */
    public record SysType(String code, String name) {
    }

    /** 고용형태 처리방식. 기간제 및 단시간근로자 보호 등에 관한 법률(기간제법) 제2조의 구분. */
    public enum EmploymentType {
        REGULAR("일반(기간의 정함 없음)"),
        /** 기간제법 제2조 제1호 기간제근로자 */
        FIXED_TERM("기간제"),
        /** 기간제법 제2조 제2호 단시간근로자 */
        PART_TIME("단시간"),
        /** 기간제법 제2조 제1호·제2호를 함께 적용(기간제이면서 단시간) */
        FIXED_TERM_PART_TIME("기간제·단시간");

        private final String label;

        EmploymentType(String label) {
            this.label = label;
        }

        /** 기간제법 제2조 제1호(기간의 정함이 있는 근로계약)를 적용하는지. */
        public boolean fixedTerm() {
            return this == FIXED_TERM || this == FIXED_TERM_PART_TIME;
        }

        /** 기간제법 제2조 제2호(단시간근로자)를 적용하는지. */
        public boolean partTime() {
            return this == PART_TIME || this == FIXED_TERM_PART_TIME;
        }

        public static EmploymentType of(CommonCode c) {
            return EmploymentType.valueOf(require(c, CodeGroups.EMPLOYMENT_TYPE));
        }
    }

    /** 퇴직사유 처리방식. 퇴직 체크리스트 구성(com.glassehr.retirement.RetirementChecklist)을 정한다. */
    public enum RetirementReason {
        VOLUNTARY("자진 퇴사"),
        RECOMMENDED("권고사직"),
        RETIREMENT_AGE("정년"),
        CONTRACT_END("계약 만료"),
        /** 해고. 근로기준법 제26조(해고의 예고)·제27조(해고사유 등의 서면통지) 검사 대상 */
        DISMISSAL("해고"),
        /** 전적(계열사 이동). 기존 시드 TRANSFER_AFFILIATE 의 체크리스트(전적 동의서)를 유지하려고 둔다 */
        TRANSFER("전적"),
        DEATH("사망"),
        OTHER("기타");

        private final String label;

        RetirementReason(String label) {
            this.label = label;
        }

        public static RetirementReason of(CommonCode c) {
            return RetirementReason.valueOf(require(c, CodeGroups.RETIREMENT_REASON));
        }
    }

    /** 발령 사유 규칙(#142). 발령코드마다 hr_appt_type_rule 에 두고, 행이 없으면 처리방식 기본값을 쓴다. */
    public enum ReasonRule {
        /** 사유 필수 */
        REQUIRED,
        /** 사유 선택 */
        OPTIONAL,
        /** 조건부: 직급 하향, 직책 해제, 해고(퇴직사유 처리방식 DISMISSAL) 퇴직일 때만 필수 */
        CONDITIONAL
    }

    /**
     * 발령유형 처리방식(#142). 처리방식마다 바꿀 수 있는 항목(소속·직급·직책)과 재직상태 변화가 정해진다.
     * 사유 기본 규칙 근거: 근로기준법 제23조 제1항(해고·휴직·정직·전직·감봉·그 밖의 징벌에는 정당한 이유가 필요)과
     * 제27조(해고사유 서면통지). 입사·승진·직책 임명·복직은 제23조 대상이 아니다. 설계: docs/hr-appointment-design.md.
     */
    public enum AppointmentType {
        /** 입사. 첫 소속·직급(필수)·직책(선택). 이전 값 없음. */
        HIRE("입사", EnumSet.allOf(Field.class), ReasonRule.OPTIONAL, null),
        /** 전보(소속 부서 변경). 근로기준법 제23조 제1항 '전직' */
        TRANSFER("전보", EnumSet.of(Field.DEPT), ReasonRule.REQUIRED, "근로기준법 제23조 제1항"),
        /** 직급 변경(승진·강등). 하향이면 징벌에 해당할 수 있어 조건부 */
        GRADE_CHANGE("직급 변경", EnumSet.of(Field.GRADE), ReasonRule.CONDITIONAL, "근로기준법 제23조 제1항"),
        /** 직책 임명·변경·해제(이후 직책 비움 = 해제). 해제면 조건부 필수 */
        TITLE_CHANGE("직책", EnumSet.of(Field.TITLE), ReasonRule.CONDITIONAL, "근로기준법 제23조 제1항"),
        /** 휴직(남녀고용평등과 일·가정 양립 지원에 관한 법률 제19조 육아휴직 포함). 휴직 시작·종료 예정일 필수. */
        LEAVE("휴직", EnumSet.noneOf(Field.class), ReasonRule.REQUIRED, "근로기준법 제23조 제1항"),
        /** 복직: 휴직 중인 사원만. */
        RETURN("복직", EnumSet.noneOf(Field.class), ReasonRule.OPTIONAL, null),
        /** 퇴직(해고·사망 포함). 해고면 사유 필수(근로기준법 제23조 제1항, 제27조) */
        RETIREMENT("퇴직", EnumSet.noneOf(Field.class), ReasonRule.CONDITIONAL, "근로기준법 제23조 제1항, 제27조"),
        /** 기록만: 인사정보(소속·직급·직책·재직상태)를 바꾸지 않고 이력만 남긴다(예: 포상·견책). */
        RECORD_ONLY("기록만", EnumSet.noneOf(Field.class), ReasonRule.OPTIONAL, null);

        /** 발령이 바꿀 수 있는 소속 항목. */
        public enum Field {
            DEPT("소속"), GRADE("직급"), TITLE("직책");

            private final String label;

            Field(String label) {
                this.label = label;
            }

            public String label() {
                return label;
            }
        }

        private final String label;
        private final Set<Field> changes;
        private final ReasonRule defaultRule;
        private final String defaultLawRef;

        AppointmentType(String label, Set<Field> changes, ReasonRule defaultRule, String defaultLawRef) {
            this.label = label;
            this.changes = changes;
            this.defaultRule = defaultRule;
            this.defaultLawRef = defaultLawRef;
        }

        public String label() {
            return label;
        }

        public boolean changes(Field f) {
            return changes.contains(f);
        }

        /** 발령코드에 규칙 행이 없을 때 쓰는 사유 규칙. */
        public ReasonRule defaultRule() {
            return defaultRule;
        }

        /** 발령코드에 규칙 행이 없을 때 사유란 옆에 보일 근거 문구. null 이면 표시하지 않는다. */
        public String defaultLawRef() {
            return defaultLawRef;
        }

        /** 조건부(CONDITIONAL) 규칙을 쓸 수 있는 처리방식(조건이 정해진 것만). */
        public boolean allowsConditional() {
            return this == GRADE_CHANGE || this == TITLE_CHANGE || this == RETIREMENT;
        }

        public static AppointmentType of(CommonCode c) {
            return AppointmentType.valueOf(require(c, CodeGroups.APPOINTMENT_TYPE));
        }
    }

    /**
     * 휴직 유형 처리방식(#115, V077). 기본 코드 4개의 코드값은 처리방식 이름과 같다.
     * 연차 출근율의 출근 간주·소정근로일 제외 여부는 여기 두지 않고 법인별 규칙 테이블 hr_leave_attendance_rule 이 정한다.
     */
    public enum LeaveOfAbsenceType {
        /** 업무상 부상·질병 휴업(근로기준법 제60조 제6항 제1호) */
        WORK_INJURY("업무상 재해 휴업"),
        /** 육아휴직(남녀고용평등과 일·가정 양립 지원에 관한 법률 제19조, 근로기준법 제60조 제6항 제3호) */
        PARENTAL_LEAVE("육아휴직"),
        PERSONAL("개인 사유 휴직"),
        OTHER("그 밖의 휴직");

        private final String label;

        LeaveOfAbsenceType(String label) {
            this.label = label;
        }

        public static LeaveOfAbsenceType of(CommonCode c) {
            return LeaveOfAbsenceType.valueOf(require(c, CodeGroups.LEAVE_OF_ABSENCE_TYPE));
        }
    }

    /** 처리방식이 있는 그룹 → 처리방식 목록(화면 순서). 이 그룹의 코드는 처리방식이 꼭 있어야 한다. */
    private static final Map<String, List<SysType>> BY_GROUP = Map.of(
            CodeGroups.LEAVE_OF_ABSENCE_TYPE, Arrays.stream(LeaveOfAbsenceType.values())
                    .map(t -> new SysType(t.name(), t.label)).toList(),
            CodeGroups.EMPLOYMENT_TYPE, Arrays.stream(EmploymentType.values())
                    .map(t -> new SysType(t.name(), t.label)).toList(),
            CodeGroups.RETIREMENT_REASON, Arrays.stream(RetirementReason.values())
                    .map(t -> new SysType(t.name(), t.label)).toList(),
            CodeGroups.APPOINTMENT_TYPE, Arrays.stream(AppointmentType.values())
                    .map(t -> new SysType(t.name(), t.label)).toList());

    private CodeSysTypes() {
    }

    /** 그룹의 처리방식 목록. 처리방식이 없는 그룹은 빈 목록. */
    public static List<SysType> of(String groupCode) {
        return BY_GROUP.getOrDefault(groupCode, List.of());
    }

    /** 처리방식이 꼭 있어야 하는 그룹인지(공통코드 화면에서 편집하는 그룹 기준). */
    public static boolean required(String groupCode) {
        return BY_GROUP.containsKey(groupCode);
    }

    static boolean allowed(String groupCode, String sysType) {
        return of(groupCode).stream().anyMatch(t -> t.code().equals(sysType));
    }

    private static String require(CommonCode c, String group) {
        if (!group.equals(c.getGroupCode()) && c.getGroupCode() != null) {
            throw new IllegalArgumentException(group + " 코드가 아니에요: " + c.getGroupCode() + "/" + c.getCode());
        }
        String t = c.getProcessType();
        if (t == null) {
            // V050 CHECK 가 막으므로 생기지 않는다. 생기면 조용히 일반 처리하지 않고 드러낸다.
            throw new IllegalStateException("처리방식이 없는 코드예요: " + group + "/" + c.getCode());
        }
        return t;
    }
}
