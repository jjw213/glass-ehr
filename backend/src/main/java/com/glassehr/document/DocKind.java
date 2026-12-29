package com.glassehr.document;

import static com.glassehr.document.DocKind.Parts.COMPANY_IMAGES;
import static com.glassehr.document.DocKind.Parts.ISSUER_WITH_SEAL;
import static com.glassehr.document.DocKind.Parts.LOGO_HEAD;

import com.glassehr.tenant.EnterSettingKey;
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
            Set.of(), COMPANY_IMAGES), true, EnterSettingKey.DOC_LOGO_EMPLOYMENT_CERT,
            EnterSettingKey.DOC_SEAL_EMPLOYMENT_CERT,
            LOGO_HEAD + "<h1 style=\"text-align: center; letter-spacing: 8pt;\">재 직 증 명 서</h1>"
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
            + ISSUER_WITH_SEAL
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}}</p>"),

    /** 경력증명서(#222). 재직자·퇴직자 모두 발급할 수 있다. 사원 셀프 발급 대상. */
    CAREER_CERT("경력증명서", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "employee.deptName", "employee.position", "employee.jobType",
                    "employee.hireDate", "employee.retireDate", "enter.name", "document.no", "document.issueDate",
                    "document.purpose"),
            Map.of(),
            Set.of("employee.name", "employee.hireDate", "enter.name", "document.no"),
            Set.of(), COMPANY_IMAGES), true, EnterSettingKey.DOC_LOGO_CAREER_CERT, EnterSettingKey.DOC_SEAL_CAREER_CERT,
            LOGO_HEAD + "<h1 style=\"text-align: center; letter-spacing: 8pt;\">경 력 증 명 서</h1>"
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
            + ISSUER_WITH_SEAL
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
            Set.of(), COMPANY_IMAGES), false, EnterSettingKey.DOC_LOGO_USE_CERT, EnterSettingKey.DOC_SEAL_USE_CERT,
            LOGO_HEAD + "<h1 style=\"text-align: center; letter-spacing: 8pt;\">사 용 증 명 서</h1>"
            + "<table border=\"1\" cellpadding=\"6\">"
            + "<tr><th>성명</th><td>{{employee.name}}</td></tr>"
            + "{{#each cert.rows}}<tr><th>{{item.label}}</th><td>{{item.value}}</td></tr>{{/each}}"
            + "{{#if document.purpose}}<tr><th>용도</th><td>{{document.purpose}}</td></tr>{{/if}}"
            + "</table>"
            + "<p>위 사실을 증명합니다.</p>"
            + "<p style=\"text-align: center;\">{{document.issueDate}}</p>"
            + ISSUER_WITH_SEAL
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
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}} · 발급일 {{document.issueDate}}</p>"),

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
            Set.of(), COMPANY_IMAGES), false, EnterSettingKey.DOC_LOGO_HR_CARD, EnterSettingKey.DOC_SEAL_HR_CARD,
            LOGO_HEAD + "<h1 style=\"text-align: center; letter-spacing: 8pt;\">인 사 기 록 카 드</h1>"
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
            + "<p style=\"font-size: 8pt;\">{{enter.name}} {{company.seal}} · 출력일 {{document.issueDate}}"
            + " · 출력자 {{document.printedBy}}</p>"),

    /**
     * 연차 유급휴가 사용 촉진 1차 촉구 통지문(#303). 연차 사용 촉진 통지를 보낼 때만 발급·보관한다(일반 발급 아님).
     * 근로기준법 제61조 제1항 제1호·제2항 제1호: 미사용 휴가 일수를 알려 주고 사용 시기를 정하여 통보하도록 서면 촉구 —
     * 미사용 일수·사용기간 끝·회신 기한(일수는 legal_rate 값)은 양식에서 뺄 수 없다.
     */
    LEAVE_PROMO_FIRST("연차 사용 촉진 1차 통지문", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "enter.name", "document.no", "document.issueDate",
                    "promo.useEndDate", "promo.unusedDays", "promo.replyDays", "promo.secondDeadline",
                    "promo.noticeFrom", "promo.noticeTo"),
            Map.of(),
            Set.of("employee.name", "enter.name", "document.no", "promo.useEndDate", "promo.unusedDays",
                    "promo.replyDays"),
            Set.of()), false,
            "<h1 style=\"text-align: center;\">연차 유급휴가 사용 촉진 통지(1차)</h1>"
            + "<p>{{employee.name}} ({{employee.empNo}}) 님</p>"
            + "<p>사용기간이 {{promo.useEndDate}}에 끝나는 연차 유급휴가 중 사용하지 않은 일수는 {{promo.unusedDays}}일입니다.</p>"
            + "<p>근로기준법 제61조에 따라 이 통지를 받은 날의 다음 날부터 {{promo.replyDays}}일 이내에 사용하지 않은 휴가의"
            + " 사용 시기를 정하여 회사에 알려 주시기 바랍니다.</p>"
            + "{{#if promo.secondDeadline}}<p>기한까지 알려 주지 않으면 회사가 {{promo.secondDeadline}}까지 사용 시기를 정하여"
            + " 서면으로 알려 드립니다.</p>{{/if}}"
            + "<p style=\"text-align: center;\">{{document.issueDate}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}}</p>"),

    /**
     * 연차 유급휴가 사용 시기 지정 통보(2차) 통지문(#303). 근로기준법 제61조 제1항 제2호·제2항 제2호: 사용자가 사용 시기를
     * 정하여 서면 통보 — 지정한 사용 시기와 미사용 일수는 양식에서 뺄 수 없다.
     */
    LEAVE_PROMO_SECOND("연차 사용 촉진 2차 통지문", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "enter.name", "document.no", "document.issueDate",
                    "promo.useEndDate", "promo.unusedDays", "promo.useDates"),
            Map.of(),
            Set.of("employee.name", "enter.name", "document.no", "promo.useEndDate", "promo.unusedDays",
                    "promo.useDates"),
            Set.of()), false,
            "<h1 style=\"text-align: center;\">연차 유급휴가 사용 시기 지정 통보(2차)</h1>"
            + "<p>{{employee.name}} ({{employee.empNo}}) 님</p>"
            + "<p>1차 촉구에 대해 사용 시기를 알려 주지 않아 근로기준법 제61조에 따라 사용기간이 {{promo.useEndDate}}에 끝나는"
            + " 미사용 연차 {{promo.unusedDays}}일의 사용 시기를 다음과 같이 정하여 알려 드립니다.</p>"
            + "<p style=\"font-weight: bold;\">{{promo.useDates}}</p>"
            + "<p style=\"text-align: center;\">{{document.issueDate}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"font-size: 8pt;\">문서번호 {{document.no}}</p>"),

    /**
     * 임금명세서(#421). 급여 차수를 공개하면 직원이 급여명세서 화면에서 내려받는다(일반·셀프 발급 아님, 발급 기록 없음 —
     * 내용은 급여대장 확정본 그대로라 같은 확정본이면 언제 만들어도 같다). 근로기준법 제48조 제2항·시행령 제27조의2의
     * 기재사항(제1호~제6호, 승인 자료 #499)을 양식에서 뺄 수 없게 필수로 둔다: 근로자를 특정하는 정보
     * (성명·사번), 임금지급일, 임금 총액, 항목별 금액과 계산방법(slip.pays), 공제 내역(slip.deducts·공제 합계), 실지급액.
     * 연장·야간·휴일 시간 수는 항목 계산식에도 포함한다(PayCalcEngine).
     * 금액 값은 부르는 쪽이 '1,234원' 형식 문자열로 넘긴다.
     */
    PAYSLIP("임금명세서", new DocTemplateEngine.FieldSpec(
            Set.of("employee.name", "employee.empNo", "employee.birthDate", "employee.deptName", "enter.name",
                    "document.issueDate", "slip.title", "slip.payMonth", "slip.payDate", "slip.gross",
                    "slip.deductionTotal", "slip.net", "slip.workDays", "slip.workHours", "slip.overtimeHours",
                    "slip.nightHours", "slip.holidayHours"),
            Map.of("slip.pays", Set.of("name", "amount", "basis"),
                    "slip.deducts", Set.of("name", "amount")),
            Set.of("employee.name", "employee.empNo", "enter.name", "slip.payDate", "slip.gross", "slip.pays",
                    "slip.pays.item.name", "slip.pays.item.amount", "slip.pays.item.basis",
                    "slip.deducts", "slip.deducts.item.name", "slip.deducts.item.amount", "slip.deductionTotal", "slip.net"),
            Set.of()), false,
            "<h1 style=\"text-align: center; letter-spacing: 6pt;\">임 금 명 세 서</h1>"
            + "<p style=\"text-align: center;\">{{slip.title}}</p>"
            + "<table border=\"1\" cellpadding=\"5\">"
            + "<tr><th>성명</th><td>{{employee.name}}</td><th>사원번호</th><td>{{employee.empNo}}</td></tr>"
            + "<tr><th>생년월일</th><td>{{employee.birthDate}}</td><th>소속</th><td>{{employee.deptName}}</td></tr>"
            + "<tr><th>지급월</th><td>{{slip.payMonth}}</td><th>지급일</th><td>{{slip.payDate}}</td></tr>"
            + "</table>"
            + "{{#if slip.workDays}}<h3>근로일수·시간</h3><table border=\"1\" cellpadding=\"5\">"
            + "<tr><th>근로일수</th><th>근로시간</th><th>연장</th><th>야간</th><th>휴일</th></tr>"
            + "<tr><td>{{slip.workDays}}</td><td>{{slip.workHours}}</td><td>{{slip.overtimeHours}}</td>"
            + "<td>{{slip.nightHours}}</td><td>{{slip.holidayHours}}</td></tr></table>{{/if}}"
            + "<h3>지급 내역</h3>"
            + "<table border=\"1\" cellpadding=\"5\"><tr><th>항목</th><th>금액</th><th>계산방법</th></tr>"
            + "{{#each slip.pays}}<tr><td>{{item.name}}</td><td style=\"text-align: right;\">{{item.amount}}</td>"
            + "<td>{{item.basis}}</td></tr>{{/each}}"
            + "<tr><th>지급 총액</th><td style=\"text-align: right;\">{{slip.gross}}</td><td></td></tr></table>"
            + "<h3>공제 내역</h3>"
            + "<table border=\"1\" cellpadding=\"5\"><tr><th>항목</th><th>금액</th></tr>"
            + "{{#each slip.deducts}}<tr><td>{{item.name}}</td><td style=\"text-align: right;\">{{item.amount}}</td></tr>"
            + "{{/each}}"
            + "<tr><th>공제 합계</th><td style=\"text-align: right;\">{{slip.deductionTotal}}</td></tr></table>"
            + "<p style=\"font-size: 13pt; font-weight: bold;\">실지급액 {{slip.net}}</p>"
            + "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}}</p>"
            + "<p style=\"font-size: 8pt;\">출력일 {{document.issueDate}}</p>");

    /** 기본 양식 조각(#371). enum 상수 인자에서 쓰려고 따로 둔다(같은 enum 의 static 필드는 상수보다 늦게 초기화된다). */
    static final class Parts {
        /** 법인 이미지 칸(로고·직인)을 쓰는 종류의 이미지 칸. */
        static final Set<String> COMPANY_IMAGES = Set.of("logo", "seal");
        /** 머리의 로고 자리. 로고가 없어도 같은 높이를 차지해 제목 위치가 바뀌지 않는다. */
        static final String LOGO_HEAD = "<div class=\"doc-head\">{{company.logo}}</div>";
        /** 발급자(법인명) 옆 직인 자리. */
        static final String ISSUER_WITH_SEAL =
                "<p style=\"text-align: center; font-weight: bold;\">{{enter.name}} {{company.seal}}</p>";

        private Parts() {
        }
    }

    private final String label;
    private final DocTemplateEngine.FieldSpec spec;
    private final boolean selfIssue;
    private final EnterSettingKey logoSetting;
    private final EnterSettingKey sealSetting;
    private final String defaultBody;

    DocKind(String label, DocTemplateEngine.FieldSpec spec, boolean selfIssue, String defaultBody) {
        this(label, spec, selfIssue, null, null, defaultBody);
    }

    DocKind(String label, DocTemplateEngine.FieldSpec spec, boolean selfIssue, EnterSettingKey logoSetting,
            EnterSettingKey sealSetting, String defaultBody) {
        this.label = label;
        this.spec = spec;
        this.selfIssue = selfIssue;
        this.logoSetting = logoSetting;
        this.sealSetting = sealSetting;
        this.defaultBody = defaultBody;
    }

    /** 이 종류의 로고 표시 법인 설정(1 = 표시). 이미지 칸이 없는 종류는 null. */
    public EnterSettingKey logoSetting() {
        return logoSetting;
    }

    /** 이 종류의 직인 표시 법인 설정(1 = 표시). 이미지 칸이 없는 종류는 null. */
    public EnterSettingKey sealSetting() {
        return sealSetting;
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

    /**
     * 이미지 칸을 넣기 전(#371 이전) 기본 양식 본문. 이미지 칸이 없는 종류는 null. 지금 기본 본문에서 로고 자리와
     * 직인 자리만 뺀 것과 같다. 이 본문을 그대로 쓰는 법인 양식에는 새 기본 양식 버전을 준다({@code DocumentService}).
     */
    public String legacyDefaultBody() {
        if (logoSetting == null) {
            return null;
        }
        return defaultBody.replace(LOGO_HEAD, "").replace(" {{company.seal}}", "");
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
