package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentDtos.LeavePeriodView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.payroll.PayRunStore.Hist;
import com.glassehr.payroll.PayRunStore.Run;
import com.glassehr.payroll.PayRunStore.Target;
import com.glassehr.target.TargetEvaluator;
import com.glassehr.target.TargetRule;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import com.glassehr.workperiod.WorkPeriodService;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여 차수와 단계(#416, docs/payroll-design.md 3장·7.1). 법인은 세션에서만 꺼낸다. 금액·계좌 없음.
 * <ul>
 *   <li>차수 = 귀속월·순번·종류(정기·상여·기타)·지급일·계산 방식·대상자 조건(공통 target 부품). 정기는 귀속월당 하나.</li>
 *   <li>외부 결과 확정은 차수를 만든 뒤 해당 차수의 묶음과 함께 선택한다.</li>
 *   <li>단계 INPUT → CALCULATED → CONFIRMED → PAID(급여 월과 같은 목록). 정기 차수는 급여 월(work_period PAYROLL_MONTH)
 *       단계 진행·되돌리기를 그대로 써서 같이 움직이고({@link PayRunPeriodSync}), 상여·기타는 자기 단계와 이력만 갖는다(D4 1안).</li>
 *   <li>수정·명단 다시 불러오기·삭제는 INPUT 단계에서만. 진행은 PAYROLL_CLOSE, 되돌리기는 PAYROLL_CLOSE_REVERT + 사유.</li>
 *   <li>급여 시작 귀속월(pay_setting) 전 달은 차수를 만들 수 없다(설계 7.1). 정하지 않았으면 먼저 정해야 한다.</li>
 * </ul>
 */
@Service
public class PayRunService {

    static final String REGULAR = "REGULAR";
    static final String BONUS = "BONUS";
    static final String OTHER = "OTHER";
    static final String INTERNAL = "INTERNAL";
    static final String EXTERNAL = "EXTERNAL";
    static final List<String> STAGES = WorkPeriodKind.PAYROLL_MONTH.stages();
    private static final String INPUT = "INPUT";
    private static final int NAME_MAX = 100;
    private static final int REASON_MAX = 500;
    private static final WorkPeriodKind PAY = WorkPeriodKind.PAYROLL_MONTH;

    private final PayRunStore store;
    private final WorkPeriodService workPeriods;
    private final WorkPeriodGuard guard;
    private final TargetEvaluator targets;
    private final EmployeeRepository employees;
    private final AppointmentService appointments;

    private final PayrollInputStore inputs;
    private final PayLedgerService ledger;

    public PayRunService(PayRunStore store, WorkPeriodService workPeriods, WorkPeriodGuard guard,
            TargetEvaluator targets, EmployeeRepository employees, AppointmentService appointments,
            PayrollInputStore inputs, PayLedgerService ledger) {
        this.ledger = ledger;
        this.store = store;
        this.workPeriods = workPeriods;
        this.guard = guard;
        this.targets = targets;
        this.employees = employees;
        this.appointments = appointments;
        this.inputs = inputs;
    }

    /** 만들기·수정 요청. 수정은 payMonth·runKind·calcMode 를 보지 않는다. targetRule 이 null 이면 귀속월 재직자 전체. */
    public record SaveRequest(YearMonth payMonth, String runKind, String runName, LocalDate payDate, String calcMode,
            TargetRule targetRule) {
    }

    public record Setting(YearMonth startMonth) {
    }

    /** 점검 결과 한 줄. level 은 WARN(진행은 막지 않음)·BLOCK(진행 거부). */
    public record Check(String code, String level, String message) {
    }

    public record TargetView(long empId, String empNo, String name, LocalDate hireDate, LocalDate retireDate,
            boolean joined, boolean retired, boolean onLeave) {
    }

    public record RunView(long runId, YearMonth payMonth, int runSeq, String runKind, String runName,
            LocalDate payDate, String calcMode, String stage, List<String> stages, boolean editable,
            TargetRule targetRule, LocalDateTime targetsLoadedAt, int targetCount, List<TargetView> targets,
            List<Check> checks, List<Hist> history, Long externalBatchId) {
    }

    // ---- 급여 시작 귀속월 ----

    @Transactional(readOnly = true)
    public Setting setting(AuthUser user) {
        return new Setting(store.startMonth(user.enterCd()).orElse(null));
    }

    @Transactional
    public Setting saveSetting(AuthUser user, Setting req) {
        if (req == null || req.startMonth() == null) {
            throw PayrollInputException.badRequest("급여 시작 귀속월을 골라 주세요");
        }
        String enterCd = user.enterCd();
        store.lockEnter(enterCd);
        if (store.existsBefore(enterCd, req.startMonth())) {
            throw PayrollInputException.conflict(req.startMonth() + " 전 귀속월에 이미 차수가 있어 시작 월을 늦출 수 없어요");
        }
        store.saveStartMonth(enterCd, req.startMonth(), user.loginId());
        return new Setting(req.startMonth());
    }

    // ---- 차수 ----

    @Transactional(readOnly = true)
    public List<Run> list(AuthUser user, YearMonth from, YearMonth to) {
        if (from.isAfter(to)) {
            throw PayrollInputException.badRequest("조회 시작 월이 끝 월보다 늦어요");
        }
        return store.list(user.enterCd(), from, to);
    }

    @Transactional(readOnly = true)
    public RunView detail(AuthUser user, long runId) {
        return view(user.enterCd(), find(user.enterCd(), runId));
    }

    @Transactional
    public RunView create(AuthUser user, SaveRequest req) {
        String enterCd = user.enterCd();
        if (req == null || req.payMonth() == null) {
            throw PayrollInputException.badRequest("귀속월을 골라 주세요");
        }
        String kind = req.runKind();
        if (!REGULAR.equals(kind) && !BONUS.equals(kind) && !OTHER.equals(kind)) {
            throw PayrollInputException.badRequest("차수 종류는 정기(REGULAR)·상여(BONUS)·기타(OTHER) 중 하나예요");
        }
        String mode = req.calcMode() == null || req.calcMode().isBlank() ? INTERNAL : req.calcMode();
        if (EXTERNAL.equals(mode)) {
            throw PayrollInputException.badRequest("외부 결과 확정은 차수를 만든 뒤 외부 묶음과 함께 골라 주세요");
        }
        if (!INTERNAL.equals(mode)) {
            throw PayrollInputException.badRequest("계산 방식은 우리 계산(INTERNAL)만 고를 수 있어요");
        }
        // 새 차수는 이름을 비우면 귀속월·종류·순번으로 만든다(2026-12-28, 예: 11월 정기 급여 1차)
        String typed = req.runName() == null ? "" : req.runName().strip();
        String name = typed.isEmpty() ? null : name(req);
        LocalDate payDate = payDate(req);
        String rule = ruleJson(enterCd, req.targetRule());
        YearMonth month = req.payMonth();
        // 같은 법인의 차수 만들기·시작 월 변경을 줄 세운다(순번·정기 하나·시작 월 검사).
        store.lockEnter(enterCd);
        YearMonth start = store.startMonth(enterCd).orElseThrow(() -> PayrollInputException.conflict(
                "급여 시작 귀속월을 먼저 정해 주세요"));
        if (month.isBefore(start)) {
            throw PayrollInputException.conflict("급여 시작 귀속월(" + start + ") 전 달은 차수를 만들 수 없어요");
        }
        if (store.openingExists(enterCd, month)) {
            // 기초 데이터(#422)를 넣은 달은 우리 차수와 겹치지 않게 한다(가져오기도 차수가 있는 달을 거부한다).
            throw PayrollInputException.conflict(month + "에 기초 데이터가 있어 차수를 만들 수 없어요. 기초 데이터 묶음을 먼저 되돌려 주세요");
        }
        if (REGULAR.equals(kind) && store.regular(enterCd, month).isPresent()) {
            throw PayrollInputException.conflict(month + " 정기 차수가 이미 있어요");
        }
        // 정기 차수는 급여 월 단계에서 시작한다(함께 움직임). 상여·기타는 INPUT.
        // 급여 월 행을 잠그고 읽어, 근태·급여 마감 화면의 급여 월 진행·되돌리기와 줄 세운다(잠금 순서: 법인 → work_period).
        String stage = REGULAR.equals(kind) ? guard.lockStage(enterCd, PAY, month) : INPUT;
        int seq = store.nextSeq(enterCd, month);
        long id = store.insert(enterCd, new Run(0L, month, seq, kind, name == null ? autoName(month, kind, seq) : name,
                payDate, mode, stage, rule, null), user.loginId());
        Run run = store.find(enterCd, id).orElseThrow();
        if (INPUT.equals(run.stage())) {
            loadTargets(enterCd, run);
        }
        return view(enterCd, store.find(enterCd, id).orElseThrow());
    }

    @Transactional
    public RunView update(AuthUser user, long runId, SaveRequest req) {
        String enterCd = user.enterCd();
        if (req == null) {
            throw PayrollInputException.badRequest("차수 내용을 보내 주세요");
        }
        String name = name(req);
        LocalDate payDate = payDate(req);
        String rule = ruleJson(enterCd, req.targetRule());
        Run run = lockEditable(enterCd, runId);
        store.update(enterCd, runId, name, payDate, rule, user.loginId());
        loadTargets(enterCd, store.find(enterCd, runId).orElseThrow());
        return view(enterCd, store.find(enterCd, run.runId()).orElseThrow());
    }

    @Transactional
    public void delete(AuthUser user, long runId) {
        String enterCd = user.enterCd();
        lockEditable(enterCd, runId);
        if (ledger.everConfirmed(enterCd, runId)) {
            // 확정본(급여대장, #420)은 지우지 않는다(설계 8.3 물리 삭제 없음).
            throw PayrollInputException.conflict("한 번 확정한 차수라 급여대장 확정본을 남기기 위해 지울 수 없어요");
        }
        store.delete(enterCd, runId);
    }

    /** 대상자 명단을 지금 인사 정보로 다시 불러온다(INPUT 단계만). */
    @Transactional
    public RunView reloadTargets(AuthUser user, long runId) {
        String enterCd = user.enterCd();
        Run run = lockEditable(enterCd, runId);
        loadTargets(enterCd, run);
        return view(enterCd, store.find(enterCd, runId).orElseThrow());
    }

    /** 한 단계 진행. from 은 화면이 본 현재 단계(다르면 409). 대상자가 없으면 INPUT 에서 나가지 못한다. */
    @Transactional
    public RunView advance(AuthUser user, long runId, String from) {
        if (!user.has(Permission.PAYROLL_CLOSE)) {
            throw PayrollInputException.forbidden("급여 차수 단계를 진행할 권한이 없어요");
        }
        String enterCd = user.enterCd();
        // 명단 수정(update·다시 불러오기)과 같은 잠금(work_period → pay_run 행)을 잡은 뒤 대상자 유무를 본다.
        Run locked = lockRun(enterCd, runId, "CALCULATED".equals(from));
        requireFrom(locked, from);
        if (INPUT.equals(locked.stage())
                && (locked.targetsLoadedAt() == null || store.targets(enterCd, runId).isEmpty())) {
            throw PayrollInputException.conflict("대상자 명단이 비어 있어 진행할 수 없어요. 명단을 다시 불러와 주세요");
        }
        if ((REGULAR.equals(locked.runKind()) || EXTERNAL.equals(locked.calcMode()))
                && INPUT.equals(locked.stage()) && !store.hasResults(enterCd, runId)) {
            // 계산 단계는 계산 결과가 있어야 한다(2026-12-28: 계산 없이 단계만 넘어가지 않게). 화면의 '계산하기'가 계산 후 진행한다.
            throw PayrollInputException.conflict(EXTERNAL.equals(locked.calcMode())
                    ? "외부 대조 탭에서 묶음을 다시 반영해 주세요" : "아직 계산하지 않았어요. 먼저 계산해 주세요");
        }
        if (REGULAR.equals(locked.runKind())) {
            // 정기 차수 = 급여 월 단계(work_period 잠금·근태 마감 검사·이력). 리스너가 pay_run.stage 를 맞춘다.
            workPeriods.advance(enterCd, PAY, locked.payMonth(), from, user.loginId(), user.empId());
        } else {
            int i = STAGES.indexOf(locked.stage());
            if (i == STAGES.size() - 1) {
                throw PayrollInputException.conflict("이미 마지막 단계(" + locked.stage() + ")예요");
            }
            String next = STAGES.get(i + 1);
            if ("CONFIRMED".equals(next)) {
                // 급여대장 확정 전 점검·확정본 저장(#420). 정기 차수는 PayRunPeriodSync 가 같은 일을 한다.
                ledger.confirm(enterCd, locked, user.loginId());
            }
            store.setStage(enterCd, runId, next, user.loginId());
            store.addHist(enterCd, runId, "ADVANCE", locked.stage(), next, null, user.loginId(), user.empId());
        }
        return view(enterCd, find(enterCd, runId));
    }

    /** 한 단계 되돌리기(공통 5.3): 되돌리기 권한·사유 필수. 지급(PAID)은 되돌리지 않는다(다음 월 소급). */
    @Transactional
    public RunView revert(AuthUser user, long runId, String from, String reason) {
        if (!user.has(Permission.PAYROLL_CLOSE_REVERT)) {
            throw PayrollInputException.forbidden("급여 차수 단계를 되돌릴 권한이 없어요");
        }
        String enterCd = user.enterCd();
        Run run = find(enterCd, runId);
        requireFrom(run, from);
        String why = reason == null ? "" : reason.strip();
        if (why.isEmpty()) {
            throw PayrollInputException.badRequest("되돌리는 사유를 적어 주세요");
        }
        if (why.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("사유는 " + REASON_MAX + "자까지 적을 수 있어요");
        }
        if (REGULAR.equals(run.runKind())) {
            workPeriods.revert(enterCd, PAY, run.payMonth(), from, why, user.loginId(), user.empId());
        } else {
            Run locked = lockCurrent(enterCd, runId, from);
            int i = STAGES.indexOf(locked.stage());
            if (i == 0) {
                throw PayrollInputException.conflict("첫 단계(" + locked.stage() + ")라 되돌릴 수 없어요");
            }
            if ("PAID".equals(locked.stage())) {
                throw PayrollInputException.conflict("지급(PAID)된 차수는 되돌릴 수 없어요. 차이는 다음 월 소급으로 넣어 주세요");
            }
            String prev = STAGES.get(i - 1);
            store.setStage(enterCd, runId, prev, user.loginId());
            store.addHist(enterCd, runId, "REVERT", locked.stage(), prev, why, user.loginId(), user.empId());
        }
        return view(enterCd, find(enterCd, runId));
    }

    // ---- 내부 ----

    private Run find(String enterCd, long runId) {
        return store.find(enterCd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
    }

    /** 행을 잠그고 INPUT 단계인지 본다. 확정(또는 계산) 뒤에는 수정·삭제·다시 불러오기를 거부한다. */
    private Run lockEditable(String enterCd, long runId) {
        Run run = lockRun(enterCd, runId);
        if (!INPUT.equals(run.stage())) {
            throw PayrollInputException.conflict("차수가 " + run.stage()
                    + " 단계라 고칠 수 없어요. 입력(INPUT) 단계로 되돌린 뒤 고쳐 주세요");
        }
        return run;
    }

    private Run lockCurrent(String enterCd, long runId, String from) {
        Run locked = lockRun(enterCd, runId);
        requireFrom(locked, from);
        return locked;
    }

    /**
     * 차수 행을 잠근다. 정기 차수는 먼저 그 귀속월 급여 월(work_period) 행을 잠가 급여 월 단계 변경과도 줄 세운다
     * (잠금 순서 work_period → pay_run, {@link PayRunPeriodSync}와 같다). 종류·귀속월은 바뀌지 않으므로 먼저 읽어도 된다.
     */
    Run lockRun(String enterCd, long runId) {
        return lockRun(enterCd, runId, false);
    }

    private Run lockRun(String enterCd, long runId, boolean confirming) {
        Run run = find(enterCd, runId);
        if (REGULAR.equals(run.runKind())) {
            if (confirming) {
                // WorkPeriodService.advance 호출 전에 이미 월을 잠그므로 여기서부터 법인 잠금이 먼저다.
                guard.lockPayrollBoundary(enterCd);
            }
            guard.lockStage(enterCd, PAY, run.payMonth());
        }
        return store.lock(enterCd, runId)
                .orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
    }

    private static void requireFrom(Run run, String from) {
        if (from == null || from.isBlank()) {
            throw PayrollInputException.badRequest("현재 단계(from)를 보내 주세요");
        }
        if (!run.stage().equals(from)) {
            throw PayrollInputException.conflict("차수 단계가 이미 " + run.stage() + "(으)로 바뀌었어요. 새로 불러온 뒤 다시 시도해 주세요");
        }
    }

    /** 이름을 비운 새 차수의 이름: 귀속월의 월 + 종류 + 순번(예: 11월 정기 급여 1차). */
    static String autoName(YearMonth month, String kind, int seq) {
        String label = REGULAR.equals(kind) ? "정기 급여" : BONUS.equals(kind) ? "상여" : "기타 급여";
        return month.getMonthValue() + "월 " + label + " " + seq + "차";
    }

    private static String name(SaveRequest req) {
        String name = req.runName() == null ? "" : req.runName().strip();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw PayrollInputException.badRequest("차수 이름은 1~" + NAME_MAX + "자로 적어 주세요");
        }
        return name;
    }

    private static LocalDate payDate(SaveRequest req) {
        if (req.payDate() == null) {
            throw PayrollInputException.badRequest("지급일을 골라 주세요");
        }
        return req.payDate();
    }

    private String ruleJson(String enterCd, TargetRule rule) {
        return rule == null ? null : targets.toJson(enterCd, rule);
    }

    /**
     * 귀속월 대상자 명단을 만든다. 귀속월과 재직 기간이 겹치는 사원(월 중 입·퇴사 포함) 가운데 대상자 조건에 맞는 사람.
     * 조건은 귀속월 말일에 보고, 월 중 퇴사자는 마지막 재직일(퇴사일 전날, 입사일보다 이르면 입사일)에 본다.
     * 입사·퇴사·휴직(귀속월과 겹치는 휴직 기간)은 표시만 한다(일할 계산은 계산 이슈, 설계 4.3 D5).
     */
    static final int LEAVE_NAMES_MAX = 10;

    private void loadTargets(String enterCd, Run run) {
        YearMonth month = run.payMonth();
        LocalDate first = month.atDay(1);
        LocalDate last = month.atEndOfMonth();
        // 정기 차수에는 이월 연차 수당, 신청서 승인 지급·취소 정산 또는 보험료 정산이 있는 과거 퇴직자도 같은 대상자 조건으로 선별한다.
        Set<Long> carry = REGULAR.equals(run.runKind()) ? inputs.list(enterCd, month, null, false).stream()
                .filter(r -> PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY.name().equals(r.itemCode())
                        || PayrollInputStore.isCarryRequest(r)
                        || PayrollInputItem.of(r.itemCode()).map(PayrollInputItem::settledInsurance).isPresent())
                .map(PayrollInputStore.Row::empId).collect(Collectors.toSet()) : Set.of();
        Map<Long, Employee> inMonth = employees.findByEnterCdOrderByEmpNoAsc(enterCd).stream()
                .filter(e -> e.getHireDate() != null && !e.getHireDate().isAfter(last)
                        && (e.getRetireDate() == null || !e.getRetireDate().isBefore(first)
                                || carry.contains(e.getEmpId())))
                .collect(Collectors.toMap(Employee::getEmpId, Function.identity(), (a, b) -> a,
                        java.util.LinkedHashMap::new));
        Set<Long> picked = new LinkedHashSet<>();
        if (run.targetRule() == null) {
            picked.addAll(inMonth.keySet());
        } else {
            TargetRule rule = targets.fromJson(run.targetRule());
            Set<Long> atEnd = new HashSet<>(targets.targets(enterCd, rule, last));
            for (Employee e : inMonth.values()) {
                LocalDate retire = e.getRetireDate();
                boolean hit;
                if (retire != null && !retire.isAfter(last)) {
                    LocalDate lastWorking = retire.minusDays(1).isBefore(e.getHireDate()) ? e.getHireDate()
                            : retire.minusDays(1);
                    hit = targets.matches(enterCd, e.getEmpId(), rule, lastWorking);
                } else {
                    hit = atEnd.contains(e.getEmpId());
                }
                if (hit) {
                    picked.add(e.getEmpId());
                }
            }
        }
        Set<Long> onLeave = appointments.leavePeriods(enterCd, first, last).stream().map(LeavePeriodView::empId)
                .collect(Collectors.toSet());
        List<Target> list = new ArrayList<>();
        for (Long id : picked) {
            Employee e = inMonth.get(id);
            LocalDate retire = e.getRetireDate();
            list.add(new Target(id, e.getHireDate(), retire, !e.getHireDate().isBefore(first),
                    retire != null && !retire.isBefore(first) && !retire.isAfter(last), onLeave.contains(id)));
        }
        store.replaceTargets(enterCd, run.runId(), list);
    }

    private RunView view(String enterCd, Run run) {
        List<Target> rows = store.targets(enterCd, run.runId());
        Map<Long, Employee> emps = rows.isEmpty() ? Map.of()
                : employees.findByEnterCdOrderByEmpNoAsc(enterCd).stream()
                        .collect(Collectors.toMap(Employee::getEmpId, Function.identity(), (a, b) -> a));
        List<TargetView> views = rows.stream().map(t -> {
            Employee e = emps.get(t.empId());
            return new TargetView(t.empId(), e == null ? null : e.getEmpNo(), e == null ? null : e.getName(),
                    t.hireDate(), t.retireDate(), t.joined(), t.retired(), t.onLeave());
        }).toList();
        TargetRule rule = run.targetRule() == null ? null : targets.fromJson(run.targetRule());
        return new RunView(run.runId(), run.payMonth(), run.runSeq(), run.runKind(), run.runName(), run.payDate(),
                run.calcMode(), run.stage(), STAGES, INPUT.equals(run.stage()), rule, run.targetsLoadedAt(),
                views.size(), views, checks(enterCd, run, rows, views), history(enterCd, run),
                EXTERNAL.equals(run.calcMode()) ? store.externalBatch(enterCd, run.runId()) : null);
    }

    /** 단계 이력(최근 순). 정기 차수는 급여 월(work_period_hist) 이력, 상여·기타는 pay_run_hist. */
    private List<Hist> history(String enterCd, Run run) {
        if (!REGULAR.equals(run.runKind())) {
            return store.history(enterCd, run.runId());
        }
        List<Hist> out = new ArrayList<>(workPeriods.history(enterCd, PAY, run.payMonth()).stream()
                .map(h -> new Hist(h.action(), h.fromStage(), h.toStage(), h.reason(), h.actorLoginId(), h.actedAt()))
                .toList());
        java.util.Collections.reverse(out);
        return out;
    }

    /** 점검에 보일 휴직자: 이름(사번, 귀속월과 겹치는 휴직 기간). 많으면 앞 10명과 '외 N명'(2026-12-27 사용자 요청). */
    private String leaveNames(Map<Long, List<LeavePeriodView>> periods, List<TargetView> onLeave) {
        List<String> names = new ArrayList<>();
        for (TargetView t : onLeave.subList(0, Math.min(LEAVE_NAMES_MAX, onLeave.size()))) {
            String span = periods.getOrDefault(t.empId(), List.of()).stream().map(p -> {
                LocalDate end = p.endDate() != null ? p.endDate() : p.plannedEndDate();
                return p.startDate() + "~" + (end == null ? "" : end.toString());
            }).collect(Collectors.joining(", "));
            names.add((t.name() == null ? "사원 " + t.empId() : t.name()) + "(" + (t.empNo() == null ? "" : t.empNo() + ", ")
                    + span + ")");
        }
        String text = String.join(", ", names);
        return onLeave.size() > LEAVE_NAMES_MAX ? text + " 외 " + (onLeave.size() - LEAVE_NAMES_MAX) + "명" : text;
    }

    /**
     * 빠진 정보 점검. 근태를 구독한 고객사는 그 귀속월 근태 월이 마감(CLOSED)되지 않았으면 경고한다(정기 차수 계산은
     * 급여 월 진행이 막는다). 사원 급여 정보·지급 계좌 점검은 그 테이블(설계 2장) 이슈 뒤에 더한다.
     */
    private List<Check> checks(String enterCd, Run run, List<Target> rows, List<TargetView> views) {
        List<Check> out = new ArrayList<>();
        if (run.targetsLoadedAt() == null || rows.isEmpty()) {
            out.add(new Check("NO_TARGETS", "BLOCK", "대상자 명단이 비어 있어요"));
        }
        if (workPeriods.attendanceLinked(enterCd, run.payMonth())) {
            String att = guard.stage(enterCd, WorkPeriodKind.ATTENDANCE_MONTH, run.payMonth());
            if (!"CLOSED".equals(att)) {
                out.add(new Check("ATTENDANCE_OPEN", REGULAR.equals(run.runKind()) ? "BLOCK" : "WARN",
                        run.payMonth() + " 근태 월이 아직 마감되지 않았어요(" + att + ")"));
            }
        }
        if (!INPUT.equals(run.stage())) out.addAll(store.settlementChecks(enterCd, run.runId()));
        List<TargetView> onLeave = views.stream().filter(TargetView::onLeave).toList();
        if (!onLeave.isEmpty()) {
            YearMonth month = run.payMonth();
            Map<Long, List<LeavePeriodView>> periods = appointments.leavePeriods(enterCd, month.atDay(1), month.atEndOfMonth())
                    .stream().collect(Collectors.groupingBy(LeavePeriodView::empId));
            out.add(new Check("ON_LEAVE", "WARN", "휴직 기간이 겹치는 대상자가 " + onLeave.size() + "명 있어요: "
                    + leaveNames(periods, onLeave)));
            if (!INPUT.equals(run.stage())) {
                var charges = store.leaveCharges(enterCd, run.runId(), month).stream()
                        .collect(Collectors.groupingBy(PayRunStore.LeaveCharge::insurance,
                                Collectors.groupingBy(PayRunStore.LeaveCharge::empId)));
                charges.forEach((insurance, byEmp) -> {
                    long count = byEmp.entrySet().stream().filter(entry -> missingLeaveCoverage(month,
                            periods.getOrDefault(entry.getKey(), List.of()), entry.getValue())).count();
                    if (count > 0) {
                        out.add(new Check("LEAVE_CHARGED_" + insurance, "WARN",
                                SocialInsuranceCalculator.Kind.valueOf(insurance).label() + " 휴직 처리가 없는 기간이 있는데 보험료가 공제된 대상자가 "
                                        + count + "명 있어요"));
                    }
                });
            }
        }
        return out;
    }

    private static boolean missingLeaveCoverage(YearMonth month, List<LeavePeriodView> periods,
            List<PayRunStore.LeaveCharge> charges) {
        for (LeavePeriodView period : periods) {
            LocalDate end = period.endDate() != null ? period.endDate() : period.plannedEndDate();
            LocalDate first = period.startDate().isBefore(month.atDay(1)) ? month.atDay(1) : period.startDate();
            LocalDate last = end == null || end.isAfter(month.atEndOfMonth()) ? month.atEndOfMonth() : end;
            if (!first.isAfter(last) && first.datesUntil(last.plusDays(1))
                    .anyMatch(day -> charges.stream().noneMatch(row -> row.covers(day)))) {
                return true;
            }
        }
        return false;
    }
}
