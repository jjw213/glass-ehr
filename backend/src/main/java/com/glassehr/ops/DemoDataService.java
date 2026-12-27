package com.glassehr.ops;

import com.glassehr.appointment.AppointmentDtos.AppointmentRequest;
import com.glassehr.appointment.AppointmentDtos.AppointmentView;
import com.glassehr.appointment.AppointmentDtos.NewHireRequest;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.approval.ApprovalDtos;
import com.glassehr.approval.ApprovalService;
import com.glassehr.approval.ApprovalTemplateService;
import com.glassehr.approval.ApproverKind;
import com.glassehr.attendance.HolidayService;
import com.glassehr.attendance.WorkHoursService;
import com.glassehr.attendance.WorkPatternDtos.AssignRequest;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternRequest;
import com.glassehr.attendance.WorkPatternDtos.WorkPatternView;
import com.glassehr.attendance.WorkPatternService;
import com.glassehr.auth.AccountAutoService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.LoginService;
import com.glassehr.auth.Permission;
import com.glassehr.code.CodeSysTypes.AppointmentType;
import com.glassehr.employee.EmpNoRuleService;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.RequestActor;
import com.glassehr.form.FormDtos.CreateFormRequest;
import com.glassehr.form.FormDtos.CreateVersionRequest;
import com.glassehr.form.FormSchema.Field;
import com.glassehr.form.FormSchema.FieldType;
import com.glassehr.form.FormSchema.Option;
import com.glassehr.form.FormService;
import com.glassehr.ops.DemoDataSet.Dept;
import com.glassehr.ops.DemoDataSet.Emp;
import com.glassehr.ops.DemoDataSet.Event;
import com.glassehr.payroll.PayEmpAccountService;
import com.glassehr.payroll.PayEmpAccountService.AccountRequest;
import com.glassehr.payroll.PayEmpInfoService;
import com.glassehr.payroll.PayEmpInfoService.FixedItemRequest;
import com.glassehr.payroll.PayEmpInfoService.InsuranceRequest;
import com.glassehr.payroll.PayEmpInfoService.TaxFamilyRequest;
import com.glassehr.payroll.PayEmpInfoService.WageRequest;
import com.glassehr.payroll.PayItemService;
import com.glassehr.payroll.PayItemService.SaveRequest;
import com.glassehr.payroll.PayItemStore;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 데모 서버의 시연·시험 데이터를 지우고 다시 만든다(운영자 콘솔, 2026-12-26 저장소 주인 요청).
 *
 * <p><b>지우는 것</b>(고객사의 모든 법인): 사원·조직과 거기에 묶인 모든 데이터(발령·근태·휴가·결재·급여 차수·연차 원장·인사기록 등).
 * 목록은 DB 사전에서 정한다 — 사원·부서를 참조하는 테이블(FK)과 사원 열(emp_id 등)이 있는 테이블, 그 자식 테이블, 그리고 급여 차수·
 * 메시지·근태 마감·가져오기 묶음·근무 기간 상태 테이블. 실행 순서는 파기({@link TenantDataTables#deletePlan})와 같다.
 * <b>남기는 것</b>: 공휴일·회사휴일, 공통코드·회사 설정·메뉴·역할, 근무유형·급여항목·근태코드·신청서 양식 같은 기준 데이터,
 * 그리고 keepLogins 계정(기본 admin, 사원 연결만 끊음).
 *
 * <p><b>만드는 것</b>: 법인 하나에 부서 11개, 사원 26명(발령 이력·가족·학력·자격·임금·계좌·공제대상 가족·4대보험·근무유형),
 * 최근 출퇴근 기록과 근무 집계, 급여항목·은행 코드·신청서 양식 몇 개, 데모 계정(hr·payroll·head·emp). 사번 규칙은 연도+순번.
 * 기존 서비스(발령·급여 정보·양식 등)를 그대로 불러 검사·암호화를 거친다. 단계마다 따로 저장하고, 실패한 단계는 결과에 사유를 남긴다.
 *
 * <p>데모 계정 비밀번호({@code DEMO_ACCOUNT_PASSWORD})가 있는 서버에서만 쓸 수 있다(운영 서버 보호).
 */
@Service
public class DemoDataService {

    static final String ACTOR = "demo-data";
    /** 지우기 시작점: 사원·조직 외에 사원 열이 없는 업무 데이터 테이블. */
    static final Set<String> EXTRA_ROOTS = Set.of("EMPLOYEE", "ORG_DEPT", "PAY_RUN", "MSG_THREAD", "ATTENDANCE_MONTH_CLOSE",
            "IMPORT_BATCH", "WORK_PERIOD", "WORK_PERIOD_HIST", "WORK_PERIOD_CORRECTION", "WORK_SUMMARY_BATCH_RUN",
            "EMP_NO_SEQ", "TRIAL_DEMO_ROW", "LEAVE_PROMO_AUTO_LOG");
    /** 지우지 않는 테이블. 지울 테이블을 참조하는 열은 NULL 로 비운다(비울 수 없으면 실패). */
    static final Set<String> KEEP = Set.of("APP_USER", "HOLIDAY", "WORKER_REP_AGREEMENT", "WORKER_REP_AGREEMENT_FILE",
            "ENTER_COMPANY", "COMMON_CODE", "COMMON_CODE_GROUP", "ENTER_SETTING", "ENTER_SETTING_HIST", "MENU_GROUP",
            "MENU_ITEM", "TENANT_ROLE", "TENANT_ROLE_PERMISSION", "ROLE_SCREEN_PERM", "BIZ_SITE", "WORK_PATTERN",
            "PAY_ITEM", "FORM_DEF", "FORM_DEF_VERSION", "APPROVAL_TEMPLATE", "APPROVAL_TEMPLATE_STEP", "EMP_NO_RULE",
            "LEAVE_GRANT_RULE", "LEAVE_GRANT_RULE_STEP", "ATTENDANCE_RECORD_POLICY", "ATTENDANCE_RECORD_POLICY_VER",
            "DOC_TEMPLATE", "DOC_TEMPLATE_VERSION", "WORK_SITE_GEOFENCE", "TENANT_MODULE", "TENANT_MODULE_OPTION");
    /** 데모 사원에게 출퇴근 기록을 넣는 기간(오늘 기준 최근 일수). */
    static final int PUNCH_DAYS = 70;

    public record Request(String enterCd, List<String> keepLogins, String confirm) {
    }

    public record StepResult(String step, boolean ok, String message) {
    }

    public record Result(String tenantId, String enterCd, Map<String, Long> deleted, List<StepResult> steps) {
    }

    public static class RebuildException extends RuntimeException {
        private final int status;

        RebuildException(int status, String message) {
            super(message);
            this.status = status;
        }

        public int status() {
            return status;
        }
    }

    private final JdbcTemplate jdbc;
    private final TenantDataTables tables;
    private final TransactionTemplate tx;
    private final AppointmentService appointments;
    private final EmpNoRuleService empNoRules;
    private final PayEmpInfoService payInfo;
    private final PayEmpAccountService accounts;
    private final PayItemService payItems;
    private final WorkPatternService patterns;
    private final HolidayService holidayService;
    private final WorkHoursService workHours;
    private final FormService forms;
    private final OpsAudit audit;
    private final AccountAutoService accountAuto;
    private final String demoPassword;
    private final Clock clock;

    @Autowired
    public DemoDataService(JdbcTemplate jdbc, TenantDataTables tables, PlatformTransactionManager txm,
            AppointmentService appointments, EmpNoRuleService empNoRules, PayEmpInfoService payInfo,
            PayEmpAccountService accounts, PayItemService payItems, WorkPatternService patterns,
            WorkHoursService workHours, HolidayService holidayService, FormService forms, OpsAudit audit, AccountAutoService accountAuto,
            @Value("${glassehr.auth.demo-password:}") String demoPassword) {
        this.jdbc = jdbc;
        this.tables = tables;
        this.tx = new TransactionTemplate(txm);
        this.appointments = appointments;
        this.empNoRules = empNoRules;
        this.payInfo = payInfo;
        this.accounts = accounts;
        this.payItems = payItems;
        this.patterns = patterns;
        this.workHours = workHours;
        this.holidayService = holidayService;
        this.forms = forms;
        this.audit = audit;
        this.accountAuto = accountAuto;
        this.demoPassword = demoPassword == null ? "" : demoPassword;
        this.clock = Clock.system(ZoneId.of("Asia/Seoul"));
    }

    private ApprovalService approvalService;
    private ApprovalTemplateService approvalTemplates;

    /** 기본 결재선 단계용(생성자 인자를 늘리지 않으려고 따로 받는다). */
    @Autowired(required = false)
    void setApprovals(ApprovalService approvalService, ApprovalTemplateService approvalTemplates) {
        this.approvalService = approvalService;
        this.approvalTemplates = approvalTemplates;
    }

    /** 데모 서버인지(데모 계정 비밀번호가 설정됨). */
    public boolean enabled() {
        return demoPassword.length() >= 8;
    }

    /** 지우고 다시 만든다. confirm 은 "{tenantId} 데모" 여야 한다. */
    public Result rebuild(OpsUser user, String tenantId, Request req, String clientIp) {
        if (!enabled()) {
            throw new RebuildException(409, "데모 계정 비밀번호(DEMO_ACCOUNT_PASSWORD)가 있는 데모 서버에서만 쓸 수 있어요");
        }
        if (req == null || !(tenantId + " 데모").equals(req.confirm() == null ? "" : req.confirm().strip())) {
            throw new RebuildException(400, "확인 문구로 '" + tenantId + " 데모' 를 입력해 주세요");
        }
        return doRebuild(user.loginId(), tenantId, req, clientIp);
    }

    /** 검사(데모 서버·확인 문구) 없이 실행. Oracle IT 가 쓴다. */
    Result doRebuild(String opsLoginId, String tenantId, Request req, String clientIp) {
        List<String> enters = tables.enterCds(tenantId);
        if (enters.isEmpty()) {
            throw new RebuildException(404, "고객사가 없어요");
        }
        String enterCd = req.enterCd() == null || req.enterCd().isBlank() ? enters.get(0) : req.enterCd().strip();
        if (!enters.contains(enterCd)) {
            throw new RebuildException(400, "그 고객사의 법인이 아니에요: " + enterCd);
        }
        List<String> keep = req.keepLogins() == null || req.keepLogins().isEmpty() ? List.of("admin") : req.keepLogins();
        Map<String, Long> deleted = tx.execute(s -> wipe(tenantId, enters, keep, enterCd));
        List<StepResult> steps = new ArrayList<>();
        Loader l = new Loader(tenantId, enterCd, steps);
        l.load();
        long failed = steps.stream().filter(x -> !x.ok()).count();
        audit.record(opsLoginId, tenantId, OpsAudit.Action.DEMO_DATA_REBUILD,
                "법인 " + enterCd + " · 지운 행 " + deleted.values().stream().mapToLong(Long::longValue).sum() + " · 단계 "
                        + steps.size() + "개(실패 " + failed + ")", clientIp);
        return new Result(tenantId, enterCd, deleted, steps);
    }

    // ───────────────────────────── 지우기 ─────────────────────────────

    /** 지울 테이블(대문자). 사원·부서·업무 루트에서 시작해 자식 테이블까지, KEEP 은 뺀다. */
    Set<String> purgeTables(Set<String> tenantTables, List<TenantDataTables.ForeignKey> fks) {
        Set<String> out = new TreeSet<>();
        for (String t : EXTRA_ROOTS) {
            if (tenantTables.contains(t)) {
                out.add(t);
            }
        }
        Set<String> empTables = new HashSet<>(jdbc.queryForList("SELECT DISTINCT table_name FROM user_tab_columns"
                + " WHERE column_name = 'EMP_ID' OR column_name LIKE '%\\_EMP\\_ID' ESCAPE '\\'", String.class));
        for (String t : empTables) {
            if (tenantTables.contains(t)) {
                out.add(t);
            }
        }
        out.removeAll(KEEP);
        boolean grew = true;
        while (grew) {
            grew = false;
            for (TenantDataTables.ForeignKey f : fks) {
                if (out.contains(f.parent()) && !out.contains(f.child()) && !KEEP.contains(f.child())) {
                    out.add(f.child());
                    grew = true;
                }
            }
        }
        return out;
    }

    Map<String, Long> wipe(String tenantId, List<String> enters, List<String> keepLogins, String targetEnter) {
        Map<String, TenantDataTables.Table> byName = new LinkedHashMap<>();
        tables.tables().forEach(x -> byName.put(x.name(), x));
        List<TenantDataTables.ForeignKey> fks = tables.foreignKeys(byName.keySet());
        Set<String> purge = purgeTables(byName.keySet(), fks);
        Map<String, Long> deleted = new TreeMap<>();
        // 계정: 남길 계정은 사원 연결만 끊고, 나머지 계정과 그 역할·화면 설정을 지운다.
        String in = String.join(", ", java.util.Collections.nCopies(enters.size(), "?"));
        String keepIn = String.join(", ", java.util.Collections.nCopies(keepLogins.size(), "?"));
        List<Object> args = new ArrayList<>(enters);
        args.addAll(keepLogins);
        jdbc.update("UPDATE app_user SET emp_id = NULL WHERE enter_cd IN (" + in + ") AND login_id IN (" + keepIn + ")",
                args.toArray());
        for (TenantDataTables.ForeignKey f : fks) {
            if ("APP_USER".equals(f.parent()) && byName.containsKey(f.child())) {
                deleted.merge(f.child(), (long) jdbc.update("DELETE FROM " + f.child() + " WHERE enter_cd IN (" + in
                        + ") AND login_id NOT IN (" + keepIn + ")", args.toArray()), Long::sum);
            }
        }
        deleted.merge("APP_USER", (long) jdbc.update("DELETE FROM app_user WHERE enter_cd IN (" + in
                + ") AND login_id NOT IN (" + keepIn + ")", args.toArray()), Long::sum);
        // 남기는 테이블이 지울 테이블을 참조하면 그 열을 비운다(예: 근로자대표 합의의 대표 사원).
        for (TenantDataTables.ForeignKey f : fks) {
            if (!purge.contains(f.child()) && purge.contains(f.parent()) && byName.containsKey(f.child())) {
                if (f.nullableColumns().isEmpty()) {
                    throw new IllegalStateException(f.child() + " 이 지울 데이터(" + f.parent() + ")를 참조해서 지울 수 없어요");
                }
                TenantDataTables.Where w = TenantDataTables.where(byName.get(f.child()), tenantId, enters);
                if (w != null) {
                    String set = f.nullableColumns().stream().map(c -> c + " = NULL").collect(Collectors.joining(", "));
                    jdbc.update("UPDATE " + f.child() + " SET " + set + " WHERE " + w.sql(), w.args().toArray());
                }
            }
        }
        List<TenantDataTables.Step> plan = TenantDataTables.deletePlan(purge, fks);
        for (TenantDataTables.Step step : plan) {
            TenantDataTables.Where w = TenantDataTables.where(byName.get(step.table()), tenantId, enters);
            if (w == null) {
                continue;
            }
            if (step instanceof TenantDataTables.Nullify nf) {
                String set = nf.columns().stream().map(c -> c + " = NULL").collect(Collectors.joining(", "));
                jdbc.update("UPDATE " + nf.table() + " SET " + set + " WHERE " + w.sql(), w.args().toArray());
            } else {
                int n = jdbc.update("DELETE FROM " + step.table() + " WHERE " + w.sql(), w.args().toArray());
                if (n > 0) {
                    deleted.merge(step.table(), (long) n, Long::sum);
                }
            }
        }
        // 사원을 다시 만들지 않는 같은 고객사의 다른 법인은 사원 지정 단계를 부서장으로 초기화한다.
        for (String other : enters) {
            if (!other.equals(targetEnter)) {
                resetEmployeeSteps(other);
            }
        }
        return deleted;
    }

    // ───────────────────────────── 만들기 ─────────────────────────────

    private int resetEmployeeSteps(String enterCd) {
        return jdbc.update("UPDATE approval_template_step SET approver_kind = 'DEPT_HEAD', approver_ref = NULL"
                + " WHERE enter_cd = ? AND approver_kind = 'EMPLOYEE'", enterCd);
    }

    private final class Loader {
        final String tenantId;
        final String enterCd;
        final List<StepResult> steps;
        final AuthUser user;
        final RequestActor actor;
        final LocalDate today = LocalDate.now(clock);
        final Map<String, Long> deptIds = new LinkedHashMap<>();
        final Map<String, Long> empIds = new LinkedHashMap<>();
        final Map<String, String> empNos = new LinkedHashMap<>();
        final Map<Long, WorkPatternView> assigned = new LinkedHashMap<>();
        String site;

        Loader(String tenantId, String enterCd, List<StepResult> steps) {
            this.tenantId = tenantId;
            this.enterCd = enterCd;
            this.steps = steps;
            this.user = new AuthUser(tenantId, enterCd, enterCd, ACTOR, null, Set.of("ADMIN"),
                    EnumSet.allOf(Permission.class), Set.of(), "127.0.0.1");
            this.actor = new RequestActor(ACTOR, RequestActor.Role.ADMIN, "127.0.0.1", enterCd);
        }

        void step(String name, Supplier<String> work) {
            try {
                String msg = tx.execute(s -> work.get());
                steps.add(new StepResult(name, true, msg));
            } catch (RuntimeException e) {
                String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                steps.add(new StepResult(name, false, m.length() > 500 ? m.substring(0, 500) : m));
            }
        }

        void load() {
            step("사번 규칙(연도+순번)", () -> {
                empNoRules.save(enterCd, new EmpNoRuleService.RuleRequest("{YYYY}{SEQ}", 3), ACTOR);
                return "{YYYY}{SEQ}, 순번 3자리";
            });
            step("사업장·은행 코드", this::basics);
            step("부서 " + DemoDataSet.DEPTS.size() + "개", this::depts);
            for (Emp e : DemoDataSet.EMPS) {
                step("사원 " + e.name() + " 입사·발령", () -> employee(e));
            }
            step("결재선 사원 재연결", () -> {
                Emp hr = DemoDataSet.EMPS.stream().filter(e -> "hr".equals(e.login())).findFirst().orElseThrow();
                Long approver = empIds.get(hr.name());
                if (approver == null) {
                    return resetEmployeeSteps(enterCd) + "건 부서장으로 초기화";
                }
                return jdbc.update("UPDATE approval_template_step SET approver_ref = ?"
                        + " WHERE enter_cd = ? AND approver_kind = 'EMPLOYEE'", Long.toString(approver), enterCd) + "건";
            });
            step("부서장", this::heads);
            step("가족·학력·자격", this::records);
            step("급여항목", this::payItems);
            for (Emp e : DemoDataSet.EMPS) {
                if (empIds.containsKey(e.name())) {
                    step("급여 정보 " + e.name(), () -> payInfo(e));
                }
            }
            step("근무유형 배정", this::workPatterns);
            step("출퇴근 기록(최근 " + PUNCH_DAYS + "일)", this::punches);
            for (Emp e : DemoDataSet.EMPS) {
                if (empIds.containsKey(e.name()) && punchable(e)) {
                    step("근무 집계 " + e.name(), () -> recalc(e));
                }
            }
            step("신청서 양식", this::forms);
            step("기본 결재선", this::approvalLines);
            step("데모 계정", this::accounts);
        }

        String basics() {
            List<String> sites = jdbc.queryForList("SELECT site_code FROM biz_site WHERE enter_cd = ? AND use_yn = 'Y'"
                    + " ORDER BY site_code", String.class, enterCd);
            if (sites.isEmpty()) {
                throw new IllegalStateException("사용 중인 사업장이 없어요");
            }
            site = sites.get(0);
            int added = 0;
            Integer group = jdbc.queryForObject("SELECT COUNT(*) FROM common_code_group WHERE enter_cd = ? AND group_code = 'PAY_BANK'",
                    Integer.class, enterCd);
            if (group != null && group > 0) {
                int sort = 10;
                for (String[] b : DemoDataSet.BANKS) {
                    added += jdbc.update("INSERT INTO common_code (enter_cd, group_code, code, code_name, description, sort_order,"
                            + " use_yn, system_yn) SELECT ?, 'PAY_BANK', ?, ?, '데모용 가상 은행', ?, 'Y', 'N' FROM dual"
                            + " WHERE NOT EXISTS (SELECT 1 FROM common_code WHERE enter_cd = ? AND group_code = 'PAY_BANK'"
                            + " AND code = ?)", enterCd, b[0], b[1], sort, enterCd, b[0]);
                    sort += 10;
                }
            }
            return "사업장 " + site + ", 은행 코드 " + added + "개 추가";
        }

        String depts() {
            Date from = Date.valueOf(LocalDate.of(2015, 1, 1));
            for (Dept d : DemoDataSet.DEPTS) {
                jdbc.update("INSERT INTO org_dept (enter_cd, dept_code, valid_from) VALUES (?, ?, ?)", enterCd, d.code(), from);
                long id = jdbc.queryForObject("SELECT dept_id FROM org_dept WHERE enter_cd = ? AND dept_code = ?", Long.class,
                        enterCd, d.code());
                deptIds.put(d.code(), id);
                jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, dept_name, parent_dept_id, sort_order,"
                        + " change_type) VALUES (?, ?, ?, ?, ?, ?, 'CREATE')", enterCd, id, from, d.name(),
                        d.parent() == null ? null : deptIds.get(d.parent()), d.sort());
            }
            return deptIds.size() + "개";
        }

        String code(AppointmentType t) {
            return appointments.systemTypeCode(enterCd, t);
        }

        String employee(Emp e) {
            int idx = DemoDataSet.EMPS.indexOf(e);
            String address = DemoDataSet.STREETS[idx % DemoDataSet.STREETS.length] + " " + (10 + idx * 7) + " "
                    + (101 + idx) + "호";
            LocalDate cStart = "FIXED_TERM".equals(e.empType()) ? e.hire() : null;
            LocalDate cEnd = cStart == null ? null : e.hire().plusYears(1).minusDays(1);
            EmployeeCreateRequest emp = new EmployeeCreateRequest(site, e.name(), e.gender(), e.birth(), address, null,
                    e.job(), e.family(), e.hire(), null, cStart, cEnd, e.empType(), e.weeklyMin(), "HQ", null, null,
                    null, null, null, null);
            AppointmentRequest hire = new AppointmentRequest(code(AppointmentType.HIRE), e.hire(), deptIds.get(e.dept()),
                    e.hireGrade(), e.hireTitle(), "신규 입사", null, null);
            AppointmentView v = appointments.createNewHire(enterCd, new NewHireRequest(emp, hire), actor);
            appointments.confirm(enterCd, v.apptId());
            long empId = v.empId();
            empNos.put(e.name(), jdbc.queryForObject("SELECT emp_no FROM employee WHERE enter_cd = ? AND emp_id = ?",
                    String.class, enterCd, empId));
            jdbc.update("UPDATE employee SET work_email = ? WHERE enter_cd = ? AND emp_id = ?",
                    "demo" + (idx + 1) + "@example.com", enterCd, empId);
            int n = 1;
            for (Event ev : e.events()) {
                AppointmentRequest r = switch (ev.kind()) {
                    case "PROMOTION" -> new AppointmentRequest(code(AppointmentType.GRADE_CHANGE), ev.date(), null,
                            ev.value(), null, ev.reason(), null, null);
                    case "TRANSFER" -> new AppointmentRequest(code(AppointmentType.TRANSFER), ev.date(),
                            deptIds.get(ev.value()), null, null, ev.reason(), null, null);
                    case "TITLE" -> new AppointmentRequest(code(AppointmentType.TITLE_CHANGE), ev.date(), null, null,
                            ev.value(), ev.reason(), null, null);
                    case "LEAVE" -> new AppointmentRequest(code(AppointmentType.LEAVE), ev.date(), null, null, null,
                            ev.reason(), ev.date(), ev.until(), null, ev.value());
                    case "RETIRE" -> new AppointmentRequest(code(AppointmentType.RETIREMENT), ev.date(), null, null, null,
                            ev.reason(), null, null, ev.value(), null);
                    default -> throw new IllegalArgumentException("발령 종류를 알 수 없어요: " + ev.kind());
                };
                AppointmentView a = appointments.create(enterCd, empId, r);
                appointments.confirm(enterCd, a.apptId());
                n++;
            }
            empIds.put(e.name(), empId);
            return empNos.get(e.name()) + " · 발령 " + n + "건";
        }

        String heads() {
            int n = 0;
            for (String[] h : DemoDataSet.HEADS) {
                Long dept = deptIds.get(h[0]);
                Long emp = empIds.get(h[1]);
                if (dept != null && emp != null) {
                    n += jdbc.update("UPDATE org_dept_hist SET head_emp_id = ? WHERE enter_cd = ? AND dept_id = ?", emp,
                            enterCd, dept);
                }
            }
            return n + "개 부서";
        }

        String records() {
            int fam = 0;
            int edu = 0;
            int lic = 0;
            LocalDateTime now = LocalDateTime.now(clock);
            for (Emp e : DemoDataSet.EMPS) {
                Long empId = empIds.get(e.name());
                if (empId == null) {
                    continue;
                }
                for (DemoDataSet.Family f : DemoDataSet.family(e)) {
                    fam += jdbc.update("INSERT INTO hr_family (enter_cd, emp_id, relation_code, name, birth_date, live_yn,"
                            + " support_yn, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, empId,
                            f.relation(), f.name(), Date.valueOf(f.birth()), f.live() ? "Y" : "N", f.support() ? "Y" : "N",
                            Timestamp.valueOf(now), Timestamp.valueOf(now));
                }
                for (String[] s : DemoDataSet.education(e)) {
                    edu += jdbc.update("INSERT INTO hr_education (enter_cd, emp_id, school_type_code, school_name, major,"
                            + " enter_ym, grad_ym, graduate_type_code, created_at, updated_at)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?, 'GRADUATED', ?, ?)", enterCd, empId, s[0], s[1],
                            s[2].isEmpty() ? null : s[2], ym(s[3]), ym(s[4]), Timestamp.valueOf(now), Timestamp.valueOf(now));
                }
                for (String[] s : DemoDataSet.licenses(e)) {
                    lic += jdbc.update("INSERT INTO hr_license (enter_cd, emp_id, license_type_code, license_name, issuer,"
                            + " acquired_date, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", enterCd, empId,
                            s[0], s[1], s[2], Date.valueOf(LocalDate.parse(s[3])), Timestamp.valueOf(now), Timestamp.valueOf(now));
                }
            }
            return "가족 " + fam + " · 학력 " + edu + " · 자격 " + lic;
        }

        Date ym(String s) {
            return Date.valueOf(java.time.YearMonth.parse(s).atDay(1));
        }

        boolean itemMissing(String code) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_item WHERE enter_cd = ? AND item_code = ?",
                    Integer.class, enterCd, code);
            return n == null || n == 0;
        }

        boolean sameCalculation(PayItemStore.Row row, SaveRequest request) {
            if (!row.use() || !row.covers(today) || !"PAY".equals(row.itemKind())
                    || !row.calcMethod().equals(request.calcMethod())) {
                return false;
            }
            return "WAGE".equals(row.calcMethod())
                    || ("PREMIUM".equals(row.calcMethod()) && row.premiumKind().equals(request.premiumKind()));
        }

        String payItems() {
            LocalDate from = LocalDate.of(2015, 1, 1);
            List<SaveRequest> items = List.of(
                    new SaveRequest("BASE_PAY", "기본급", "PAY", "TAXABLE", null, true, true, true, true, from, null,
                            "WAGE", null, null, true),
                    new SaveRequest("TITLE_ALLOW", "직책수당", "PAY", "TAXABLE", null, true, true, true, true, from, null,
                            "FIXED", null, null, true),
                    new SaveRequest("MEAL_ALLOW", "식대", "PAY", "NONTAX", "MEAL", false, false, true, true, from, null,
                            "FIXED", null, null, true),
                    new SaveRequest("CAR_ALLOW", "자가운전보조금", "PAY", "NONTAX", "CAR_ALLOWANCE", false, false, true, true,
                            from, null, "FIXED", null, null, true),
                    new SaveRequest("OT_PAY", "연장근로수당", "PAY", "TAXABLE", null, true, false, true, true, from, null,
                            "PREMIUM", null, "OVERTIME_MIN", false),
                    new SaveRequest("NIGHT_PAY", "야간근로수당", "PAY", "TAXABLE", null, true, false, true, true, from, null,
                            "PREMIUM", null, "NIGHT_MIN", false),
                    new SaveRequest("HOLIDAY_PAY", "휴일근로수당", "PAY", "TAXABLE", null, true, false, true, true, from, null,
                            "PREMIUM", null, "HOLIDAY_MIN", false),
                    new SaveRequest("BONUS", "상여금", "PAY", "TAXABLE", null, true, false, true, true, from, null),
                    new SaveRequest("UNION_FEE", "노동조합비", "DEDUCT", null, null, false, false, false, true, from, null),
                    new SaveRequest("CLUB_FEE", "사내 동호회비", "DEDUCT", null, null, false, false, false, true, from, null));
            List<String> added = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            List<String> kinds = jdbc.queryForList("SELECT kind_code FROM payroll_nontax_kind", String.class);
            List<String> missing = new ArrayList<>();
            var existing = payItems.list(user);
            for (SaveRequest r : items) {
                // payroll_demo_seed.sql 등에서 다른 코드로 등록한 임금·가산수당도 한 번만 계산한다.
                if (existing.stream().anyMatch(row -> row.itemCode().equals(r.itemCode()) || sameCalculation(row, r))) {
                    continue;
                }
                if (r.nontaxKind() != null && !kinds.contains(r.nontaxKind())) {
                    missing.add(r.itemName());
                    continue;
                }
                try {
                    payItems.create(user, r);
                    added.add(r.itemName());
                } catch (RuntimeException ex) {
                    failed.add(r.itemName() + "(" + ex.getMessage() + ")");
                }
            }
            return "추가 " + added + (missing.isEmpty() ? "" : " · 비과세 종류 미등록으로 제외 " + missing)
                    + (failed.isEmpty() ? "" : " · 실패 " + failed);
        }

        String payInfo(Emp e) {
            long empId = empIds.get(e.name());
            LocalDate from = e.hire();
            String status = jdbc.queryForObject("SELECT NVL(emp_status, 'ACTIVE') FROM employee WHERE enter_cd = ? AND emp_id = ?",
                    String.class, enterCd, empId);
            if (e.annual() > 0) {
                payInfo.createWage(enterCd, ACTOR, empId, new WageRequest("ANNUAL", e.annual(), from, null, "입사 연봉 계약", null));
            } else {
                payInfo.createWage(enterCd, ACTOR, empId, new WageRequest("HOURLY", e.hourly(), from, null, "입사 시급 계약", null));
            }
            payInfo.createTaxFamily(enterCd, ACTOR, empId, new TaxFamilyRequest(e.familyCount(), e.childCount(), null, from, null));
            int idx = DemoDataSet.EMPS.indexOf(e);
            String[] bank = DemoDataSet.BANKS.get(idx % DemoDataSet.BANKS.size());
            String no = String.format("%03d-%04d-%04d", 100 + idx * 13 % 900, 1000 + idx * 377 % 9000, 2000 + idx * 911 % 8000);
            accounts.create(enterCd, ACTOR, empId, new AccountRequest(bank[0], no, e.name(), from, null));
            long monthly = e.annual() > 0 ? e.annual() / 12 : e.hourly() * e.weeklyMin() / 60 * 4;
            List<String> ins = new ArrayList<>(List.of("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE", "EMPLOYMENT",
                    "INDUSTRIAL_ACCIDENT"));
            for (String k : ins) {
                boolean base = "NATIONAL_PENSION".equals(k) || "HEALTH".equals(k);
                payInfo.createInsurance(user, empId, new InsuranceRequest(k, "ACQUIRED", base ? monthly / 1000 * 1000 : null,
                        from, from, null, "입사 취득"));
            }
            List<String> fixed = new ArrayList<>();
            if (e.hireTitle() != null && !"MEMBER".equals(finalTitle(e))) {
                fixed.add("TITLE_ALLOW");
                payInfo.createFixedItem(user, empId, new FixedItemRequest("TITLE_ALLOW", 300_000L, from, null));
            }
            if (e.annual() > 0 && !itemMissing("MEAL_ALLOW")) {
                payInfo.createFixedItem(user, empId, new FixedItemRequest("MEAL_ALLOW", 200_000L, from, null));
                fixed.add("MEAL_ALLOW");
            }
            if ("SALES".equals(e.family()) && e.annual() > 0 && !itemMissing("CAR_ALLOW")) {
                payInfo.createFixedItem(user, empId, new FixedItemRequest("CAR_ALLOW", 200_000L, from, null));
                fixed.add("CAR_ALLOW");
            }
            return "임금·공제가족·계좌·보험 5종" + (fixed.isEmpty() ? "" : "·고정수당 " + fixed) + ("RETIRED".equals(status) ? " (퇴직자)" : "");
        }

        String finalTitle(Emp e) {
            String t = e.hireTitle();
            for (Event ev : e.events()) {
                if ("TITLE".equals(ev.kind())) {
                    t = ev.value();
                }
            }
            return t;
        }

        String workPatterns() {
            Map<Integer, WorkPatternView> byMinutes = new LinkedHashMap<>();
            Set<String> codes = new HashSet<>();
            for (WorkPatternView p : patterns.list(enterCd)) {
                codes.add(p.patternCode());
                if (p.active() && p.workStartMin() < p.workEndMin()
                        && (p.fullTimeBaseline() || !byMinutes.containsKey(p.weeklyContractMinutes()))) {
                    byMinutes.put(p.weeklyContractMinutes(), p);
                }
            }
            int n = 0;
            for (Emp e : DemoDataSet.EMPS) {
                Long empId = empIds.get(e.name());
                if (empId == null) {
                    continue;
                }
                WorkPatternView pattern = byMinutes.computeIfAbsent(e.weeklyMin(), minutes -> {
                    String base = "DEMO_" + minutes;
                    String code = base;
                    for (int i = 2; !codes.add(code); i++) {
                        code = base + "_" + i;
                    }
                    boolean part = "PART_TIME".equals(e.empType());
                    int start = (part ? 13 : 9) * 60;
                    int rest = part ? 30 : 60;
                    return patterns.create(enterCd, new WorkPatternRequest(code, part ? "데모 오후" : "데모 주간",
                            start, start + minutes / 5 + rest, (part ? 15 : 12) * 60, rest, "WWWWWOH", true, null));
                });
                patterns.assign(enterCd, empId, new AssignRequest(pattern.patternId(), e.hire(), "입사 시 기본 근무유형"), ACTOR);
                assigned.put(empId, pattern);
                n++;
            }
            return n + "명";
        }

        boolean punchable(Emp e) {
            return e.events().stream().noneMatch(ev -> "RETIRE".equals(ev.kind()));
        }

        String punches() {
            Set<LocalDate> holidays = holidayService.holidayDates(enterCd, today.minusDays(PUNCH_DAYS), today);
            int rows = 0;
            for (Emp e : DemoDataSet.EMPS) {
                Long empId = empIds.get(e.name());
                WorkPatternView pattern = assigned.get(empId);
                if (pattern == null || !punchable(e)) {
                    continue;
                }
                int idx = DemoDataSet.EMPS.indexOf(e);
                LocalDate leaveFrom = e.events().stream().filter(ev -> "LEAVE".equals(ev.kind())).map(Event::date)
                        .findFirst().orElse(null);
                for (LocalDate day = today.minusDays(PUNCH_DAYS); day.isBefore(today); day = day.plusDays(1)) {
                    if (day.isBefore(e.hire()) || (leaveFrom != null && !day.isBefore(leaveFrom))
                            || pattern.dayTypes().charAt(day.getDayOfWeek().getValue() - 1) != 'W'
                            || holidays.contains(day)) {
                        continue;
                    }
                    int seed = (int) Math.floorMod(day.toEpochDay() * 31 + idx * 17L, 100L);
                    if (seed < 2) {
                        continue;   // 가끔 결근(기록 없음) — 근태 확인 시연용
                    }
                    int inMin = pattern.workStartMin();
                    int outMin = pattern.workEndMin();
                    if (!"PART_TIME".equals(e.empType())) {
                        inMin = Math.max(0, inMin - 20 + seed % 25 + (seed > 95 ? 25 : 0));
                        outMin = Math.min(1439, outMin + 5 + seed % 20 + (seed % 7 == 0 ? 90 + seed % 60 : 0));
                    }
                    punch(empId, "IN", day, day.atStartOfDay().plusMinutes(inMin));
                    punch(empId, "OUT", day, day.atStartOfDay().plusMinutes(outMin));
                    rows += 2;
                }
            }
            return rows + "건";
        }

        void punch(long empId, String type, LocalDate day, LocalDateTime at) {
            jdbc.update("INSERT INTO attendance_punch (enter_cd, emp_id, punch_type, punched_at, work_date, source, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, 'WEB', ?)", enterCd, empId, type, Timestamp.valueOf(at), Date.valueOf(day), ACTOR);
        }

        String recalc(Emp e) {
            LocalDate from = e.hire().isAfter(today.minusDays(PUNCH_DAYS)) ? e.hire() : today.minusDays(PUNCH_DAYS);
            int n = workHours.recalculate(enterCd, empIds.get(e.name()), from, today.minusDays(1), ACTOR).size();
            return n + "일";
        }

        String forms() {
            List<String> added = new ArrayList<>();
            addForm(added, "DEMO_CONDOLENCE", "경조금 신청", List.of(
                    new Field("kind", "경조 구분", FieldType.SELECT, true, null, null, null,
                            List.of(new Option("WEDDING", "본인 결혼"), new Option("BIRTH", "자녀 출생"),
                                    new Option("FUNERAL", "가족 상")), null, null, null),
                    new Field("date", "경조일", FieldType.DATE, true, null, null, null, null, null, null, null),
                    new Field("amount", "신청 금액", FieldType.MONEY, true, 0L, 1_000_000L, null, null, null, null, null),
                    new Field("note", "비고", FieldType.TEXTAREA, false, null, null, 500, null, null, null, null)));
            addForm(added, "DEMO_EDU", "교육비 지원 신청", List.of(
                    new Field("course", "교육 과정명", FieldType.TEXT, true, null, null, 100, null, null, null, null),
                    new Field("period", "교육 기간", FieldType.DATE_RANGE, true, null, null, null, null, null, null, null),
                    new Field("fee", "교육비", FieldType.MONEY, true, 0L, 3_000_000L, null, null, null, null, null),
                    new Field("reason", "신청 사유", FieldType.TEXTAREA, true, null, null, 1000, null, null, null, null)));
            addForm(added, "DEMO_EQUIP", "업무 장비 신청", List.of(
                    new Field("item", "장비 종류", FieldType.SELECT, true, null, null, null,
                            List.of(new Option("LAPTOP", "노트북"), new Option("MONITOR", "모니터"),
                                    new Option("ETC", "기타")), null, null, null),
                    new Field("qty", "수량", FieldType.NUMBER, true, 1L, 5L, null, null, null, null, null),
                    new Field("reason", "사유", FieldType.TEXTAREA, true, null, null, 500, null, null, null, null)));
            return added.isEmpty() ? "이미 있어요" : "추가 " + added;
        }

        void addForm(List<String> added, String key, String name, List<Field> fields) {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM form_def WHERE enter_cd = ? AND form_key = ?",
                    Integer.class, enterCd, key);
            if (n != null && n > 0) {
                return;
            }
            long id = forms.create(user, new CreateFormRequest(key, name, null)).formId();
            forms.createVersion(user, id, new CreateVersionRequest(today, fields, "NONE"));
            added.add(name);
        }

        /** 결재선이 없는 기본 신청 유형(휴가·연장근로 등)에 '소속 부서장(본인이면 건너뜀)' 1단계 결재선을 오늘부터 건다. 있으면 그대로. */
        String approvalLines() {
            if (approvalService == null || approvalTemplates == null) {
                return "결재 모듈이 없어 건너뜀";
            }
            List<String> added = new ArrayList<>();
            for (ApprovalDtos.RequestTypeView t : approvalService.requestTypes(tenantId, enterCd)) {
                if (t.requestType().startsWith("CUSTOM:")) {
                    continue;
                }
                boolean open = approvalTemplates.list(enterCd, t.requestType()).stream()
                        .anyMatch(v -> v.validTo() == null || v.validTo().isAfter(today));
                if (open) {
                    continue;
                }
                approvalTemplates.create(new ApprovalDtos.TemplateRequest(t.requestType(), today,
                        List.of(new ApprovalDtos.TemplateStepRequest(ApproverKind.DEPT_HEAD, null, true))), user);
                added.add(t.label());
            }
            return added.isEmpty() ? "이미 모두 있어요" : "소속 부서장 1단계 " + added;
        }

        String accounts() {
            if (!enabled()) {
                return "데모 비밀번호가 없어 건너뜀";
            }
            String hash = LoginService.hash(demoPassword);
            List<String> made = new ArrayList<>();
            Timestamp now = Timestamp.valueOf(LocalDateTime.now(clock));
            for (Emp e : DemoDataSet.EMPS) {
                Long empId = empIds.get(e.name());
                if (e.login() == null || empId == null) {
                    continue;
                }
                // 입사 확정 때 생긴 미사용 계정과 안내를 정리해 사원별 유일 제약을 지킨다.
                accountAuto.discardForImportUndo(enterCd, empId);
                Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM app_user WHERE enter_cd = ? AND login_id = ?",
                        Integer.class, enterCd, e.login());
                if (exists != null && exists > 0) {
                    jdbc.update("UPDATE app_user SET emp_id = ? WHERE enter_cd = ? AND login_id = ?", empId, enterCd, e.login());
                } else {
                    jdbc.update("INSERT INTO app_user (enter_cd, login_id, emp_id, active_yn, password_hash, password_changed_at)"
                            + " VALUES (?, ?, ?, 'Y', ?, ?)", enterCd, e.login(), empId, hash, now);
                }
                if (e.role() != null) {
                    jdbc.update("INSERT INTO app_user_role (enter_cd, login_id, role_code) SELECT ?, ?, ? FROM dual"
                            + " WHERE NOT EXISTS (SELECT 1 FROM app_user_role WHERE enter_cd = ? AND login_id = ? AND role_code = ?)",
                            enterCd, e.login(), e.role(), enterCd, e.login(), e.role());
                }
                made.add(e.login() + "(" + e.name() + ")");
            }
            return made + " · 비밀번호는 DEMO_ACCOUNT_PASSWORD";
        }
    }
}
