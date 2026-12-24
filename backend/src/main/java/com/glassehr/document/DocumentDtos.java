package com.glassehr.document;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** 문서 양식 API 요청·응답(#221). */
public final class DocumentDtos {

    private DocumentDtos() {
    }

    /** 문서 종류와 쓸 수 있는 필드(양식 편집 화면용). */
    public record KindView(String kind, String label, List<String> fields, Map<String, List<String>> lists,
            List<String> required, List<String> signSlots, List<String> imageFields) {
    }

    public record TemplateCreateRequest(
            @NotBlank(message = "문서 종류를 골라 주세요") String kind,
            @NotBlank(message = "양식 이름을 입력해 주세요") @Size(max = 100, message = "양식 이름은 100자까지예요") String name) {
    }

    public record TemplateUpdateRequest(
            @NotBlank(message = "양식 이름을 입력해 주세요") @Size(max = 100, message = "양식 이름은 100자까지예요") String name,
            Boolean use) {
    }

    public record TemplateView(long templateId, String kind, String kindLabel, String name, boolean use,
            LocalDateTime updatedAt) {
    }

    public record VersionRequest(
            @NotNull(message = "적용시작일을 입력해 주세요") LocalDate effectiveFrom,
            @NotBlank(message = "양식 본문을 입력해 주세요") String bodyHtml) {
    }

    public record VersionView(long versionId, int versionNo, String bodyHtml, LocalDate effectiveFrom,
            String createdBy, LocalDateTime createdAt) {
    }

    public record IssueRequest(
            @NotNull(message = "사원을 골라 주세요") Long empId,
            @Size(max = 200, message = "용도는 200자까지예요") String purpose) {
    }

    /** 사원 셀프 발급 신청(#222). 사원은 세션 계정에서 꺼낸다. 용도는 화면에서 고른 값(직접 입력 포함). */
    public record SelfIssueRequest(
            @NotBlank(message = "발급할 문서를 골라 주세요") String kind,
            @NotBlank(message = "용도를 골라 주세요") @Size(max = 200, message = "용도는 200자까지예요") String purpose) {
    }

    public record IssueView(long issueId, String docNo, long templateId, long versionId, String kind,
            String kindLabel, long empId, String empNo, String empName, String purpose, String sha256,
            String issuedBy, LocalDateTime issuedAt) {
    }

    /** 진위 확인 결과. 일치하면 issue 에 발급 기록. */
    public record VerifyView(boolean valid, String sha256, IssueView issue) {
    }
}
