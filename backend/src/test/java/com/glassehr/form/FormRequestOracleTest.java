package com.glassehr.form;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.approval.ApprovalException;
import com.glassehr.form.FormDtos.ChecksRequest;
import org.springframework.http.HttpStatus;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalDtos.DocDetail;
import com.glassehr.approval.ApprovalDtos.DocSummary;
import com.glassehr.approval.ApprovalDtos.TemplateRequest;
import com.glassehr.approval.ApprovalDtos.TemplateStepRequest;
import com.glassehr.approval.ApprovalService;
import com.glassehr.approval.ApprovalTemplateService;
import com.glassehr.approval.ApproverKind;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeService;
import com.glassehr.employee.RequestActor;
import com.glassehr.form.FormDtos.AvailableForm;
import com.glassehr.form.FormDtos.CreateFormRequest;
import com.glassehr.form.FormDtos.CreateVersionRequest;
import com.glassehr.form.FormDtos.FormView;
import com.glassehr.form.FormDtos.RequestDetail;
import com.glassehr.form.FormDtos.SubmitRequest;
import com.glassehr.form.FormSchema.Condition;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.Op;
import com.glassehr.form.FormSchema.Option;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/**
 * 이슈 #218 완료 기준: 관리자가 만든 양식으로 신청 → 결재함 표시 → 결재 완료 흐름(Oracle 실DB, {@code ORACLE_IT=true}).
 * 양식 만들기·버전 게시·결재선(CUSTOM:양식 키) 설정 → 사원 제출(서버 재검증) → 결재자 결재함·상세(제출 당시 칸과 값)
 * → 승인 → 신청서 APPROVED. 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class FormRequestOracleTest {

    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, "127.0.0.1", "C001");

    @Autowired
    private FormService forms;

    @Autowired
    private ApprovalService approvals;

    @Autowired
    private ApprovalTemplateService templates;

    @Autowired
    private EmployeeService employees;

    private long employee(String name) {
        return employees.create("C001", new EmployeeCreateRequest("S01", name, "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, LocalDate.of(1903, 1, 1), null, null, null, "REGULAR", 2400,
                null, null, null, null, "STAFF", null, null), HR).empId();
    }

    private static AuthUser as(long empId) {
        return new AuthUser("T001", "C001", "C001", "it-" + empId, empId, Set.of("EMPLOYEE"), Set.of(), Set.of(),
                "127.0.0.1");
    }

    private static LocalDate today() {
        return LocalDate.now(ZoneId.of("Asia/Seoul"));
    }

    private static JsonNode text(String s) {
        return JsonNodeFactory.instance.textNode(s);
    }

    @Test
    void 관리자가_만든_양식으로_신청하고_결재를_마친다() {
        long requester = employee("예시사원양식가");
        long approver = employee("예시사원양식나");
        long admin = employee("예시사원양식다");
        AuthUser hr = new AuthUser("T001", "C001", "C001", "it-admin", admin, Set.of("HR"), Set.of(), Set.of(),
                "127.0.0.1");

        // 관리자: 양식 만들기 → 칸 게시 → 결재선 연결
        FormView form = forms.create(hr, new CreateFormRequest("IT_CONDOLENCE", "경조사 신청(시험)", null));
        List<Field> fields = List.of(
                new Field("kind", "경조 구분", FieldType.SELECT, true, null, null, null,
                        List.of(new Option("MARRIAGE_SELF", "본인 결혼"), new Option("DEATH_PARENT", "부모 사망")),
                        null, null, null),
                new Field("eventDate", "경조일", FieldType.DATE, true, null, null, null, null, null, null, null),
                new Field("deceased", "고인 성명", FieldType.TEXT, false, null, null, 50, null, null,
                        List.of(new Condition("kind", Op.IN, List.of("DEATH_PARENT"))),
                        List.of(new Condition("kind", Op.IN, List.of("DEATH_PARENT")))),
                new Field("memo", "비고", FieldType.TEXTAREA, false, null, null, null, null, null, null, null));
        forms.createVersion(hr, form.formId(), new CreateVersionRequest(today(), fields, "NONE"));
        templates.create(new TemplateRequest(form.requestType(), today(),
                List.of(new TemplateStepRequest(ApproverKind.EMPLOYEE, Long.toString(approver), false))), hr);

        // 사원: 쓸 수 있는 양식에 보이고, 그 칸으로 제출한다(숨은 칸 값은 서버가 버린다)
        List<AvailableForm> available = forms.available(as(requester));
        assertThat(available).extracting(AvailableForm::formId).contains(form.formId());
        Map<String, JsonNode> values = new LinkedHashMap<>();
        values.put("kind", text("MARRIAGE_SELF"));
        values.put("eventDate", text(today().toString()));
        values.put("deceased", text("보내면 안 되는 값"));
        RequestDetail submitted = forms.submit(as(requester), new SubmitRequest(form.formId(), values));
        assertThat(submitted.status()).isEqualTo("IN_PROGRESS");
        assertThat(submitted.values()).containsOnlyKeys("kind", "eventDate");

        // 결재자: 결재함에 보이고, 상세는 신청서 칸과 값이다
        ApprovalDoc doc = approvals.findByRequest("C001", form.requestType(), submitted.requestId());
        long approvalId = doc.getApprovalId();
        assertThat(approvals.inbox(as(approver))).extracting(DocSummary::approvalId).contains(approvalId);
        DocDetail detail = approvals.get(approvalId, as(approver));
        assertThat(detail.canAct()).isTrue();
        assertThat(detail.summary().requestTypeLabel()).isEqualTo("신청서");
        assertThat(detail.requestDetail()).isInstanceOfSatisfying(RequestDetail.class, d -> {
            assertThat(d.formName()).isEqualTo("경조사 신청(시험)");
            assertThat(d.fields()).extracting(Field::key).containsExactly("kind", "eventDate", "deceased", "memo");
            assertThat(d.values()).containsEntry("kind", "MARRIAGE_SELF");
        });

        // 승인 → 결재 완료, 신청서도 승인
        approvals.approve(approvalId, as(approver), "확인");
        assertThat(forms.get(as(requester), submitted.requestId()).status()).isEqualTo("APPROVED");
        assertThat(approvals.get(approvalId, as(requester)).summary().status()).isEqualTo(ApprovalDoc.Status.APPROVED);
        assertThat(approvals.inbox(as(approver))).extracting(DocSummary::approvalId).doesNotContain(approvalId);
    }

    /**
     * #294: 자녀별 연 2회·연 100만 원 한도. 반려·회수 건은 세지 않고 진행 중·승인 건만 센다.
     * 필수 승인자 확인 칸은 지금 차례 결재자만 체크할 수 있고, 체크하지 않으면 최종 승인이 막힌다.
     */
    @Test
    void 한도는_진행중_승인건만_세고_승인자_확인칸을_체크해야_승인된다() {
        long requester = employee("예시사원한도가");
        long approver = employee("예시사원한도나");
        long admin = employee("예시사원한도다");
        AuthUser hr = new AuthUser("T001", "C001", "C001", "it-admin", admin, Set.of("HR"), Set.of(), Set.of(),
                "127.0.0.1");
        FormView form = forms.create(hr, new CreateFormRequest("IT_SCHOOL", "학자금 신청(시험)", null,
                new FormLimit.Rule(FormLimit.Period.YEAR, 2, 1_000_000L, "amount", "child")));
        List<Field> fields = List.of(
                new Field("child", "자녀 이름", FieldType.TEXT, true, null, null, 50, null, null, null, null),
                new Field("amount", "신청 금액", FieldType.MONEY, true, null, null, null, null, null, null, null),
                new Field("taxFree", "비과세 요건 확인", FieldType.APPROVER_CHECK, true, null, null, null, null, null,
                        null, null));
        forms.createVersion(hr, form.formId(), new CreateVersionRequest(today(), fields, "NONE"));
        templates.create(new TemplateRequest(form.requestType(), today(),
                List.of(new TemplateStepRequest(ApproverKind.EMPLOYEE, Long.toString(approver), false))), hr);

        long rejected = submitSchool(form, requester, "첫째", 300_000);
        approvals.reject(docId(form, rejected), as(approver), "서류 부족");
        long withdrawn = submitSchool(form, requester, "첫째", 300_000);
        approvals.withdraw(docId(form, withdrawn), as(requester));
        long first = submitSchool(form, requester, "첫째", 300_000);
        long second = submitSchool(form, requester, "첫째", 300_000);
        assertThat(forms.get(as(requester), rejected).status()).isEqualTo("REJECTED");
        assertThat(forms.get(as(requester), withdrawn).status()).isEqualTo("WITHDRAWN");

        // 신청 화면: 첫째는 남은 0회·40만 원
        AvailableForm av = forms.available(as(requester)).stream().filter(f -> f.formId() == form.formId())
                .findFirst().orElseThrow();
        assertThat(av.usages()).singleElement().satisfies(u -> {
            assertThat(u.count()).isEqualTo(2);
            assertThat(u.remainingCount()).isZero();
            assertThat(u.remainingAmount()).isEqualTo(400_000L);
        });
        assertThatThrownBy(() -> submitSchool(form, requester, "첫째", 1))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("2회까지");
        // 다른 자녀는 따로: 한도 금액 꼭 맞게 신청
        submitSchool(form, requester, "둘째", 1_000_000);

        // 확인 칸: 신청자는 403, 결재자는 체크 → 기록이 남고 승인된다
        long firstDoc = docId(form, first);
        assertThatThrownBy(() -> forms.check(as(requester), first, new ChecksRequest(Map.of("taxFree", true))))
                .isInstanceOf(ApprovalException.class)
                .satisfies(e -> assertThat(((ApprovalException) e).status()).isEqualTo(HttpStatus.FORBIDDEN));
        RequestDetail checked = forms.check(as(approver), first, new ChecksRequest(Map.of("taxFree", true)));
        assertThat(checked.checks().get("taxFree").empId()).isEqualTo(approver);
        approvals.approve(firstDoc, as(approver), "확인");
        assertThat(forms.get(as(requester), first).status()).isEqualTo("APPROVED");
        assertThat(approvals.get(firstDoc, as(requester)).requestDetail()).isInstanceOfSatisfying(
                RequestDetail.class, d -> assertThat(d.checks().get("taxFree").checked()).isTrue());

        // 체크하지 않은 건은 최종 승인이 막힌다(같은 트랜잭션이라 시험 마지막에 둔다)
        assertThatThrownBy(() -> approvals.approve(docId(form, second), as(approver), "확인"))
                .isInstanceOf(ApprovalException.class).hasMessageContaining("비과세 요건 확인");
    }

    private long submitSchool(FormView form, long empId, String child, long amount) {
        Map<String, JsonNode> values = new LinkedHashMap<>();
        values.put("child", text(child));
        values.put("amount", JsonNodeFactory.instance.numberNode(amount));
        return forms.submit(as(empId), new SubmitRequest(form.formId(), values)).requestId();
    }

    private long docId(FormView form, long requestId) {
        return approvals.findByRequest("C001", form.requestType(), requestId).getApprovalId();
    }
}
