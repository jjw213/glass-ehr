package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.payroll.InsuranceLedgerStore.DeptCc;
import com.glassehr.payroll.PayJournalStore.Candidate;
import com.glassehr.payroll.PayJournalStore.JLine;
import com.glassehr.payroll.PayJournalStore.Journal;
import com.glassehr.payroll.PayJournalStore.Rule;
import com.glassehr.payroll.PayJournalStore.Setting;
import com.glassehr.payroll.PayLedgerStore.Emp;
import com.glassehr.payroll.PayLedgerStore.Head;
import com.glassehr.payroll.PayLedgerStore.Line;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급·상여 전표 기준과 분개 생성·검증(V180, #515). 회사 회계 정책이라 법정 수치가 없다. 고객사별 ERP 파일 형식은 규격을 확보한 뒤
 * 별도 이슈로 하고, 여기서는 공통 엑셀만 내보낸다.
 * <ul>
 *   <li>기준: 확정 대장 항목(PAY 지급·DEDUCT 공제·EMPLOYER 회사 부담, 실지급액은 NET/NET) → 차변·대변 계정과목과 집계 단위
 *       (법인 전체·사업장·코스트센터), 적용 기간. PAY 는 차변만, DEDUCT·NET 은 대변만, EMPLOYER 는 차변(비용)·대변(미지급) 둘 다.
 *       같은 항목 기준끼리 기간이 겹치면 409. 기준을 바꿔도 이미 생성한 전표는 생성 당시 값 그대로다.</li>
 *   <li>구분 기본 기준(2027-01-03): 항목 코드 '*' 기준은 그 구분(지급·공제·회사 부담)의 모든 항목에 쓰고, 항목별 기준이 있으면 그것이
 *       우선한다. 항목마다 따로 등록하지 않아도 되고 새 항목이 생겨도 미매핑이 나지 않는다.</li>
 *   <li>회사 부담 포함 여부(법인 설정, V183): EXCLUDE 면 회사 부담 항목은 분개·기준 요구·합계 대사에서 뺀다(공단 납부 때 따로 처리).</li>
 *   <li>생성: 확정 이후 차수의 마지막 확정본만. 기준일은 차수 지급일. 분개 라인은 (차대, 계정, 집계 단위)별 합계다(2027-01-03: 같은 계정은
 *       항목·구분이 달라도 한 줄, 합친 항목 이름은 항목 이름 칸에 남김). 금액 부호는 대장 그대로 둔다(음수 지급은 음수 차변). 원 정수
 *       합산만 한다.</li>
 *   <li>검증(하나라도 있으면 생성 거부): 미매핑 항목, 코스트센터 없는 부서, 항목 구분별 합계 ≠ 확정 대장 합계(지급·공제·실지급·회사 부담),
 *       차변 합계 ≠ 대변 합계.</li>
 *   <li>이력: 차수마다 생성 순번. 생성된 전표가 있으면 사유를 적어야 재생성(앞 전표는 '재생성' 사유로 취소 처리, 지우지 않음). 취소도 사유
 *       필수.</li>
 *   <li>금액 조회·내보내기는 급여 권한 + 개인정보 조회 로그(대장 사원마다, 집계 단위에 한 사람만 있으면 개인 급여가 드러나므로).</li>
 * </ul>
 */
@Service
public class PayJournalService {

    static final String PAY = PayLedgerService.PAY;
    static final String DEDUCT = PayLedgerService.DEDUCT;
    static final String EMPLOYER = PayLedgerService.EMPLOYER;
    static final String NET = "NET";
    /** 구분 기본 기준의 항목 코드: 그 구분에 따로 정한 기준이 없는 항목은 이 기준을 쓴다(2027-01-03). */
    static final String ANY = "*";
    /** 여러 구분이 한 계정으로 합쳐진 전표 줄의 구분. */
    static final String MIX = "MIX";
    static final int ITEM_NAME_MAX = 100;
    static final Set<String> KINDS = Set.of(PAY, DEDUCT, EMPLOYER, NET);
    static final Set<String> UNITS = Set.of("ENTER", "SITE", "COST");
    static final String GENERATED = "GENERATED";
    static final int CODE_MAX = 30;
    static final int NAME_MAX = 100;
    static final int REASON_MIN = 2;
    static final int REASON_MAX = 200;
    private static final Pattern ACCOUNT = Pattern.compile("[A-Za-z0-9._-]+");
    private static final Pattern ITEM = Pattern.compile("[A-Z][A-Z0-9_.]*");

    public record SaveRequest(String kind, String itemCode, String debitAccount, String debitName,
            String creditAccount, String creditName, String unit, LocalDate effectiveFrom, LocalDate effectiveTo) {
    }

    public record ReasonRequest(String reason) {
    }

    public record Overview(List<Rule> rules, List<Candidate> candidates, Setting setting) {
    }

    /** 검증 문제. code = UNMAPPED·NO_COST_CENTER·LEDGER_MISMATCH·UNBALANCED. */
    public record Issue(String code, String message) {
    }

    /** 분개 초안(저장 전). */
    public record Draft(List<JLine> lines, long debitTotal, long creditTotal, List<Issue> issues) {
        public boolean ok() {
            return issues.isEmpty();
        }
    }

    /** 차수 화면: 지금 확정본으로 만든 초안, 생성 이력, 생성된 전표의 라인. */
    public record View(int confirmNo, LocalDate payDate, Setting setting, Draft draft, List<Journal> history,
            List<JLine> activeLines, boolean activeStale) {
    }

    private final PayRunStore runs;
    private final PayLedgerStore ledger;
    private final PayJournalStore store;
    private final InsuranceLedgerStore org;
    private final PrivacyAccessLogger logs;

    public PayJournalService(PayRunStore runs, PayLedgerStore ledger, PayJournalStore store, InsuranceLedgerStore org,
            PrivacyAccessLogger logs) {
        this.runs = runs;
        this.ledger = ledger;
        this.store = store;
        this.org = org;
        this.logs = logs;
    }

    // ---- 기준 ----

    @Transactional(readOnly = true)
    public Overview overview(AuthUser user) {
        String cd = user.enterCd();
        List<Candidate> candidates = new ArrayList<>(store.candidates(cd));
        candidates.add(new Candidate(NET, NET, "실지급액"));
        return new Overview(store.rules(cd), candidates, store.setting(cd));
    }

    @Transactional
    public Rule create(AuthUser user, SaveRequest req) {
        String cd = user.enterCd();
        store.lockEnter(cd);
        Rule r = validate(cd, 0L, req);
        long id = store.insertRule(cd, r, user.loginId());
        return store.rule(cd, id).orElseThrow();
    }

    @Transactional
    public Rule update(AuthUser user, long ruleId, SaveRequest req) {
        String cd = user.enterCd();
        store.lockEnter(cd);
        store.rule(cd, ruleId).orElseThrow(() -> PayrollInputException.notFound("전표 기준을 찾을 수 없어요"));
        Rule r = validate(cd, ruleId, req);
        store.updateRule(cd, r, user.loginId());
        return store.rule(cd, ruleId).orElseThrow();
    }

    @Transactional
    public void delete(AuthUser user, long ruleId) {
        if (store.deleteRule(user.enterCd(), ruleId) == 0) {
            throw PayrollInputException.notFound("전표 기준을 찾을 수 없어요");
        }
    }

    @Transactional
    public Setting saveSetting(AuthUser user, Setting req) {
        String mode = req == null || req.employerMode() == null ? "INCLUDE" : req.employerMode().strip();
        if (!"INCLUDE".equals(mode) && !"EXCLUDE".equals(mode)) {
            throw PayrollInputException.badRequest("회사 부담분은 '급여 전표에 포함' 또는 '빼기' 중에서 골라 주세요");
        }
        Setting s = new Setting(code(req == null ? null : req.accountingUnit(), "회계단위 코드", false),
                code(req == null ? null : req.vendorCode(), "거래처 코드", false), mode);
        store.saveSetting(user.enterCd(), s, user.loginId());
        return store.setting(user.enterCd());
    }

    Rule validate(String cd, long ruleId, SaveRequest req) {
        if (req == null) throw PayrollInputException.badRequest("전표 기준을 보내 주세요");
        String kind = req.kind() == null ? "" : req.kind().strip();
        if (!KINDS.contains(kind)) throw PayrollInputException.badRequest("항목 구분은 지급·공제·회사 부담·실지급액 중에서 골라 주세요");
        String item = req.itemCode() == null ? "" : req.itemCode().strip();
        if (NET.equals(kind) ? !NET.equals(item) : !ANY.equals(item) && (item.length() > 50 || !ITEM.matcher(item).matches())) {
            throw PayrollInputException.badRequest("급여항목 코드를 골라 주세요");
        }
        String debit = code(req.debitAccount(), "차변 계정과목", false);
        String credit = code(req.creditAccount(), "대변 계정과목", false);
        boolean needDebit = PAY.equals(kind) || EMPLOYER.equals(kind);
        boolean needCredit = !PAY.equals(kind);
        if (needDebit != (debit != null) || needCredit != (credit != null)) {
            throw PayrollInputException.badRequest(switch (kind) {
                case PAY -> "지급 항목은 차변 계정과목만 넣어 주세요";
                case EMPLOYER -> "회사 부담 항목은 차변(비용)·대변(미지급) 계정과목을 모두 넣어 주세요";
                default -> "공제·실지급액은 대변 계정과목만 넣어 주세요";
            });
        }
        String unit = req.unit() == null ? "" : req.unit().strip();
        if (!UNITS.contains(unit)) throw PayrollInputException.badRequest("집계 단위는 법인 전체·사업장·코스트센터 중에서 골라 주세요");
        if (req.effectiveFrom() == null) throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        if (req.effectiveTo() != null && req.effectiveTo().isBefore(req.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 종료일은 시작일보다 앞일 수 없어요");
        }
        Rule row = new Rule(ruleId, kind, item, debit, debit == null ? null : name(req.debitName()), credit,
                credit == null ? null : name(req.creditName()), unit, req.effectiveFrom(), req.effectiveTo());
        for (Rule other : store.rules(cd)) {
            if (other.ruleId() != ruleId && other.kind().equals(kind) && other.itemCode().equals(item)
                    && other.overlaps(row.effectiveFrom(), row.effectiveTo())) {
                throw PayrollInputException.conflict((ANY.equals(item) ? "같은 구분 기본 기준" : "같은 항목")
                        + "에 기간이 겹치는 전표 기준이 있어요 (" + other.effectiveFrom() + "부터)");
            }
        }
        return row;
    }

    private static String code(String raw, String label, boolean required) {
        String v = raw == null || raw.isBlank() ? null : raw.strip();
        if (v == null) {
            if (required) throw PayrollInputException.badRequest(label + "를 넣어 주세요");
            return null;
        }
        if (v.length() > CODE_MAX || !ACCOUNT.matcher(v).matches()) {
            throw PayrollInputException.badRequest(label + "는 영문·숫자·점·밑줄·하이픈 " + CODE_MAX + "자까지 써 주세요");
        }
        return v;
    }

    private static String name(String raw) {
        String v = raw == null || raw.isBlank() ? null : raw.strip();
        if (v != null && v.length() > NAME_MAX) {
            throw PayrollInputException.badRequest("계정 이름은 " + NAME_MAX + "자까지 써 주세요");
        }
        return v;
    }

    // ---- 분개 만들기 (순수 계산) ----

    private record Key(String side, String account, String unitType, String unitCode) {}

    /** 합친 줄: 계정 이름은 먼저 나온 이름, kinds·items 는 합쳐진 구분·항목(코드 → 이름, 나온 순서). */
    private record Acc(String accountName, String unitName, Set<String> kinds, Map<String, String> items, long amount) {}

    private static void add(Map<Key, Acc> acc, Key key, String accountName, String unitName, Line l) {
        Acc a = acc.get(key);
        Set<String> kinds = a == null ? new java.util.LinkedHashSet<>() : a.kinds();
        Map<String, String> items = a == null ? new LinkedHashMap<>() : a.items();
        kinds.add(l.kind());
        items.putIfAbsent(l.kind() + "/" + l.itemCode(), l.itemName() == null ? l.itemCode() : l.itemName());
        acc.put(key, new Acc(a == null || a.accountName() == null ? accountName : a.accountName(), a == null ? unitName : a.unitName(),
                kinds, items, a == null ? l.amount() : Math.addExact(a.amount(), l.amount())));
    }

    /** 합친 항목 이름: '기본급·직책수당' 처럼 잇고 칸 길이를 넘으면 '… 외 N건'. */
    static String itemNames(java.util.Collection<String> names) {
        List<String> list = List.copyOf(new java.util.LinkedHashSet<>(names));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            String next = (i == 0 ? "" : "·") + list.get(i);
            String rest = " 외 " + (list.size() - i) + "건";
            if (sb.length() + next.length() + (i == list.size() - 1 ? 0 : rest.length()) > ITEM_NAME_MAX) {
                return sb + rest;
            }
            sb.append(next);
        }
        return sb.toString();
    }

    /**
     * 확정본으로 분개 초안을 만든다. rules 는 지급일에 유효한 기준, costCenters 는 지급일 기준 부서 → 코스트센터.
     * 0원 줄은 분개하지 않는다.
     */
    static Draft build(Head head, List<Emp> emps, List<Line> lines, List<Rule> rules, Map<Long, DeptCc> costCenters) {
        return build(head, emps, lines, rules, costCenters, true);
    }

    /** includeEmployer=false 면 회사 부담 항목을 분개·미매핑·합계 대사에서 뺀다(법인 설정 EXCLUDE). */
    static Draft build(Head head, List<Emp> emps, List<Line> lines, List<Rule> rules, Map<Long, DeptCc> costCenters,
            boolean includeEmployer) {
        Map<String, Rule> byItem = new LinkedHashMap<>();
        for (Rule r : rules) {
            if (r.covers(head.payDate())) byItem.put(r.kind() + "/" + r.itemCode(), r);
        }
        Map<Long, Emp> empById = new LinkedHashMap<>();
        emps.forEach(e -> empById.put(e.empId(), e));
        List<Line> sources = new ArrayList<>(includeEmployer ? lines
                : lines.stream().filter(l -> !EMPLOYER.equals(l.kind())).toList());
        for (Emp e : emps) sources.add(new Line(e.empId(), NET, NET, "실지급액", e.net(), null, null));

        Map<Key, Acc> acc = new LinkedHashMap<>();
        Map<String, Long> kindTotals = new LinkedHashMap<>();
        Map<String, Long> unmapped = new LinkedHashMap<>();
        Map<String, String> unmappedNames = new LinkedHashMap<>();
        Map<String, String> noCostCenter = new LinkedHashMap<>();
        for (Line l : sources) {
            kindTotals.merge(l.kind(), l.amount(), Math::addExact);
            if (l.amount() == 0) continue;
            String itemKey = l.kind() + "/" + l.itemCode();
            Rule r = byItem.getOrDefault(itemKey, byItem.get(l.kind() + "/" + ANY));
            if (r == null) {
                unmapped.merge(itemKey, l.amount(), Math::addExact);
                unmappedNames.putIfAbsent(itemKey, l.itemName());
                continue;
            }
            Emp e = empById.get(l.empId());
            String unitCode;
            String unitName;
            switch (r.unit()) {
                case "SITE" -> {
                    unitCode = e == null ? null : e.siteCode();
                    unitName = e == null || e.siteName() == null ? "(사업장 없음)" : e.siteName();
                }
                case "COST" -> {
                    DeptCc cc = e == null || e.deptId() == null ? null : costCenters.get(e.deptId());
                    if (cc == null) {
                        String dept = e == null || e.deptName() == null ? "(부서 없음)" : e.deptName();
                        noCostCenter.putIfAbsent(dept, itemKey);
                        continue;
                    }
                    unitCode = cc.code();
                    unitName = cc.name();
                }
                default -> {
                    unitCode = null;
                    unitName = "법인 전체";
                }
            }
            if (r.debitAccount() != null) {
                add(acc, new Key("D", r.debitAccount(), r.unit(), unitCode), r.debitName(), unitName, l);
            }
            if (r.creditAccount() != null) {
                add(acc, new Key("C", r.creditAccount(), r.unit(), unitCode), r.creditName(), unitName, l);
            }
        }

        List<JLine> out = new ArrayList<>();
        long debit = 0;
        long credit = 0;
        int no = 1;
        // 차변 먼저, 그다음 대변. 같은 쪽 안에서는 계정·단위 순.
        List<Map.Entry<Key, Acc>> sorted = acc.entrySet().stream().sorted((x, y) -> {
            Key a = x.getKey();
            Key b = y.getKey();
            int c = b.side().compareTo(a.side()); // D > C 이므로 역순
            if (c == 0) c = a.account().compareTo(b.account());
            if (c == 0) c = String.valueOf(a.unitCode()).compareTo(String.valueOf(b.unitCode()));
            return c;
        }).toList();
        for (var en : sorted) {
            Key k = en.getKey();
            Acc a = en.getValue();
            if (a.amount() == 0) continue;
            String kind = a.kinds().size() == 1 ? a.kinds().iterator().next() : MIX;
            String item = a.items().size() == 1 ? a.items().keySet().iterator().next().split("/", 2)[1] : ANY;
            out.add(new JLine(no++, k.side(), k.account(), a.accountName(), k.unitType(), k.unitCode(), a.unitName(),
                    kind, item, itemNames(a.items().values()), a.amount()));
            if ("D".equals(k.side())) debit = Math.addExact(debit, a.amount());
            else credit = Math.addExact(credit, a.amount());
        }

        List<Issue> issues = new ArrayList<>();
        unmapped.forEach((key, amount) -> issues.add(new Issue("UNMAPPED", "전표 기준이 없는 항목: " + kindLabel(key)
                + " " + key.substring(key.indexOf('/') + 1) + " " + Optional.ofNullable(unmappedNames.get(key)).orElse(""))));
        noCostCenter.forEach((dept, key) -> issues.add(new Issue("NO_COST_CENTER",
                "코스트센터가 지정되지 않은 부서: " + dept + " (지급일 기준 부서 이력)")));
        checkTotal(issues, "지급", kindTotals.getOrDefault(PAY, 0L), head.grossTotal());
        checkTotal(issues, "공제", kindTotals.getOrDefault(DEDUCT, 0L), head.deductionTotal());
        checkTotal(issues, "실지급", kindTotals.getOrDefault(NET, 0L), head.netTotal());
        if (includeEmployer) {
            checkTotal(issues, "회사 부담", kindTotals.getOrDefault(EMPLOYER, 0L), head.employerTotal());
        }
        if (emps.size() != head.empCount()) {
            issues.add(new Issue("LEDGER_MISMATCH", "대장 인원이 확정본 머리와 달라요"));
        }
        if (debit != credit) {
            issues.add(new Issue("UNBALANCED", "차변 합계와 대변 합계가 달라요"));
        }
        return new Draft(out, debit, credit, issues);
    }

    private static void checkTotal(List<Issue> issues, String label, long lines, long head) {
        if (lines != head) {
            issues.add(new Issue("LEDGER_MISMATCH", label + " 항목 합계가 확정 급여대장 " + label + " 합계와 달라요"));
        }
    }

    private static String kindLabel(String key) {
        return switch (key.substring(0, key.indexOf('/'))) {
            case PAY -> "[지급]";
            case DEDUCT -> "[공제]";
            case EMPLOYER -> "[회사 부담]";
            default -> "[실지급]";
        };
    }

    // ---- 차수별 생성·취소 ----

    private record Loaded(Head head, List<Emp> emps, Draft draft) {}

    private Loaded load(String cd, long runId, boolean lock) {
        var run = (lock ? runs.lock(cd, runId) : runs.find(cd, runId))
                .orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        if (!PayLedgerService.finalStage(run)) throw PayrollInputException.conflict("확정 이후 차수만 전표를 만들 수 있어요");
        Head head = ledger.latest(cd, runId).orElseThrow(() -> PayrollInputException.conflict("확정본이 없어요"));
        List<Emp> emps = ledger.emps(cd, runId, head.confirmNo());
        Draft draft = build(head, emps, ledger.lines(cd, runId, head.confirmNo()), store.rulesOn(cd, head.payDate()),
                org.deptCostCenters(cd, head.payDate()), store.setting(cd).includeEmployer());
        return new Loaded(head, emps, draft);
    }

    @Transactional(readOnly = true)
    public View view(AuthUser user, long runId, String path) {
        String cd = user.enterCd();
        Loaded l = load(cd, runId, false);
        List<Journal> history = store.journals(cd, runId);
        Optional<Journal> active = history.stream().filter(j -> GENERATED.equals(j.status())).findFirst();
        View v = new View(l.head().confirmNo(), l.head().payDate(), store.setting(cd), l.draft(), history,
                active.map(j -> store.lines(cd, runId, j.generation())).orElse(List.of()),
                active.map(j -> j.confirmNo() != l.head().confirmNo()).orElse(false));
        // 취소 이력도 금액을 반환하므로 초안과 다른 확정본은 각각 한 번씩 포함한다.
        List<Emp> viewed = new ArrayList<>(l.emps());
        history.stream().map(Journal::confirmNo).distinct().filter(no -> no != l.head().confirmNo())
                .forEach(no -> viewed.addAll(ledger.emps(cd, runId, no)));
        logPay(user, viewed, PrivacyAccessLog.Action.VIEW, path);
        return v;
    }

    /** 생성(생성된 전표가 있으면 사유를 적어야 재생성). 검증 문제가 있으면 409. */
    @Transactional
    public Journal generate(AuthUser user, long runId, ReasonRequest req, String path) {
        String cd = user.enterCd();
        Loaded l = load(cd, runId, true);
        String reason = req == null || req.reason() == null || req.reason().isBlank() ? null : req.reason().strip();
        if (reason != null && reason.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("사유는 " + REASON_MAX + "자까지 써 주세요");
        }
        if (!l.draft().ok()) {
            throw PayrollInputException.conflict("전표 검증에서 막는 항목이 있어 만들 수 없어요: "
                    + l.draft().issues().stream().map(Issue::message).collect(Collectors.joining(" / ")));
        }
        List<Journal> history = store.journals(cd, runId);
        Optional<Journal> active = history.stream().filter(j -> GENERATED.equals(j.status())).findFirst();
        if (active.isPresent()) {
            if (reason == null || reason.length() < REASON_MIN) {
                throw PayrollInputException.conflict("이미 생성된 전표가 있어요. 재생성 사유를 " + REASON_MIN + "자 이상 적어 주세요");
            }
            store.cancel(cd, runId, active.get().generation(), user.loginId(), cut("재생성: " + reason));
        }
        int generation = history.isEmpty() ? 1 : history.get(0).generation() + 1;
        Setting s = store.setting(cd);
        Journal j = new Journal(runId, generation, l.head().confirmNo(), GENERATED, l.head().payDate(),
                s.accountingUnit(), s.vendorCode(), l.draft().debitTotal(), l.draft().creditTotal(),
                l.draft().lines().size(), reason, user.loginId(), null, null, null, null);
        store.insert(cd, j, l.draft().lines());
        Journal generated = store.journal(cd, runId, generation).orElseThrow();
        logPay(user, l.emps(), PrivacyAccessLog.Action.VIEW, path);
        return generated;
    }

    @Transactional
    public Journal cancel(AuthUser user, long runId, int generation, ReasonRequest req, String path) {
        String cd = user.enterCd();
        runs.lock(cd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        String reason = req == null || req.reason() == null ? "" : req.reason().strip();
        if (reason.length() < REASON_MIN || reason.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("취소 사유를 " + REASON_MIN + "~" + REASON_MAX + "자로 적어 주세요");
        }
        Journal j = store.journal(cd, runId, generation)
                .orElseThrow(() -> PayrollInputException.notFound("전표를 찾을 수 없어요"));
        if (!GENERATED.equals(j.status()) || store.cancel(cd, runId, generation, user.loginId(), reason) == 0) {
            throw PayrollInputException.conflict("이미 취소된 전표예요");
        }
        Journal cancelled = store.journal(cd, runId, generation).orElseThrow();
        logPay(user, ledger.emps(cd, runId, cancelled.confirmNo()), PrivacyAccessLog.Action.VIEW, path);
        return cancelled;
    }

    /** 생성한 전표(취소된 것 포함)의 공통 엑셀. */
    @Transactional(readOnly = true)
    public byte[] export(AuthUser user, long runId, int generation, String path) {
        String cd = user.enterCd();
        runs.find(cd, runId).orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        Journal j = store.journal(cd, runId, generation)
                .orElseThrow(() -> PayrollInputException.notFound("전표를 찾을 수 없어요"));
        List<JLine> lines = store.lines(cd, runId, generation);
        byte[] file = workbook(j, lines);
        logPay(user, ledger.emps(cd, runId, j.confirmNo()), PrivacyAccessLog.Action.DOWNLOAD, path);
        return file;
    }

    static byte[] workbook(Journal j, List<JLine> lines) {
        try {
            return PayLedgerXlsx.render("급상여 전표", 11, out -> {
                out.accept(List.of("전표일자", "회계단위", "거래처", "차대", "계정코드", "계정명", "집계 단위", "단위 코드", "단위 이름",
                        "항목 구분", "항목 코드", "차변 금액", "대변 금액", "항목 이름"));
                for (JLine l : lines) {
                    boolean d = "D".equals(l.side());
                    out.accept(List.of(j.journalDate().toString(), nz(j.accountingUnit()), nz(j.vendorCode()),
                            d ? "차변" : "대변", l.accountCode(), nz(l.accountName()), unitLabel(l.unitType()),
                            nz(l.unitCode()), nz(l.unitName()), l.kind(), l.itemCode(), d ? Long.toString(l.amount()) : "",
                            d ? "" : Long.toString(l.amount()), nz(l.itemName())));
                }
                out.accept(List.of("합계", "", "", "", "", "", "", "", "", "", "", Long.toString(j.debitTotal()),
                        Long.toString(j.creditTotal()), GENERATED.equals(j.status()) ? "" : "취소된 전표"));
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String unitLabel(String unit) {
        return switch (unit) {
            case "SITE" -> "사업장";
            case "COST" -> "코스트센터";
            default -> "법인 전체";
        };
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String cut(String s) {
        return s.length() <= REASON_MAX ? s : s.substring(0, REASON_MAX);
    }

    private void logPay(AuthUser user, List<Emp> emps, PrivacyAccessLog.Action action, String path) {
        logs.logEach(user, emps.stream().map(Emp::empId).distinct().toList(), PrivacyAccessLog.Item.PAY_INFO, action, path);
    }
}
