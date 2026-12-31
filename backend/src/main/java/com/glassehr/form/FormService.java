package com.glassehr.form;

import com.glassehr.approval.ApprovalDoc;
import com.glassehr.approval.ApprovalException;
import com.glassehr.form.FormDtos.CheckMark;
import com.glassehr.form.FormDtos.ChecksRequest;
import com.glassehr.form.FormSchema.FieldType;
import java.util.LinkedHashMap;
import com.glassehr.approval.ApprovalService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.CodeDtos.UsagePage;
import com.glassehr.code.CodeDtos.UsageSummary;
import com.glassehr.code.CodeGroupRepository;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.form.FormDtos.AvailableForm;
import com.glassehr.form.FormDtos.CreateFormRequest;
import com.glassehr.form.FormDtos.CreateVersionRequest;
import com.glassehr.form.FormDtos.FormView;
import com.glassehr.form.FormDtos.RequestDetail;
import com.glassehr.form.FormDtos.RequestSummary;
import com.glassehr.form.FormDtos.SubmitRequest;
import com.glassehr.form.FormDtos.UpdateFormRequest;
import com.glassehr.form.FormDtos.VersionView;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.InvalidException;
import com.glassehr.setting.SettingReferences;
import com.glassehr.setting.SettingUsageService;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import com.glassehr.target.TargetRuleException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 신청서 양식 빌더(docs/common-parts-design.md 4장). 양식·버전 관리, 제출 검증, 결재 올리기.
 * 법인은 세션에서만 꺼내고, 다른 법인 양식·신청서는 없는 것과 같이 404.
 * 법정 처리가 붙는 신청(휴가 차감, 연장근로 한도·가산)은 사용자 양식으로 만들지 않고 기존 모듈 유형을 쓴다(4.4).
 */
@Service
public class FormService {

    static final Set<String> LINK_TYPES = Set.of("NONE", FormPayrollLink.LINK_TYPE, FormPayrollLink.ACCOUNT,
            FormPayrollLink.WITHHOLDING);
    private static final Pattern FORM_KEY = Pattern.compile("^[A-Z][A-Z0-9_]{0,19}$");

    private final FormStore store;
    private final FormRequestApprovalHandler handler;
    private final ApprovalService approvals;
    private final TargetEvaluator targets;
    private final CodeGroupRepository codeGroups;
    private final CommonCodeRepository codes;
    private final EmployeeRepository employees;
    private final SettingUsageService usages;
    private final FormPayrollLinkService payrollLink;
    private final Clock clock;

    @Autowired
    public FormService(FormStore store, FormRequestApprovalHandler handler, ApprovalService approvals,
            TargetEvaluator targets, CodeGroupRepository codeGroups, CommonCodeRepository codes,
            EmployeeRepository employees, SettingUsageService usages, FormPayrollLinkService payrollLink) {
        this(store, handler, approvals, targets, codeGroups, codes, employees, usages, payrollLink,
                Clock.system(ZoneId.of("Asia/Seoul")));
    }

