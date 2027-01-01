package com.glassehr.form;

import com.glassehr.approval.ApprovalCompletionHandler;
import com.glassehr.approval.ApprovalDtos.RequestTypeView;
import com.glassehr.form.FormDtos.RequestDetail;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import com.glassehr.approval.ApprovalException;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * 사용자 신청서("CUSTOM:" + 양식 키) 결재 결과 처리(docs/common-parts-design.md 4.4). 결재와 같은 트랜잭션에서 돈다.
 * 승인되면 신청서가 가리키는 버전의 연계 설정으로 {@link FormRequestApprovedEvent}를 발행한다.
 * enterCd 는 결재 문서 법인이고, 신청서도 이 법인 안에서만 찾는다.
 */
@Component
public class FormRequestApprovalHandler implements ApprovalCompletionHandler {

    private final FormStore store;
    private final ApplicationEventPublisher events;
    private final FormPayrollLinkService payroll;
    private final Clock clock;

    @Autowired
    public FormRequestApprovalHandler(FormStore store, ApplicationEventPublisher events,
            FormPayrollLinkService payroll) {
        this(store, events, payroll, Clock.system(ZoneId.of("Asia/Seoul")));
    }

    FormRequestApprovalHandler(FormStore store, ApplicationEventPublisher events, FormPayrollLinkService payroll, Clock clock) {
        this.payroll = payroll;
        this.store = store;
        this.events = events;
        this.clock = clock;
    }

    @Override
    public String requestType() {
        return FormDtos.CUSTOM_PREFIX;
    }

    @Override
    public String label() {
        return "신청서";
    }

    @Override
    public boolean prefixType() {
        return true;
    }

    @Override
    public List<RequestTypeView> requestTypes(String enterCd) {
        return store.forms(enterCd).stream()
                .map(f -> new RequestTypeView(FormDtos.CUSTOM_PREFIX + f.formKey(), f.name()))
                .toList();
    }

    @Override
    public RequestDetail requestDetail(String enterCd, long requestRef) {
        FormStore.Request r = store.request(enterCd, requestRef).orElse(null);
        if (r == null) {
            return null;
        }
        return detail(enterCd, r);
    }

    @Override
    public void onApproved(String enterCd, long requestRef) {
        // 제출 당시 버전과 신청자는 불변이다. 재암호화와 같이 고객사를 먼저 잠그고 확인 칸은 잠금 후 읽는다.
        FormStore.Request submitted = store.request(enterCd, requestRef)
                .orElseThrow(() -> new IllegalStateException("신청서가 없어요: " + requestRef));
        FormStore.Version v = version(enterCd, submitted);
        if (FormPayrollLink.ACCOUNT.equals(v.linkType())) {
            payroll.lockAccountChange(enterCd, submitted.empId());
        }
        FormStore.Request r = decide(enterCd, requestRef, "APPROVED", v);
        FormStore.FormDef f = form(enterCd, r);
        events.publishEvent(new FormRequestApprovedEvent(enterCd, r.requestId(), f.formId(), f.formKey(),
                v.versionId(), v.linkType(), r.empId(), FormSchema.valuesFromJson(r.valuesJson())));
    }

    @Override
    public void onRejected(String enterCd, long requestRef) {
        decide(enterCd, requestRef, "REJECTED", null);
    }

    @Override
    public void onWithdrawn(String enterCd, long requestRef) {
        decide(enterCd, requestRef, "WITHDRAWN", null);
    }

    /**
     * 필수 결재자 확인 칸(#294)이 체크되지 않았으면 최종 승인을 막는다(결재와 같은 트랜잭션이라 승인도 되돌려진다).
     */
    private void requireApproverChecks(FormStore.Request r, FormStore.Version version) {
        Map<String, FormDtos.CheckMark> marks = FormDtos.checksFromJson(r.checksJson());
        for (FormSchema.Field f : FormSchema.fieldsFromJson(version.fieldsJson())) {
            FormDtos.CheckMark m = marks.get(f.key());
            if (f.type() == FormSchema.FieldType.APPROVER_CHECK && f.required() && (m == null || !m.checked())) {
                throw new ApprovalException(HttpStatus.BAD_REQUEST,
                        "'" + f.label() + "' 확인 칸을 체크한 뒤 승인해 주세요");
            }
        }
    }

    RequestDetail detail(String enterCd, FormStore.Request r) {
        return RequestDetail.of(form(enterCd, r), version(enterCd, r), r);
    }

    private FormStore.Request decide(String enterCd, long id, String status, FormStore.Version approvalVersion) {
        FormStore.Request r = store.lockRequest(enterCd, id)
                .orElseThrow(() -> new IllegalStateException("신청서가 없어요: " + id));
        if (approvalVersion != null) {
            requireApproverChecks(r, approvalVersion);
        }
        if (store.decide(enterCd, id, status, LocalDateTime.now(clock)) != 1) {
            throw new IllegalStateException("진행 중인 신청서가 아니에요: " + id);
        }
        return r;
    }

    private FormStore.Version version(String enterCd, FormStore.Request r) {
        return store.version(enterCd, r.versionId())
                .orElseThrow(() -> new IllegalStateException("신청서 버전이 없어요: " + r.versionId()));
    }

    private FormStore.FormDef form(String enterCd, FormStore.Request r) {
        return store.form(enterCd, r.formId())
                .orElseThrow(() -> new IllegalStateException("신청서 양식이 없어요: " + r.formId()));
    }
}
