package com.glassehr.document;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 문서 종류와 그 종류에서 쓸 수 있는 치환 필드(common-parts-design 6.2). 양식에는 여기 등록된 필드만 쓴다.
 * 급여명세서·근로계약서처럼 법정 기재 사항이 있는 종류는 그 종류의 구현 이슈에서 조문 원문을 확인해
 * {@link DocTemplateEngine.FieldSpec#required()} 에 넣는다(이 이슈에서 법정 목록을 확정하지 않는다).
 * 주민등록번호는 필드로 두지 않는다(마스킹 값 필드가 필요하면 종류 구현 이슈에서 마스킹 값만 추가).
 */
public enum DocKind {

    /**
     * 재직증명서(설계 6장 '먼저 쓸 곳', 서명 불필요). 필수 필드는 법정 기재 사항이 아니라
     * 문서 식별(누구의·어느 회사의·몇 번 문서인지)을 위한 것이다.
     */
    EMPLOYMENT_CERT("재직증명서", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "employee.deptName", "employee.hireDate",
                    "employee.retireDate", "enter.name", "document.no", "document.issueDate", "document.purpose"),
            Map.of(),
            Set.of("employee.name", "enter.name", "document.no"),
            Set.of()));

    private final String label;
    private final DocTemplateEngine.FieldSpec spec;

    DocKind(String label, DocTemplateEngine.FieldSpec spec) {
        this.label = label;
        this.spec = spec;
    }

    public String label() {
        return label;
    }

    public DocTemplateEngine.FieldSpec spec() {
        return spec;
    }

    /** 이름이 등록된 종류가 아니면 null. */
    public static DocKind parse(String name) {
        for (DocKind k : values()) {
            if (k.name().equals(name)) {
                return k;
            }
        }
        return null;
    }

    public static List<DocKind> all() {
        return List.of(values());
    }
}