    FormService(FormStore store, FormRequestApprovalHandler handler, ApprovalService approvals,
            TargetEvaluator targets, CodeGroupRepository codeGroups, CommonCodeRepository codes,
            EmployeeRepository employees, SettingUsageService usages, FormPayrollLinkService payrollLink,
            Clock clock) {
        this.usages = usages;
        this.payrollLink = payrollLink;
        this.store = store;
        this.handler = handler;
        this.approvals = approvals;
        this.targets = targets;
        this.codeGroups = codeGroups;
        this.codes = codes;
        this.employees = employees;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 양식 관리

    @Transactional(readOnly = true)
    public List<FormView> forms(AuthUser user) {
        String enterCd = user.enterCd();
        LocalDate today = LocalDate.now(clock);
        return store.forms(enterCd).stream().map(f -> view(enterCd, f, today)).toList();
    }

    @Transactional
    public FormView create(AuthUser user, CreateFormRequest req) {
        String enterCd = user.enterCd();
        String key = req.formKey() == null ? "" : req.formKey().strip();
        if (!FORM_KEY.matcher(key).matches()) {
            throw bad("양식 키는 영문 대문자로 시작하는 영문 대문자·숫자·밑줄 20자 이내로 정해 주세요");
        }
        String name = name(req.name());
        if (store.formByKey(enterCd, key).isPresent()) {
            throw new ApprovalException(HttpStatus.CONFLICT, "같은 양식 키가 이미 있어요: " + key);
        }
        String limit = limitJson(req.limit(), null);
        long id = store.insertForm(enterCd, key, name, targetJson(enterCd, req.target()), limit, user.loginId(),
                LocalDateTime.now(clock));
        return view(enterCd, requireForm(enterCd, id), LocalDate.now(clock));
    }

    @Transactional
    public FormView update(AuthUser user, long formId, UpdateFormRequest req) {
        String enterCd = user.enterCd();
        FormStore.FormDef f = store.lockForm(enterCd, formId).orElseThrow(() -> notFound(formId));
        boolean use = req.use() == null ? f.use() : req.use();
        LocalDate today = LocalDate.now(clock);
        // 오늘 버전과 이후 버전 모두에 한도가 가리키는 칸이 있어야 한다.
        long currentId = store.versionOn(enterCd, formId, today).map(FormStore.Version::versionId).orElse(-1L);
        List<List<Field>> fieldSets = store.versions(enterCd, formId).stream()
                .filter(v -> v.versionId() == currentId || v.effectiveFrom().isAfter(today))
                .map(v -> FormSchema.fieldsFromJson(v.fieldsJson())).toList();
        String limit = limitJson(req.limit(), fieldSets);
        store.updateForm(enterCd, formId, name(req.name()), targetJson(enterCd, req.target()), limit, use,
                user.loginId(), LocalDateTime.now(clock));
        return view(enterCd, requireForm(enterCd, formId), today);
    }

    /**
     * 양식 삭제(docs/common-parts-design.md 7.1, #223). 제출된 신청서가 없을 때만 양식·버전을 지운다.
     * 신청서가 있으면 409 + 건수 — 사용 안 함으로 바꾸면 새 신청에서만 빠지고 지난 신청서는 그대로 보인다.
     */
    @Transactional
    public void delete(AuthUser user, long formId) {
        String enterCd = user.enterCd();
        store.lockForm(enterCd, formId).orElseThrow(() -> notFound(formId));
        usages.inUseMessage(enterCd, SettingReferences.FORM, formId).ifPresent(m -> {
            throw new ApprovalException(HttpStatus.CONFLICT, m);
        });
        store.deleteForm(enterCd, formId);
    }

    /** 사용처 요약(테이블별 건수). 다른 법인 양식은 404. */
    @Transactional(readOnly = true)
    public UsageSummary usages(AuthUser user, long formId) {
        requireForm(user.enterCd(), formId);
        return usages.summary(user.enterCd(), SettingReferences.FORM, formId, user.has(Permission.EMP_READ_ALL));
    }

    /** 사용처 행 목록(사번·이름). 사원 조회 권한(EMP_READ_ALL)이 있어야 한다. */
    @Transactional(readOnly = true)
    public UsagePage usageRows(AuthUser user, long formId, String table, int page) {
        requireForm(user.enterCd(), formId);
        if (!user.has(Permission.EMP_READ_ALL)) {
            throw new ApprovalException(HttpStatus.FORBIDDEN,
                    "사용처 사원 목록은 전체 사원 조회 권한이 있어야 볼 수 있어요. 건수만 볼 수 있어요");
        }
        try {
            return usages.rows(user.enterCd(), SettingReferences.FORM, formId, table, page)
                    .orElseThrow(() -> bad("양식을 참조하지 않는 테이블이에요: " + table));
        } catch (IllegalArgumentException e) {
            throw bad(e.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public List<VersionView> versions(AuthUser user, long formId) {
        requireForm(user.enterCd(), formId);
        return store.versions(user.enterCd(), formId).stream().map(VersionView::of).toList();
    }

    /**
     * 새 버전을 만든다. 만든 버전은 칸·연계 설정 모두 고치지 않는다(4.5). 적용시작일은 오늘 이후,
     * 날짜 d 에는 effective_from ≤ d 중 가장 늦은 버전을 쓴다(7.2).
     */
    @Transactional
    public VersionView createVersion(AuthUser user, long formId, CreateVersionRequest req) {
        String enterCd = user.enterCd();
        store.lockForm(enterCd, formId).orElseThrow(() -> notFound(formId));
        LocalDate today = LocalDate.now(clock);
        if (req.effectiveFrom() == null || req.effectiveFrom().isBefore(today)) {
            throw bad("적용 시작일은 오늘(" + today + ") 이후로 정해 주세요");
        }
        String linkType = req.linkType() == null ? "NONE" : req.linkType();
        if (!LINK_TYPES.contains(linkType)) {
            throw bad("지원하지 않는 연계 종류예요: " + linkType);
        }
        if (!FormPayrollLink.LINK_TYPE.equals(linkType) && req.payrollLink() != null) {
            throw bad("급여 연계 설정은 연계 종류가 급여(PAYROLL)일 때만 보낼 수 있어요");
        }
        boolean account = FormPayrollLink.ACCOUNT.equals(linkType);
        boolean withholding = FormPayrollLink.WITHHOLDING.equals(linkType);
        List<Field> fields = account ? FormPayrollLink.ACCOUNT_FIELDS
                : withholding ? payrollLink.withholdingFields(enterCd, req.effectiveFrom()) : req.fields();
        String linkRule = null;
        try {
            if (account || withholding) {
                payrollLink.requirePayrollEnabled(enterCd);
            } else {
                FormSchema.validateDefinition(fields, g -> codeGroups.existsByEnterCdAndGroupCode(enterCd, g));
            }
            FormStore.FormDef f = store.form(enterCd, formId).orElseThrow(() -> notFound(formId));
            FormLimit.checkFields(FormLimit.fromJson(f.limitRule()), fields);
            if (FormPayrollLink.LINK_TYPE.equals(linkType)) {
                payrollLink.check(enterCd, req.payrollLink(), fields, req.effectiveFrom());
                linkRule = FormPayrollLink.toJson(req.payrollLink());
            }
        } catch (InvalidException e) {
            throw bad(e.getMessage());
        }
        List<FormStore.Version> existing = store.versions(enterCd, formId);
        if (existing.stream().anyMatch(v -> v.effectiveFrom().equals(req.effectiveFrom()))) {
            throw new ApprovalException(HttpStatus.CONFLICT,
                    req.effectiveFrom() + "에 시작하는 버전이 이미 있어요. 다른 날짜로 새 버전을 만들어 주세요");
        }
        int no = existing.stream().mapToInt(FormStore.Version::versionNo).max().orElse(0) + 1;
        long id = store.insertVersion(enterCd, formId, no, FormSchema.toJson(fields), linkType, linkRule,
                req.effectiveFrom(),
                user.loginId(), LocalDateTime.now(clock));
        return VersionView.of(store.version(enterCd, id).orElseThrow());
    }

    // ---------------------------------------------------------------- 신청

    /** 오늘 쓸 수 있는 양식: 사용 중, 오늘 버전이 있고, 대상자 조건(기준일 = 신청일, 4.3)에 맞는 것. */
    @Transactional(readOnly = true)
    public List<AvailableForm> available(AuthUser user) {
        long empId = requireEmp(user);
        String enterCd = user.enterCd();
        LocalDate today = LocalDate.now(clock);
        List<AvailableForm> out = new ArrayList<>();
        for (FormStore.FormDef f : store.forms(enterCd)) {
            if (!f.use() || !isTarget(enterCd, f, empId, today)) {
                continue;
            }
            FormLimit.Rule limit = FormLimit.fromJson(f.limitRule());
            store.versionOn(enterCd, f.formId(), today).ifPresent(v -> out.add(new AvailableForm(f.formId(), f.name(),
                    FormDtos.CUSTOM_PREFIX + f.formKey(), v.versionId(), v.versionNo(),
                    FormSchema.fieldsFromJson(v.fieldsJson()), limit,
                    limit == null ? List.of() : FormLimit.usages(limit, counted(enterCd, f, empId, limit, today)))));
        }
        return out;
    }

    /**
     * 신청서를 제출한다. 오늘 버전의 칸 정의로 서버가 다시 검증하고(4.2), 버전 ID·입력값을 저장한 뒤
     * "CUSTOM:" + 양식 키 결재선으로 결재를 올린다(4.3, request_ref = 신청서 ID).
     */
    @Transactional
    public RequestDetail submit(AuthUser user, SubmitRequest req) {
        String enterCd = user.enterCd();
        if (req.formId() == null) {
            throw bad("양식을 골라 주세요");
        }
        FormStore.FormDef f = requireForm(enterCd, req.formId());
        long empId = requireEmp(user);
        if (!f.use()) {
            throw bad("사용하지 않는 양식이에요");
        }
        LocalDate today = LocalDate.now(clock);
        if (!isTarget(enterCd, f, empId, today)) {
            throw new ApprovalException(HttpStatus.FORBIDDEN, "이 양식을 쓸 수 있는 대상이 아니에요");
        }
        FormStore.Version v = store.versionOn(enterCd, f.formId(), today)
                .orElseThrow(() -> ApprovalException.rejected("오늘 쓸 수 있는 양식 버전이 없어요"));
        Map<String, Object> values;
        List<Field> fields = FormSchema.fieldsFromJson(v.fieldsJson());
        try {
            values = FormSchema.validateValues(fields, req.values(), lookup(enterCd));
        } catch (InvalidException e) {
            throw bad(FormPayrollLink.ACCOUNT.equals(v.linkType()) ? "은행·계좌번호·예금주·적용 시작일을 확인해 주세요" : e.getMessage());
        }
        String accountNo = null;
        if (FormPayrollLink.ACCOUNT.equals(v.linkType())) {
            payrollLink.requirePayrollEnabled(enterCd);
            accountNo = (String) values.get("accountNo");
            values = new java.util.LinkedHashMap<>(values);
            values.put("accountNo", payrollLink.maskedAccount(accountNo));
        }
        if (FormPayrollLink.WITHHOLDING.equals(v.linkType())) {
            payrollLink.checkWithholding(enterCd, empId, values, today);
        }
        FormLimit.Rule limit = FormLimit.fromJson(f.limitRule());
        if (limit != null) {
            checkLimit(enterCd, f, empId, limit, fields, values, today);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        long id = store.insertRequest(enterCd, f.formId(), v.versionId(), empId, f.name(), FormSchema.toJson(values),
                now);
        if (accountNo != null) {
            payrollLink.saveAccount(enterCd, empId, id, accountNo);
        }
        approvals.submit(enterCd, FormDtos.CUSTOM_PREFIX + f.formKey(), id, f.name(), empId);
        return detail(enterCd, id);
    }

    @Transactional(readOnly = true)
    public List<RequestSummary> mine(AuthUser user) {
        return store.requestsOf(user.enterCd(), requireEmp(user)).stream().map(RequestSummary::of).toList();
    }

    /** 내 신청서 상세. 신청서가 가리키는 버전으로 보여 준다(4.5). 결재자는 결재 상세(requestDetail)로 본다. */
    @Transactional(readOnly = true)
    public RequestDetail get(AuthUser user, long requestId) {
        long empId = requireEmp(user);
        FormStore.Request r = store.request(user.enterCd(), requestId)
                .filter(x -> x.empId() == empId)
                .orElseThrow(() -> new ApprovalException(HttpStatus.NOT_FOUND,
                        "신청서(" + requestId + ")를 찾을 수 없어요"));
        return handler.detail(user.enterCd(), r);
    }

    /**
     * 결재자 확인 칸(APPROVER_CHECK)을 체크·해제한다(#294). 지금 결재 차례인 결재자만 할 수 있고, 진행 중일 때만 바뀐다.
     * 칸마다 마지막으로 바꾼 결재자 사원 ID·시각이 신청서에 남고, 결재 상세에 함께 보인다.
     * 결재에 관계없는 사람(다른 법인 포함)에게는 신청서가 없는 것과 같이 404.
     */
    @Transactional
    public RequestDetail check(AuthUser user, long requestId, ChecksRequest req) {
        String enterCd = user.enterCd();
        long empId = requireEmp(user);
        FormStore.Request r = store.lockRequest(enterCd, requestId).orElseThrow(() -> requestNotFound(requestId));
        FormStore.FormDef f = requireForm(enterCd, r.formId());
        ApprovalDoc doc = approvals.findByRequest(enterCd, FormDtos.CUSTOM_PREFIX + f.formKey(), requestId);
        if (doc == null || !doc.involves(empId)) {
            throw requestNotFound(requestId);
        }
        if (!"IN_PROGRESS".equals(r.status()) || !doc.isCurrentApprover(empId)) {
            throw new ApprovalException(HttpStatus.FORBIDDEN, "확인 칸은 지금 결재 차례인 결재자만 체크할 수 있어요");
        }
        if (req == null || req.checks() == null || req.checks().isEmpty()) {
            throw bad("체크할 확인 칸을 보내 주세요");
        }
        FormStore.Version v = store.version(enterCd, r.versionId()).orElseThrow();
        Map<String, Field> checkFields = new LinkedHashMap<>();
        FormSchema.fieldsFromJson(v.fieldsJson()).stream().filter(x -> x.type() == FieldType.APPROVER_CHECK)
                .forEach(x -> checkFields.put(x.key(), x));
        Map<String, CheckMark> marks = FormDtos.checksFromJson(r.checksJson());
        String at = LocalDateTime.now(clock).toString();
        for (Map.Entry<String, Boolean> e : req.checks().entrySet()) {
            if (!checkFields.containsKey(e.getKey())) {
                throw bad("결재자 확인 칸이 아니에요: " + e.getKey());
            }
            if (e.getValue() == null) {
                throw bad("확인 칸 값은 true·false 로 보내 주세요: " + e.getKey());
            }
            marks.put(e.getKey(), new CheckMark(e.getValue(), empId, at));
        }
        if (store.updateChecks(enterCd, requestId, FormSchema.toJson(marks)) != 1) {
            throw new ApprovalException(HttpStatus.CONFLICT, "이미 끝난 신청서예요");
        }
        return detail(enterCd, requestId);
    }

    // ---------------------------------------------------------------- 내부

    /** 한도에 세는 신청서(진행 중·승인, 이번 기간) 입력값. */
    private List<Map<String, Object>> counted(String enterCd, FormStore.FormDef f, long empId, FormLimit.Rule limit,
            LocalDate today) {
        LocalDateTime[] range = FormLimit.range(limit.period(), today);
        return store.countedValues(enterCd, f.formId(), empId, range == null ? null : range[0],
                range == null ? null : range[1]).stream().map(FormSchema::valuesFromJson).toList();
    }

    /** 이번 신청을 더해 한도를 넘으면 422. 같은 양식 행을 잠가 동시에 낸 신청이 한도를 함께 넘지 않게 한다. */
    private void checkLimit(String enterCd, FormStore.FormDef f, long empId, FormLimit.Rule limit,
            List<Field> fields, Map<String, Object> values, LocalDate today) {
        try {
            FormLimit.checkFields(limit, fields);
        } catch (InvalidException e) {
            throw ApprovalException.rejected("양식 한도 설정이 이 버전과 맞지 않아요. 관리자에게 알려 주세요: " + e.getMessage());
        }
        String per = FormLimit.perValue(limit, values);
        if (limit.perField() != null && (per == null || per.isEmpty())) {
            Field pf = fields.stream().filter(x -> x.key().equals(limit.perField())).findFirst().orElseThrow();
            throw bad("'" + pf.label() + "' 칸을 입력해 주세요(신청 한도 기준)");
        }
        store.lockForm(enterCd, f.formId());
        FormLimit.Usage used = FormLimit.usages(limit, counted(enterCd, f, empId, limit, today)).stream()
                .filter(u -> java.util.Objects.equals(u.perValue(), per)).findFirst()
                .orElse(FormLimit.usage(limit, per, 0, 0));
        String over = FormLimit.exceeded(limit, used, FormLimit.amount(limit, values));
        if (over != null) {
            throw ApprovalException.rejected(over);
        }
    }

    private String limitJson(FormLimit.Rule rule, List<List<Field>> fieldSets) {
        try {
            FormLimit.validate(rule);
            if (fieldSets != null) {
                for (List<Field> fields : fieldSets) {
                    FormLimit.checkFields(rule, fields);
                }
            }
        } catch (InvalidException e) {
            throw bad(e.getMessage());
        }
        return FormLimit.toJson(rule);
    }

    private static ApprovalException requestNotFound(long requestId) {
        return new ApprovalException(HttpStatus.NOT_FOUND, "신청서(" + requestId + ")를 찾을 수 없어요");
    }

    private RequestDetail detail(String enterCd, long requestId) {
        return handler.detail(enterCd, store.request(enterCd, requestId).orElseThrow());
    }

    private FormSchema.Lookup lookup(String enterCd) {
        return new FormSchema.Lookup() {
            @Override
            public boolean codeExists(String group, String code) {
                return codes.findByEnterCdAndGroupCodeAndCode(enterCd, group, code).map(CommonCode::isActive)
                        .orElse(false);
            }

            @Override
            public boolean employeeExists(long empId) {
                return employees.findByEnterCdAndEmpId(enterCd, empId).isPresent();
            }
        };
    }

    private boolean isTarget(String enterCd, FormStore.FormDef f, long empId, LocalDate date) {
        if (f.targetRule() == null) {
            return true;
        }
        TargetRule rule = targets.fromJson(f.targetRule());
        return targets.matches(enterCd, empId, rule, date);
    }

    private String targetJson(String enterCd, TargetRule rule) {
        if (rule == null) {
            return null;
        }
        try {
            return targets.toJson(enterCd, rule);
        } catch (TargetRuleException e) {
            throw bad(e.getMessage());
        }
    }

    private FormView view(String enterCd, FormStore.FormDef f, LocalDate today) {
        VersionView current = store.versionOn(enterCd, f.formId(), today).map(VersionView::of).orElse(null);
        TargetRule rule = f.targetRule() == null ? null : targets.fromJson(f.targetRule());
        return new FormView(f.formId(), f.formKey(), FormDtos.CUSTOM_PREFIX + f.formKey(), f.name(), rule, f.use(),
                current, FormLimit.fromJson(f.limitRule()));
    }

    private FormStore.FormDef requireForm(String enterCd, long formId) {
        return store.form(enterCd, formId).orElseThrow(() -> notFound(formId));
    }

    private static String name(String raw) {
        String name = raw == null ? "" : raw.strip();
        if (name.isEmpty() || name.length() > 100) {
            throw bad("양식 이름을 100자 이내로 적어 주세요");
        }
        return name;
    }

    private static long requireEmp(AuthUser user) {
        if (user.empId() == null) {
            throw new ApprovalException(HttpStatus.FORBIDDEN, "사원과 연결된 계정만 신청할 수 있어요");
        }
        return user.empId();
    }

    private static ApprovalException notFound(long formId) {
        return new ApprovalException(HttpStatus.NOT_FOUND, "양식(" + formId + ")을 찾을 수 없어요");
    }

    private static ApprovalException bad(String msg) {
        return new ApprovalException(HttpStatus.BAD_REQUEST, msg);
    }
}
