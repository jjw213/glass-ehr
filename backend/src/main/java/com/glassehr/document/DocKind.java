package com.glassehr.document;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 문서 종류와 그 종류에서 쓸 수 있는 치환 필드(common-parts-design 6.2). 양식에는 여기 등록된 필드만 쓴다.
 * 급여명세서·근로계약서처럼 법정 기재 사항이 있는 종류는 그 종류의 구현 이슈에서 조문 원문을 확인해
 * {@link DocTemplateEngine.FieldSpec#required()} 에 넣는다(이 이슈에서 법정 목록을 확정하지 않는다).
 * 주민등록번호는 필드로 두지 않는다(마스킹 값 필드가 필요하면 종류 구현 이슈에서 마스킹 값만 추가).
 * <p>
 * 법인에 그 종류의 양식이 없을 때 쓰는 기본 양식 본문({@link #defaultBody()})도 여기 둔다. 처음 발급할 때
 * 법인 양식('기본 ...')으로 복사되고, 그다음부터는 고객사가 양식 화면에서 새 버전으로 고친다(#222).
 */
public enum DocKind {

    /**
     * 재직증명서(설계 6장 '먼저 쓸 곳', 서명 불필요). 필수 필드는 법정 기재 사항이 아니라
     * 문서 식별(누구의·어느 회사의·몇 번 문서인지)을 위한 것이다. 사원 셀프 발급 대상(#222).
     */
    EMPLOYMENT_CERT("재직증명서", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "employee.deptName", "employee.position", "employee.hireDate",
                    "employee.retireDate", "enter.name", "document.no", "document.issueDate", "document.purpose"),
            Map.of(),
            Set.of("employee.name", "enter.name", "document.no"),
            Set.of()), true,
            "<h1 style=\"text-align: center; letter-spacing: 8pt;\">재 직 증 명 서</h1>"
            + "<table border=\"1\" cellpadding=\"6\">"
            + "<tr><th>성명</th><td>{{employee.name}}</td></tr>"
            + "<tr><th>사원번호</th><td>{{employee.empNo}}</td></tr>"
            + "{{#if employee.deptName}}<tr><th>소속</th><td>{{employee.deptName}}</td></tr>{{/if}}"
            + "{{#if employee.position}}<tr><th>직위</th><td>{{employee.position}}</td></tr>{{/if}}"
            + "<tr><th>입사일</th><td>{{employee.hireDate}}</td></tr>"
            + "{{#if document.purpose}}<tr><th>용도</th><td>{{document.purpose}}</td></tr>{{/if}}"
            + "</table>"
            + "<p>위 사람은 현재 당사에 재직하고 있음을 증명합니다.</p>"
            + "<p style=\"text-align: center;\">{{document.issueDate}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}}</p>"),

    /** 경력증명서(#222). 재직자·퇴직자 모두 발급할 수 있다. 사원 셀프 발급 대상. */
    CAREER_CERT("경력증명서", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "employee.deptName", "employee.position", "employee.jobType",
                    "employee.hireDate", "employee.retireDate", "enter.name", "document.no", "document.issueDate",
                    "document.purpose"),
            Map.of(),
            Set.of("employee.name", "employee.hireDate", "enter.name", "document.no"),
            Set.of()), true,
            "<h1 style=\"text-align: center; letter-spacing: 8pt;\">경 력 증 명 서</h1>"
            + "<table border=\"1\" cellpadding=\"6\">"
            + "<tr><th>성명</th><td>{{employee.name}}</td></tr>"
            + "<tr><th>사원번호</th><td>{{employee.empNo}}</td></tr>"
            + "<tr><th>근무 기간</th><td>{{employee.hireDate}} ~ {{employee.retireDate}}</td></tr>"
            + "{{#if employee.deptName}}<tr><th>소속</th><td>{{employee.deptName}}</td></tr>{{/if}}"
            + "{{#if employee.position}}<tr><th>직위</th><td>{{employee.position}}</td></tr>{{/if}}"
            + "{{#if employee.jobType}}<tr><th>담당 업무</th><td>{{employee.jobType}}</td></tr>{{/if}}"
            + "{{#if document.purpose}}<tr><th>용도</th><td>{{document.purpose}}</td></tr>{{/if}}"
            + "</table>"
            + "<p>위와 같이 경력을 증명합니다.</p>"
            + "<p style=\"text-align: center;\">{{document.issueDate}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}}</p>"),

    /**
     * 사용증명서(근로기준법 제39조, 퇴직 처리 화면에서 인사 담당자가 발급). 근로기준법 제39조 제2항: 근로자가 요구한
     * 사항만 적는다 — 기재 항목은 요구한 것만 담긴 반복 표 {@code cert.rows}(항목 이름·값)로 넘기고, 양식에서 이 표를
     * 빼지 못하게 필수로 둔다. 셀프 발급 대상이 아니다(퇴직자는 로그인할 수 없다).
     */
    USE_CERT("사용증명서", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "enter.name", "document.no", "document.issueDate",
                    "document.purpose", "cert.requestedOn"),
            Map.of("cert.rows", Set.of("label", "value")),
            Set.of("employee.name", "enter.name", "document.no", "cert.rows"),
            Set.of()), false,
            "<h1 style=\"text-align: center; letter-spacing: 8pt;\">사 용 증 명 서</h1>"
            + "<table border=\"1\" cellpadding=\"6\">"
            + "<tr><th>성명</th><td>{{employee.name}}</td></tr>"
            + "{{#each cert.rows}}<tr><th>{{item.label}}</th><td>{{item.value}}</td></tr>{{/each}}"
            + "{{#if document.purpose}}<tr><th>용도</th><td>{{document.purpose}}</td></tr>{{/if}}"
            + "</table>"
            + "<p>위 사실을 증명합니다.</p>"
            + "<p style=\"text-align: center;\">{{document.issueDate}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}} · 청구일 {{cert.requestedOn}}</p>"),

    /**
     * 근로계약서(#296, 전자 교부). 근로계약 화면의 전자 교부({@code ContractEDeliveryService})만 발급한다(셀프·일반 발급 아님).
     * 기본 양식 항목은 고용노동부 표준근로계약서 항목 순서를 따른다. 필수 필드는 서면 명시 사항이라 양식에서 뺄 수 없다:
     * 근로기준법 제17조 제1항 제1호 임금·제2호 소정근로시간·제3호 휴일·제4호 연차 유급휴가, 제2항 임금의 구성항목·
     * 계산방법·지급방법, 시행령 제8조 제1호 취업의 장소와 종사하여야 할 업무, 기간제법 제17조 제1호 근로계약기간·
     * 제2호 근로시간·휴게·제6호 근로일 및 근로일별 근로시간(같은 양식을 모든 고용형태가 쓰므로 함께 필수).
     * 값이 비어 있으면 '-' 로 채운다(누락 경고는 계약 등록 때 {@code ContractTermsChecker}).
     */
    LABOR_CONTRACT("근로계약서", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "enter.name", "document.no", "document.issueDate",
                    "contract.type", "contract.date", "contract.period", "contract.workPlace", "contract.jobDuty",
                    "contract.workHours", "contract.weeklyHours", "contract.workDays", "contract.holiday",
                    "contract.wage", "contract.wageComponents", "contract.wageCalcMethod", "contract.wagePaymentMethod",
                    "contract.leave", "contract.otherTerms"),
            Map.of(),
            Set.of("employee.name", "enter.name", "document.no", "contract.period", "contract.workPlace",
                    "contract.jobDuty", "contract.workHours", "contract.weeklyHours", "contract.workDays",
                    "contract.holiday", "contract.wage", "contract.wageComponents", "contract.wageCalcMethod",
                    "contract.wagePaymentMethod", "contract.leave"),
            Set.of()), false,
            "<h1 style=\"text-align: center; letter-spacing: 8pt;\">근 로 계 약 서</h1>"
            + "<p>{{enter.name}}(이하 \"사업주\")와 {{employee.name}}(이하 \"근로자\")은 다음과 같이 근로계약을 체결한다.</p>"
            + "<table border=\"1\" cellpadding=\"6\">"
            + "<tr><th>근로계약기간</th><td>{{contract.period}}</td></tr>"
            + "<tr><th>근무 장소</th><td>{{contract.workPlace}}</td></tr>"
            + "<tr><th>업무의 내용</th><td>{{contract.jobDuty}}</td></tr>"
            + "<tr><th>소정근로시간(휴게)</th><td>{{contract.workHours}}</td></tr>"
            + "<tr><th>1주 소정근로시간</th><td>{{contract.weeklyHours}}</td></tr>"
            + "<tr><th>근무일</th><td>{{contract.workDays}}</td></tr>"
            + "<tr><th>휴일</th><td>{{contract.holiday}}</td></tr>"
            + "<tr><th>임금</th><td>{{contract.wage}}</td></tr>"
            + "<tr><th>임금 구성항목</th><td>{{contract.wageComponents}}</td></tr>"
            + "<tr><th>임금 계산방법</th><td>{{contract.wageCalcMethod}}</td></tr>"
            + "<tr><th>임금 지급방법</th><td>{{contract.wagePaymentMethod}}</td></tr>"
            + "<tr><th>연차유급휴가</th><td>{{contract.leave}}</td></tr>"
            + "{{#if contract.otherTerms}}<tr><th>기타</th><td>{{contract.otherTerms}}</td></tr>{{/if}}"
            + "</table>"
            + "<p>사업주는 근로계약을 체결함과 동시에 본 계약서를 사본하여 근로자의 교부요구와 관계없이 근로자에게 교부한다"
            + "(근로기준법 제17조 이행).</p>"
            + "<p style=\"text-align: center;\">계약 체결일 {{contract.date}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"text-align: center;\">근로자 {{employee.name}} ({{employee.empNo}})</p>"
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}} · 교부일 {{document.issueDate}}</p>");

    private final String label;
    private final DocTemplateEngine.FieldSpec spec;
    private final boolean selfIssue;
    private final String defaultBody;

    DocKind(String label, DocTemplateEngine.FieldSpec spec, boolean selfIssue, String defaultBody) {
        this.label = label;
        this.spec = spec;
        this.selfIssue = selfIssue;
        this.defaultBody = defaultBody;
    }

    public String label() {
        return label;
    }

    public DocTemplateEngine.FieldSpec spec() {
        return spec;
    }

    /** 사원이 직접 신청해 자동 발급받을 수 있는 종류인지(#222). */
    public boolean selfIssue() {
        return selfIssue;
    }

    /** 법인에 양식이 없을 때 복사해 쓰는 기본 양식 본문. */
    public String defaultBody() {
        return defaultBody;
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
