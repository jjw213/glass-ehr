package com.glassehr.form;

import com.fasterxml.jackson.databind.JsonNode;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.target.TargetRule;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 신청서 양식 빌더 API 요청·응답(#217). */
public final class FormDtos {

    private FormDtos() {
    }

    /** 사용자 신청서 결재 유형 접두사(common-parts-design 4.3). */
    public static final String CUSTOM_PREFIX = "CUSTOM:";

    /** 양식 만들기. target 생략 = 법인 전원. limit 생략 = 한도 없음(#294). */
    public record CreateFormRequest(String formKey, String name, TargetRule target, FormLimit.Rule limit) {

        public CreateFormRequest(String formKey, String name, TargetRule target) {
            this(formKey, name, target, null);
        }
    }

    /** 양식 고치기. 양식 키는 결재선 유형이라 바꾸지 못한다. limit 생략(null) = 한도 없음. */
    public record UpdateFormRequest(String name, TargetRule target, Boolean use, FormLimit.Rule limit) {

        public UpdateFormRequest(String name, TargetRule target, Boolean use) {
            this(name, target, use, null);
        }
    }

    /** 결재자 확인 칸 체크(#294). 칸 키 → 체크 여부. 지금 결재 차례인 결재자만 보낼 수 있다. */
    public record ChecksRequest(Map<String, Boolean> checks) {
    }

    /** 결재자 확인 칸 기록 하나. 마지막으로 바꾼 결재자와 시각이 남는다. */
    public record CheckMark(boolean checked, long empId, String at) {
    }

    /**
     * 새 버전. linkType 생략 = NONE. PAYROLL 이면 payrollLink(급여 연계 설정, #298)가 있어야 한다.
     * 만든 버전은 칸·연계 설정 모두 고치지 않는다(4.5).
     */
    public record CreateVersionRequest(LocalDate effectiveFrom, List<Field> fields, String linkType,
            FormPayrollLink.Rule payrollLink) {

        public CreateVersionRequest(LocalDate effectiveFrom, List<Field> fields, String linkType) {
            this(effectiveFrom, fields, linkType, null);
        }
    }

    public record SubmitRequest(Long formId, Map<String, JsonNode> values) {
        @Override public String toString() { return "SubmitRequest[formId=" + formId + "]"; }
    }

    public record VersionView(long versionId, int versionNo, LocalDate effectiveFrom, List<Field> fields,
            String linkType, String createdBy, LocalDateTime createdAt, FormPayrollLink.Rule payrollLink) {

        static VersionView of(FormStore.Version v) {
            return new VersionView(v.versionId(), v.versionNo(), v.effectiveFrom(),
                    FormSchema.fieldsFromJson(v.fieldsJson()), v.linkType(), v.createdBy(), v.createdAt(),
                    FormPayrollLink.fromJson(v.linkRule()));
        }
    }

    /** 관리 화면 양식. currentVersion = 오늘 쓰는 버전(없으면 null). */
    public record FormView(long formId, String formKey, String requestType, String name, TargetRule target,
            boolean use, VersionView currentVersion, FormLimit.Rule limit) {
    }

    /**
     * 사원이 오늘 쓸 수 있는 양식과 그 버전 칸. limit·usages = 한도와 이번 기간 사용량(진행 중·승인, #294).
     * 기준 칸이 있으면 usages 는 칸 값별로 나오고, 목록에 없는 값은 아직 쓰지 않은 것이다.
     */
    public record AvailableForm(long formId, String name, String requestType, long versionId, int versionNo,
            List<Field> fields, FormLimit.Rule limit, List<FormLimit.Usage> usages) {
    }

    public record RequestSummary(long requestId, long formId, String title, String status,
            LocalDateTime submittedAt, LocalDateTime decidedAt) {

        static RequestSummary of(FormStore.Request r) {
            return new RequestSummary(r.requestId(), r.formId(), r.title(), r.status(), r.submittedAt(),
                    r.decidedAt());
        }
    }

    /** 신청서 상세. 칸 정의는 신청서가 가리키는 버전의 것이다(양식이 바뀌어도 그대로 보임). */
    public record RequestDetail(long requestId, long formId, String formName, long versionId, int versionNo,
            List<Field> fields, Map<String, Object> values, long empId, String title, String status,
            LocalDateTime submittedAt, LocalDateTime decidedAt, Map<String, CheckMark> checks) {

        static RequestDetail of(FormStore.FormDef f, FormStore.Version v, FormStore.Request r) {
            return new RequestDetail(r.requestId(), f.formId(), f.name(), v.versionId(), v.versionNo(),
                    FormSchema.fieldsFromJson(v.fieldsJson()), FormSchema.valuesFromJson(r.valuesJson()), r.empId(),
                    r.title(), r.status(), r.submittedAt(), r.decidedAt(), checksFromJson(r.checksJson()));
        }
    }

    static Map<String, CheckMark> checksFromJson(String json) {
        if (json == null || json.isBlank()) {
            return new java.util.LinkedHashMap<>();
        }
        try {
            return FormSchema.JSON.readValue(json,
                    new com.fasterxml.jackson.core.type.TypeReference<java.util.LinkedHashMap<String, CheckMark>>() { });
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("저장된 확인 칸 기록을 읽지 못했어요", e);
        }
    }
}
