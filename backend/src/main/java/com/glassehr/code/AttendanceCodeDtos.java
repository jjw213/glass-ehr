package com.glassehr.code;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 근태코드 API 요청·응답 형식(#143). 프론트 타입: frontend/src/api/attendanceCodes.ts */
public final class AttendanceCodeDtos {

    private AttendanceCodeDtos() {
    }

    /**
     * 법정 기준값 하나(legal_rate, 조회일 기준). 화면에서 고치지 않는다.
     *
     * @param value null 이면 아직 기준값이 등록되지 않았다(법령 데이터 작업 대기)
     */
    public record LegalValue(String itemCode, String label, BigDecimal value, String unit, LocalDate effectiveFrom) {
    }

    /**
     * 휴가 종류 상세 설정.
     *
     * @param paid            null = 법정휴가(유급 기간은 legalValues)
     * @param annualLimitDays null = 한도 없음
     * @param genderLimit     F/M/null. 기본 코드(법정휴가)에서만 값이 있다
     * @param legalValues     기본 코드의 법정 일수·유급 일수(legal_rate). 약정·무급휴가는 빈 목록
     */
    public record LeaveDetail(boolean unitDay, boolean unitHalfDay, boolean unitHour, Boolean paid,
            boolean proofRequired, BigDecimal annualLimitDays, String genderLimit, String legalBasis,
            List<LegalValue> legalValues, boolean unitQuarterDay, String displayName, boolean hideReason,
            BigDecimal minConsecutiveDays, BigDecimal maxConsecutiveDays) {
    }

    /**
     * 근태 구분(처리방식 WORK) 코드별 속성(#373).
     *
     * @param workRecognition SCHEDULE(근무일정대로 인정·간주)·RECORD(출퇴근 기록대로)·NONE(근무로 보지 않음)
     * @param recordExempt    출퇴근 기록 면제(미출근·퇴근 누락 표시 안 함)
     * @param displayName     근태 현황·근태표 칸 이름. null = 코드명
     */
    public record WorkDetail(String workRecognition, boolean unitDay, boolean unitHalfDay, boolean unitHour,
            boolean recordExempt, boolean approvalRequired, boolean proofRequired, boolean placeRequired,
            String displayName) {
    }

    /** 근태 구분 속성 입력. */
    public record WorkDetailRequest(
            @NotNull(message = "근무 인정 방식을 골라 주세요")
            @Pattern(regexp = "SCHEDULE|RECORD|NONE", message = "근무 인정 방식은 SCHEDULE·RECORD·NONE 중 하나예요")
            String workRecognition,
            @NotNull(message = "종일 사용 여부를 정해 주세요") Boolean unitDay,
            @NotNull(message = "반일 사용 여부를 정해 주세요") Boolean unitHalfDay,
            @NotNull(message = "시간 단위 사용 여부를 정해 주세요") Boolean unitHour,
            @NotNull(message = "출퇴근 기록 면제 여부를 정해 주세요") Boolean recordExempt,
            @NotNull(message = "신청·결재 필요 여부를 정해 주세요") Boolean approvalRequired,
            @NotNull(message = "증빙 필요 여부를 정해 주세요") Boolean proofRequired,
            @NotNull(message = "장소 입력 여부를 정해 주세요") Boolean placeRequired,
            @Size(max = 50, message = "표시 이름은 50자 이내로 써 주세요")
            String displayName) {
    }

    /**
     * 근태코드 한 줄.
     *
     * @param system     기본 코드(삭제 불가)
     * @param leave      휴가 종류(LEAVE_TYPE)의 상세 설정. 근태 구분은 null
     * @param work       근태 구분(처리방식 WORK)의 속성. 그 밖에는 null(#373)
     * @param sameNameActiveElsewhere 사용 중이고, 다른 그룹(휴가 종류↔근태 구분)에도 같은 이름의 사용 중 코드가 있음(#373 경고)
     */
    public record AttendanceCodeView(String groupCode, String code, String name, String description, int sortOrder,
            boolean active, boolean system, String processType, boolean inUse, long usageCount, LeaveDetail leave,
            WorkDetail work, boolean sameNameActiveElsewhere) {

        public AttendanceCodeView(String groupCode, String code, String name, String description, int sortOrder,
                boolean active, boolean system, String processType, boolean inUse, long usageCount,
                LeaveDetail leave) {
            this(groupCode, code, name, description, sortOrder, active, system, processType, inUse, usageCount, leave,
                    null, false);
        }
    }

    /** 휴가 종류 상세 설정 입력. 성별 제한·법정 근거는 마이그레이션으로만 정한다. */
    public record LeaveDetailRequest(
            @NotNull(message = "종일 사용 여부를 정해 주세요") Boolean unitDay,
            @NotNull(message = "반차 사용 여부를 정해 주세요") Boolean unitHalfDay,
            @NotNull(message = "시간 단위 사용 여부를 정해 주세요") Boolean unitHour,
            Boolean paid,
            @NotNull(message = "증빙 필요 여부를 정해 주세요") Boolean proofRequired,
            @DecimalMin(value = "0.5", message = "연간 한도는 0.5일 이상이어야 해요")
            @DecimalMax(value = "366", message = "연간 한도는 366일 이하여야 해요")
            @Digits(integer = 3, fraction = 1, message = "연간 한도는 소수 첫째 자리까지 써 주세요")
            BigDecimal annualLimitDays,
            /* 반반차(2시간) 허용. null = 허용 안 함. */
            Boolean unitQuarterDay,
            /* 팀원에게 보일 이름. 비우면 실제 이름(#162). */
            @Size(max = 50, message = "표시 이름은 50자 이내로 써 주세요")
            String displayName,
            /* 신청 사유를 결재선 밖 사람에게 숨김. null = 숨김. */
            Boolean hideReason,
            @DecimalMin(value = "0.5", message = "최소 연속 사용 일수는 0.5일 이상이어야 해요")
            @DecimalMax(value = "366", message = "최소 연속 사용 일수는 366일 이하여야 해요")
            @Digits(integer = 3, fraction = 1, message = "최소 연속 사용 일수는 소수 첫째 자리까지 써 주세요")
            BigDecimal minConsecutiveDays,
            @DecimalMin(value = "0.5", message = "최대 연속 사용 일수는 0.5일 이상이어야 해요")
            @DecimalMax(value = "366", message = "최대 연속 사용 일수는 366일 이하여야 해요")
            @Digits(integer = 3, fraction = 1, message = "최대 연속 사용 일수는 소수 첫째 자리까지 써 주세요")
            BigDecimal maxConsecutiveDays) {

        /** #162 이전 입력(반반차·표시 이름·사유 숨김·연속 일수 없음). */
        public LeaveDetailRequest(Boolean unitDay, Boolean unitHalfDay, Boolean unitHour, Boolean paid,
                Boolean proofRequired, BigDecimal annualLimitDays) {
            this(unitDay, unitHalfDay, unitHour, paid, proofRequired, annualLimitDays, null, null, null, null, null);
        }
    }

    /** 근태코드 추가. 코드값은 한 번 정하면 바꿀 수 없다. 휴가 종류는 leave 가 꼭 있어야 한다. */
    public record AttendanceCodeCreateRequest(
            @NotNull(message = "코드값을 입력해 주세요")
            @Pattern(regexp = CodeGroups.CODE_PATTERN,
                    message = "코드값은 영문 대문자로 시작하고 영문 대문자·숫자·밑줄만 30자 이내로 써 주세요")
            String code,
            @NotBlank(message = "코드명을 입력해 주세요")
            @Size(max = 100, message = "코드명은 100자 이내로 써 주세요")
            String name,
            @Size(max = 500, message = "설명은 500자 이내로 써 주세요")
            String description,
            @NotNull(message = "정렬 순서를 입력해 주세요")
            @Min(value = 0, message = "정렬 순서는 0 이상이어야 해요")
            @Max(value = 99999, message = "정렬 순서는 99999 이하여야 해요")
            Integer sortOrder,
            @NotNull(message = "사용 여부를 정해 주세요")
            Boolean active,
            @NotBlank(message = "처리방식을 골라 주세요")
            String processType,
            @Valid LeaveDetailRequest leave,
            /* 근태 구분(처리방식 WORK)의 속성(#373). WORK 이면 꼭 있어야 하고 그 밖에는 없어야 한다. */
            @Valid WorkDetailRequest work) {

        public AttendanceCodeCreateRequest(String code, String name, String description, Integer sortOrder,
                Boolean active, String processType, LeaveDetailRequest leave) {
            this(code, name, description, sortOrder, active, processType, leave, null);
        }
    }

    /** 근태코드 수정. 코드값은 바꾸지 않는다. 기본 코드는 처리방식·유급·한도를 바꿀 수 없다. */
    public record AttendanceCodeUpdateRequest(
            @NotBlank(message = "코드명을 입력해 주세요")
            @Size(max = 100, message = "코드명은 100자 이내로 써 주세요")
            String name,
            @Size(max = 500, message = "설명은 500자 이내로 써 주세요")
            String description,
            @NotNull(message = "정렬 순서를 입력해 주세요")
            @Min(value = 0, message = "정렬 순서는 0 이상이어야 해요")
            @Max(value = 99999, message = "정렬 순서는 99999 이하여야 해요")
            Integer sortOrder,
            @NotNull(message = "사용 여부를 정해 주세요")
            Boolean active,
            @NotBlank(message = "처리방식을 골라 주세요")
            String processType,
            @Valid LeaveDetailRequest leave,
            /* 근태 구분(처리방식 WORK)의 속성(#373). */
            @Valid WorkDetailRequest work) {

        public AttendanceCodeUpdateRequest(String name, String description, Integer sortOrder, Boolean active,
                String processType, LeaveDetailRequest leave) {
            this(name, description, sortOrder, active, processType, leave, null);
        }
    }
}
