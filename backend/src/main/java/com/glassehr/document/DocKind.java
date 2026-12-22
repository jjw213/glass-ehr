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
     * 인사기록카드(#295). 인사정보 화면에서 개인·일괄로 출력하고, 발급 기록(doc_issue)에 PDF 를 보관하지 않는다
     * (주민등록번호 원문이 든 파일을 DB 에 두지 않으려고 — 출력 기록은 hr_card_print_log).
     * {@code employee.rrn} 은 기본 마스킹 값, 인사·급여 담당자가 원문을 고르면 원문(조회 로그를 남긴 뒤)이다.
     * 사원 사진은 저장 기능이 아직 없어 기본 양식에 빈 사진 칸만 둔다.
     */
    HR_CARD("인사기록카드", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "employee.gender", "employee.birthDate", "employee.rrn",
                    "employee.address", "employee.workEmail", "employee.deptName", "employee.jobGrade",
                    "employee.jobTitle", "employee.employmentType", "employee.hireDate", "employee.retireDate",
                    "enter.name", "document.issueDate", "document.printedBy",
                    "contract.type", "contract.period", "contract.contractDate", "contract.weeklyHours",
                    "contract.workPlace", "contract.jobDuty", "contract.deliveredDate"),
            Map.of("hr.appointments", Set.of("date", "type", "dept", "grade", "title", "reason"),
                    "hr.families", Set.of("relation", "name", "birthDate", "live", "support"),
                    "hr.educations", Set.of("schoolType", "schoolName", "major", "period", "graduate"),
                    "hr.licenses", Set.of("type", "name", "issuer", "acquiredDate", "expiryDate", "licenseNo")),
            Set.of("employee.name", "employee.empNo", "enter.name"),
            Set.of()), false,
            "<h1 style=\"text-align: center; letter-spacing: 8pt;\">인 사 기 록 카 드</h1>"
            + "<table border=\"1\" cellpadding=\"4\">"
            + "<tr><td rowspan=\"6\" style=\"width: 30mm; height: 40mm; text-align: center;\">사진</td>"
            + "<th>성명</th><td>{{employee.name}}</td><th>사원번호</th><td>{{employee.empNo}}</td></tr>"
            + "<tr><th>주민등록번호</th><td>{{employee.rrn}}</td><th>성별</th><td>{{employee.gender}}</td></tr>"
            + "<tr><th>생년월일</th><td>{{employee.birthDate}}</td><th>고용형태</th><td>{{employee.employmentType}}</td></tr>"
            + "<tr><th>소속</th><td>{{employee.deptName}}</td><th>직급 / 직책</th>"
            + "<td>{{employee.jobGrade}} {{employee.jobTitle}}</td></tr>"
            + "<tr><th>입사일</th><td>{{employee.hireDate}}</td><th>퇴직일</th><td>{{employee.retireDate}}</td></tr>"
            + "<tr><th>회사 이메일</th><td colspan=\"3\">{{employee.workEmail}}</td></tr>"
            + "<tr><th>주소</th><td colspan=\"4\">{{employee.address}}</td></tr>"
            + "</table>"
            + "<h3>발령 이력</h3>"
            + "<table border=\"1\" cellpadding=\"4\"><tr><th>발령일</th><th>구분</th><th>소속</th><th>직급</th><th>직책</th>"
            + "<th>사유</th></tr>"
            + "{{#each hr.appointments}}<tr><td>{{item.date}}</td><td>{{item.type}}</td><td>{{item.dept}}</td>"
            + "<td>{{item.grade}}</td><td>{{item.title}}</td><td>{{item.reason}}</td></tr>{{/each}}</table>"
            + "<h3>가족</h3>"
            + "<table border=\"1\" cellpadding=\"4\"><tr><th>관계</th><th>성명</th><th>생년월일</th><th>동거</th><th>부양</th></tr>"
            + "{{#each hr.families}}<tr><td>{{item.relation}}</td><td>{{item.name}}</td><td>{{item.birthDate}}</td>"
            + "<td>{{item.live}}</td><td>{{item.support}}</td></tr>{{/each}}</table>"
            + "<h3>학력</h3>"
            + "<table border=\"1\" cellpadding=\"4\"><tr><th>구분</th><th>학교</th><th>전공</th><th>기간</th><th>졸업</th></tr>"
            + "{{#each hr.educations}}<tr><td>{{item.schoolType}}</td><td>{{item.schoolName}}</td><td>{{item.major}}</td>"
            + "<td>{{item.period}}</td><td>{{item.graduate}}</td></tr>{{/each}}</table>"
            + "<h3>자격</h3>"
            + "<table border=\"1\" cellpadding=\"4\"><tr><th>종류</th><th>자격명</th><th>발급기관</th><th>취득일</th>"
            + "<th>만료일</th><th>자격번호</th></tr>"
            + "{{#each hr.licenses}}<tr><td>{{item.type}}</td><td>{{item.name}}</td><td>{{item.issuer}}</td>"
            + "<td>{{item.acquiredDate}}</td><td>{{item.expiryDate}}</td><td>{{item.licenseNo}}</td></tr>{{/each}}</table>"
            + "<h3>근로계약 요약</h3>"
            + "<table border=\"1\" cellpadding=\"4\">"
            + "<tr><th>고용형태</th><td>{{contract.type}}</td><th>계약 기간</th><td>{{contract.period}}</td></tr>"
            + "<tr><th>근무 장소</th><td>{{contract.workPlace}}</td><th>업무</th><td>{{contract.jobDuty}}</td></tr>"
            + "<tr><th>주 소정근로시간</th><td>{{contract.weeklyHours}}</td><th>계약서 교부일</th>"
            + "<td>{{contract.deliveredDate}}</td></tr>"
            + "</table>"
            + "<p style=\"font-size: 8pt;\">{{enter.name}} · 출력일 {{document.issueDate}} · 출력자 {{document.printedBy}}</p>");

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
