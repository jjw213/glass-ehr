package com.glassehr.payroll;

import com.glassehr.approval.ApprovalException;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.form.FormPayrollLink;
import com.glassehr.form.FormPayrollLink.Rule;
import com.glassehr.form.FormPayrollLinkService;
import com.glassehr.form.FormRequestApprovedEvent;
import com.glassehr.form.FormSchema;
import com.glassehr.form.FormStore;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.InvalidException;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.TenantModuleResolver;
import com.glassehr.tenant.TenantModules;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 신청서 양식 급여 연계(#298, docs/common-parts-design.md 4.4). 연계 종류 PAYROLL 버전의 신청서가 최종 승인되면
 * 결재와 같은 트랜잭션에서 급여 입력 원장에 지급 한 줄(출처 REQUEST, 출처 ID {@code FORM:<신청서 ID>})을 쌓는다.
 * 과세 처리는 급여항목 관리(pay_item)의 과세 구분을 따른다. 법인은 이벤트(결재 문서 법인)·세션에서만 꺼낸다.
 * <ul>
 *   <li>반영 월이 이미 마감됐으면 다음 열린 급여 월로 넘긴다.</li>
 *   <li>승인 후 취소: 원장 줄의 귀속월이 열려 있으면 그 줄을 취소하고, 마감됐으면 다음 열린 급여 월에
 *       반대 금액 정산 줄({@code FORM:<신청서 ID>:CANCEL})을 넣는다.</li>
 * </ul>
 */
@Service
public class PayrollFormLink implements FormPayrollLinkService {

    private static final String DEDUCT_UNSUPPORTED = "급여 계산에서 공제 연계를 아직 지원하지 않아요";
    static final String REF_PREFIX = PayrollInputSource.FORM_REF_PREFIX;
    static final String CANCEL_SUFFIX = ":CANCEL";
    static final String ACTOR = "form-link";
    static final int REASON_MAX = 300;
    /** 반영 월이 마감됐을 때 다음 열린 달을 찾는 최대 개월 수. */
    static final int OPEN_MONTH_SEARCH = 24;

    private final FormStore store;
    private final PayItemStore payItemStore;
    private final PayItemService payItems;
    private final PayrollInputWriter writer;
    private final PayrollInputStore inputs;
    private final WorkPeriodGuard periods;
    private final PayRunStore runs;
    private final EnterCompanyGate companies;
    private final TenantModuleResolver modules;
    private final EmployeeRepository employees;
    private final Clock clock;
    private final FormAccountChange accounts;
    private final FormWithholdingChange withholdings;

    @Autowired
    public PayrollFormLink(FormStore store, PayItemStore payItemStore, PayItemService payItems,
            PayrollInputWriter writer, PayrollInputStore inputs, WorkPeriodGuard periods, PayRunStore runs,
            EnterCompanyGate companies, TenantModuleResolver modules, EmployeeRepository employees, FormAccountChange accounts,
            FormWithholdingChange withholdings) {
        this(store, payItemStore, payItems, writer, inputs, periods, runs, companies, modules, employees,
                Clock.system(ZoneId.of("Asia/Seoul")), accounts, withholdings);
    }

    public PayrollFormLink(FormStore store, PayItemStore payItemStore, PayItemService payItems,
            PayrollInputWriter writer, PayrollInputStore inputs, WorkPeriodGuard periods, PayRunStore runs,
            EnterCompanyGate companies, TenantModuleResolver modules, EmployeeRepository employees, Clock clock, FormAccountChange accounts,
            FormWithholdingChange withholdings) {
        this.accounts = accounts;
        this.withholdings = withholdings;
        this.store = store;
        this.payItemStore = payItemStore;
        this.payItems = payItems;
        this.writer = writer;
        this.inputs = inputs;
        this.periods = periods;
        this.runs = runs;
        this.companies = companies;
        this.modules = modules;
        this.employees = employees;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 양식 설정

    /**
     * 새 버전의 연계 설정 검증. 항목이 급여항목 관리에 있고(적용시작일 이후 쓰는 버전), 지급/공제 구분이 같아야 한다.
     * 비과세 항목으로 가는 양식은 필수 결재자 확인 칸(#294)이 없으면 저장하지 않는다(승인자가 비과세 요건을 확인하게).
     */
    public void check(String enterCd, Rule rule, List<Field> fields, LocalDate effectiveFrom) {
        requirePayrollEnabled(enterCd);
        FormPayrollLink.validate(rule, fields);
        if (rule.direction() == FormPayrollLink.Direction.DEDUCT) {
            throw new InvalidException(DEDUCT_UNSUPPORTED);
        }
        List<PayItemStore.Row> all = payItemStore.list(enterCd);
        for (String code : FormPayrollLink.itemCodes(rule)) {
            List<PayItemStore.Row> rows = all.stream().filter(r -> r.itemCode().equals(code))
                    .filter(r -> r.effectiveTo() == null || !r.effectiveTo().isBefore(effectiveFrom)).toList();
            if (rows.isEmpty()) {
                throw new InvalidException("급여항목 관리에 " + effectiveFrom + " 이후 쓰는 항목이 없어요: " + code);
            }
            if (rows.stream().anyMatch(r -> !r.itemKind().equals(rule.direction().name()))) {
                throw new InvalidException("급여항목 " + code + "의 지급/공제 구분이 연계 설정("
                        + (rule.direction() == FormPayrollLink.Direction.PAY ? "지급" : "공제") + ")과 달라요");
            }
            if (rows.stream().anyMatch(r -> !r.usesLedgerAmount())) {
                throw new InvalidException("급여항목 " + code + "의 계산 방식은 원장 금액(INPUT)이어야 해요");
            }
            if (rows.stream().anyMatch(r -> "NONTAX".equals(r.taxType()))
                    && !FormPayrollLink.hasRequiredApproverCheck(fields)) {
                throw new InvalidException("비과세 급여항목(" + code + ")으로 가는 양식은 승인자가 비과세 요건을 확인하도록"
                        + " 필수 결재자 확인 칸을 넣어 주세요");
            }
        }
    }

    /** 양식 빌더용 급여항목: 오늘 적용되는 사용 중 버전. */
    @Transactional(readOnly = true)
    public List<PayItemOption> payItems(AuthUser user) {
        requirePayrollEnabled(user.enterCd());
        LocalDate today = LocalDate.now(clock);
        return payItemStore.list(user.enterCd()).stream().filter(r -> r.use() && r.covers(today) && r.usesLedgerAmount())
                .filter(r -> "PAY".equals(r.itemKind()))
                .map(r -> new PayItemOption(r.itemCode(), r.itemName(), r.itemKind(), r.taxType())).toList();
    }

    // ---------------------------------------------------------------- 승인 시 원장 생성

    /** 최종 승인(결재와 같은 트랜잭션). 실패하면 예외로 승인도 되돌린다. */
    @EventListener
    public void onApproved(FormRequestApprovedEvent ev) {
        if (FormPayrollLink.ACCOUNT.equals(ev.linkType())) {
            requirePayrollEnabled(ev.enterCd());
            accounts.apply(ev);
            return;
        }
        if (FormPayrollLink.WITHHOLDING.equals(ev.linkType())) {
            requirePayrollEnabled(ev.enterCd());
            withholdings.apply(ev);
            return;
        }
        if (!FormPayrollLink.LINK_TYPE.equals(ev.linkType())) {
            return;
        }
        FormStore.Version v = store.version(ev.enterCd(), ev.versionId())
                .orElseThrow(() -> new IllegalStateException("신청서 버전이 없어요: " + ev.versionId()));
        Rule rule = FormPayrollLink.fromJson(v.linkRule());
        if (rule.direction() == FormPayrollLink.Direction.DEDUCT) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, DEDUCT_UNSUPPORTED);
        }
        List<Field> fields = FormSchema.fieldsFromJson(v.fieldsJson());
        Map<String, Object> values = ev.values();
        String code;
        long amount;
        YearMonth month;
        try {
            code = FormPayrollLink.item(rule, values);
            amount = FormPayrollLink.amount(rule, fields, values);
            month = FormPayrollLink.month(rule, values, LocalDate.now(clock));
        } catch (InvalidException e) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
        if (amount == 0) {
            return;
        }
        // #433 이미 게시한 연계는 미구독 중에도 계속 기록한다. 해지 후 읽기 전용 기간에는 쓰지 않는다.
        String tenantId = companies.tenantOf(ev.enterCd());
        if (tenantId == null || modules.readOnlyModules(tenantId).containsKey(TenantModules.PAYROLL)) {
            throw new ApprovalException(HttpStatus.FORBIDDEN, "급여 원장을 변경할 수 없어요");
        }
        YearMonth target = firstOpen(ev.enterCd(), month);
        LocalDate hireDate = employees.findByEnterCdAndEmpId(ev.enterCd(), ev.empId())
                .map(Employee::getHireDate)
                .orElseThrow(() -> new ApprovalException(HttpStatus.BAD_REQUEST, "신청자의 입사일을 확인할 수 없어요"));
        if (hireDate.isAfter(target.atEndOfMonth())) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, "급여 귀속월은 신청자의 입사월보다 빠를 수 없어요");
        }
        PayItemStore.Row item = payItems.lockForLedger(ev.enterCd(), code, target);
        if (!item.itemKind().equals(rule.direction().name())) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, "급여항목 " + code + "의 지급/공제 구분이 양식 급여 연계"
                    + " 설정과 달라 원장에 넣지 못했어요. 양식 설정을 확인해 주세요");
        }
        if (!item.usesLedgerAmount()) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, "급여항목 " + code + "의 계산 방식은 원장 금액(INPUT)이어야 해요");
        }
        // 게시 뒤 급여항목이 비과세로 바뀌었을 수 있으므로, 반영 월의 실제 항목 기준으로 확인 칸을 다시 본다.
        if ("NONTAX".equals(item.taxType()) && !FormPayrollLink.hasRequiredApproverCheck(fields)) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, "급여항목 " + code + "이 비과세인데 이 양식에는 승인자가"
                    + " 비과세 요건을 확인하는 필수 결재자 확인 칸이 없어 원장에 넣지 못했어요. 양식을 고쳐 다시 게시해 주세요");
        }
        writer.putPayItem(ev.enterCd(), ev.empId(), target, code, amount, PayrollInputSource.REQUEST,
                REF_PREFIX + ev.requestId(), null, ACTOR);
    }

    // ---------------------------------------------------------------- 승인 후 취소

    @Transactional(readOnly = true)
    public List<ManagedRequest> requests(AuthUser user, long formId) {
        requireForm(user.enterCd(), formId);
        return store.requestsOfForm(user.enterCd(), formId).stream().map(ManagedRequest::of).toList();
    }

    /**
     * 승인된 신청서를 취소한다. 원장 줄 귀속월이 열려 있으면 줄 취소, 마감됐으면 다음 열린 급여 월에 반대 금액 정산 줄.
     * 다른 법인 양식·신청서는 404, 승인 상태가 아니면 409.
     */
    @Transactional
    public ManagedRequest cancel(AuthUser user, long formId, long requestId, CancelRequest req) {
        String enterCd = user.enterCd();
        requireForm(enterCd, formId);
        String reason = req == null || req.reason() == null ? "" : req.reason().strip();
        if (reason.isEmpty() || reason.length() > REASON_MAX) {
            throw new ApprovalException(HttpStatus.BAD_REQUEST, "취소 사유를 " + REASON_MAX + "자 이내로 적어 주세요");
        }
        FormStore.Request submitted = store.request(enterCd, requestId).filter(x -> x.formId() == formId)
                .orElseThrow(() -> new ApprovalException(HttpStatus.NOT_FOUND,
                        "신청서(" + requestId + ")를 찾을 수 없어요"));
        String linkType = store.version(enterCd, submitted.versionId()).map(FormStore.Version::linkType).orElse(null);
        if (FormPayrollLink.ACCOUNT.equals(linkType)) {
            lockAccountChange(enterCd, submitted.empId());
        }
        FormStore.Request r = store.lockRequest(enterCd, requestId).filter(x -> x.formId() == formId)
                .orElseThrow(() -> new ApprovalException(HttpStatus.NOT_FOUND,
                        "신청서(" + requestId + ")를 찾을 수 없어요"));
        if (FormPayrollLink.ACCOUNT.equals(linkType)) {
            requirePayrollEnabled(enterCd);
            accounts.cancel(enterCd, r.empId(), requestId, user.loginId());
        } else if (FormPayrollLink.WITHHOLDING.equals(linkType)) {
            withholdings.cancel();
        }
        String ref = REF_PREFIX + requestId;
        List<PayrollInputStore.Row> rows = inputs.activeBySource(enterCd, PayrollInputSource.REQUEST, ref);
        if (!rows.isEmpty()) {
            requirePayrollEnabled(enterCd);
        }
        if (store.cancel(enterCd, requestId, user.loginId(), reason, LocalDateTime.now(clock)) != 1) {
            throw new ApprovalException(HttpStatus.CONFLICT, "승인된 신청서만 취소할 수 있어요");
        }
        for (PayrollInputStore.Row row : rows) {
            YearMonth month = YearMonth.parse(row.payMonth().substring(0, 4) + "-" + row.payMonth().substring(4));
            if (!periods.isLocked(enterCd, WorkPeriodKind.PAYROLL_MONTH, month)) {
                writer.cancel(enterCd, row.inputId(), "신청서 승인 후 취소: " + reason, user.loginId());
            } else {
                YearMonth next = firstOpen(enterCd, month.plusMonths(1));
                writer.settlePayItem(enterCd, row.empId(), next, row.itemCode(), -row.amount(),
                        PayrollInputSource.REQUEST, ref + CANCEL_SUFFIX,
                        "신청서 승인 후 취소 정산(원래 귀속월 " + row.payMonth() + "): " + reason, user.loginId());
            }
        }
        return ManagedRequest.of(store.request(enterCd, r.requestId()).orElseThrow());
    }

    // ---------------------------------------------------------------- 내부

    @Override
    public List<Field> withholdingFields(String enterCd, LocalDate effectiveFrom) {
        requirePayrollEnabled(enterCd);
        return withholdings.fields(effectiveFrom);
    }

    @Override
    public void checkWithholding(String enterCd, long empId, Map<String, Object> values, LocalDate today) {
        withholdings.check(enterCd, empId, values, today);
    }

    @Override
    public String maskedAccount(String accountNo) {
        return PayEmpAccountService.mask(PayEmpAccountService.normalize(accountNo));
    }

    @Override
    public void lockAccountChange(String enterCd, long empId) {
        accounts.lockForChange(enterCd, empId);
    }

    @Override
    public void saveAccount(String enterCd, long empId, long requestId, String accountNo) {
        accounts.save(enterCd, empId, requestId, accountNo);
    }

    @Override
    public void requirePayrollEnabled(String enterCd) {
        String tenantId = companies.tenantOf(enterCd);
        if (tenantId == null || !modules.enabledModules(tenantId).contains(TenantModules.PAYROLL)) {
            throw new ApprovalException(HttpStatus.FORBIDDEN, "급여 모듈이 활성 상태여야 급여 원장을 변경할 수 있어요");
        }
    }

    /** month 부터 마감되지 않은 첫 급여 월. */
    private YearMonth firstOpen(String enterCd, YearMonth month) {
        runs.lockEnter(enterCd);
        YearMonth m = runs.startMonth(enterCd).filter(month::isBefore).orElse(month);
        for (int i = 0; i < OPEN_MONTH_SEARCH; i++) {
            if (!periods.isLocked(enterCd, WorkPeriodKind.PAYROLL_MONTH, m)) {
                return m;
            }
            m = m.plusMonths(1);
        }
        throw new ApprovalException(HttpStatus.CONFLICT, month + " 이후 열린 급여 월이 없어 급여 입력 원장에 넣지 못했어요");
    }

    private void requireForm(String enterCd, long formId) {
        store.form(enterCd, formId).orElseThrow(() -> new ApprovalException(HttpStatus.NOT_FOUND,
                "양식(" + formId + ")을 찾을 수 없어요"));
    }
}
