package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.payroll.PayEmpInfoStore.ContractWage;
import com.glassehr.payroll.PayEmpInfoStore.Emp;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.payroll.PayEmpInfoStore.FixedItem;
import com.glassehr.payroll.PayEmpInfoStore.ForeignFlat;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import com.glassehr.payroll.PayEmpInfoStore.Kind;
import com.glassehr.payroll.PayEmpInfoStore.Period;
import com.glassehr.payroll.PayEmpInfoStore.TaxFamily;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사원 급여 정보(#415, docs/payroll-design.md 2장). 임금 형태·금액, 고정 수당, 공제대상 가족 수·원천징수 비율,
 * 보험별 상태·신고 기준 금액의 적용 기간 이력. 법인은 세션에서만 꺼내고 다른 법인 자원은 404.
 * <ul>
 *   <li>같은 사원·같은 종류(고정 수당은 항목 코드, 보험은 보험 종류별)의 적용 기간은 겹칠 수 없다(pay_item 과 같은 방식).</li>
 *   <li>근로계약의 임금은 참고로 보여 주기만 하고 이 이력에 자동 반영하지 않는다(설계 2.1, 급여 → 다른 모듈은 읽기만).</li>
 *   <li>법정 수치(보험 기준 금액 상하한, 원천징수 비율 선택지, 가족 수 정의)는 여기서 검사하지 않는다. 계산 이슈가
 *       legal_rate 로 확인한다. 여기서는 형식(0 이상 정수, 원 단위)만 본다.</li>
 *   <li>오류 문구에 금액·계좌를 넣지 않는다.</li>
 * </ul>
 */
@Service
public class PayEmpInfoService {

    /** NUMBER(15) 원 정수 상한. 법정 수치가 아니라 열 크기. */
    static final long AMOUNT_MAX = 999_999_999_999_999L;
    static final Set<String> WAGE_TYPES = Set.of("ANNUAL", "MONTHLY", "DAILY", "HOURLY");
    static final Set<String> INSURANCES = Set.of("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE", "EMPLOYMENT",
            "INDUSTRIAL_ACCIDENT");
    static final Set<String> INSURANCE_STATUSES = Set.of("ACQUIRED", "LOST", "EXEMPT");
    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]*$");
    private static final int TEXT_MAX = 200;
    private static final int REF_MAX = 50;
    /** NUMBER(3) 열 크기. */
    private static final int COUNT_MAX = 999;

    private final PayEmpInfoStore store;
    private final PayItemStore items;
    /** 급여 월 마감 확인(앞 이력 자동 종료가 마감된 달로 들어가지 않게). 단위 테스트에서는 없을 수 있다. */
    private final WorkPeriodGuard periods;

    /** 급여표(#513): '급여표 따름' 임금 이력의 직급 코드·금액 확인. 단위 테스트에서는 없을 수 있다. */
    private final PaySalaryTableStore salaryTables;

    public PayEmpInfoService(PayEmpInfoStore store, PayItemStore items) {
        this(store, items, null, null);
    }

    public PayEmpInfoService(PayEmpInfoStore store, PayItemStore items, WorkPeriodGuard periods) {
        this(store, items, periods, null);
    }

    /** 외국인근로자 단일세율 등록(#570) 때 특례 기준값 확인. 단위 테스트에서는 없을 수 있다(없으면 등록을 막는다). */
    private final LegalRateService legalRates;

    public PayEmpInfoService(PayEmpInfoStore store, PayItemStore items, WorkPeriodGuard periods,
            PaySalaryTableStore salaryTables) {
        this(store, items, periods, salaryTables, null);
    }

    @Autowired
    public PayEmpInfoService(PayEmpInfoStore store, PayItemStore items, WorkPeriodGuard periods,
            PaySalaryTableStore salaryTables, LegalRateService legalRates) {
        this.store = store;
        this.items = items;
        this.periods = periods;
        this.salaryTables = salaryTables;
        this.legalRates = legalRates;
    }

    /**
     * 앞 이력을 새 시작일 전날로 닫을 때, 새 시작일의 달이 이미 확정(마감)된 급여 월이면 409(2026-12-30 사용자 결정).
     * 확정된 달의 급여 근거가 바뀌지 않게 한다. 닫을 이력이 없으면 검사하지 않는다.
     */
    <T extends Period> List<T> requireCloseOpen(String enterCd, T row, List<T> close) {
        if (close.isEmpty() || periods == null) {
            return close;
        }
        YearMonth start = YearMonth.from(row.effectiveFrom());
        periods.latestLocked(enterCd, WorkPeriodKind.PAYROLL_MONTH)
                .filter(last -> !start.isAfter(last))
                .ifPresent(last -> {
                    throw PayrollInputException.conflict("이전 적용 기간을 " + row.effectiveFrom().minusDays(1)
                            + "로 끝내면 이미 확정된 급여 월(" + last + "까지)이 바뀌어요. 적용 시작일을 "
                            + last.plusMonths(1).atDay(1) + " 이후로 넣거나, 마감 후 수정 요청을 내 주세요");
                });
        return close;
    }

    /** followTable 이면(#513) amount 대신 jobGradeCode·step 의 급여표 금액을 쓴다(기본은 개인 임금 이력 우선). */
    public record WageRequest(String wageType, Long amount, LocalDate effectiveFrom, LocalDate effectiveTo,
            String reason, String sourceRef, Boolean followTable, String jobGradeCode, Integer step) {
        public WageRequest(String wageType, Long amount, LocalDate effectiveFrom, LocalDate effectiveTo,
                String reason, String sourceRef) {
            this(wageType, amount, effectiveFrom, effectiveTo, reason, sourceRef, null, null, null);
        }
    }

    public record FixedItemRequest(String itemCode, Long amount, LocalDate effectiveFrom, LocalDate effectiveTo) {
    }

    public record TaxFamilyRequest(Integer familyCount, Integer childCount, Integer withholdingRatio,
            LocalDate effectiveFrom, LocalDate effectiveTo) {
    }

    public record InsuranceRequest(String insurance, String status, Long baseAmount, LocalDate eventDate,
            LocalDate effectiveFrom, LocalDate effectiveTo, String reason) {
    }

    /** 외국인근로자 단일세율 신청 등록(#570). payKind 가 비면 정기(REGULAR). */
    public record ForeignFlatRequest(String payKind, LocalDate firstWorkDate, LocalDate reentryWorkDate,
            LocalDate appliedOn, LocalDate effectiveFrom, LocalDate effectiveTo, LocalDate withdrawnOn) {
        public ForeignFlatRequest(String payKind, LocalDate firstWorkDate, LocalDate reentryWorkDate,
                LocalDate appliedOn, LocalDate effectiveFrom, LocalDate effectiveTo) {
            this(payKind, firstWorkDate, reentryWorkDate, appliedOn, effectiveFrom, effectiveTo, null);
        }
    }

    /**
     * 목록 한 행(기준일 값). missing = 기준일에 덮는 버전이 없는 종류(WAGE·ACCOUNT·TAX_FAMILY·INSURANCE).
     * 금액은 목록에 싣지 않는다 — 금액은 사원마다 조회 로그를 남기는 상세에서만 보인다.
     */
    public record Summary(long empId, String empNo, String empName, String wageType, String bankCode,
            String accountNoMasked, Integer familyCount, int insuranceCount, int fixedItemCount,
            List<String> missing) {
    }

    /** 상세: 모든 이력과 기준일 값, 근로계약 임금(참고). */
    public record Detail(long empId, String empNo, String empName, LocalDate asOf, List<Wage> wages,
            List<FixedItem> fixedItems, List<TaxFamily> taxFamilies, List<Insurance> insurances,
            List<Account> accounts, List<ContractWage> contractWages, List<String> missing,
            List<ForeignFlat> foreignFlats) {
    }

    @Transactional(readOnly = true)
    public List<Summary> list(AuthUser user, LocalDate asOf, boolean missingOnly) {
        String enterCd = user.enterCd();
        Map<Long, List<Wage>> wages = byEmp(store.wages(enterCd, null));
        Map<Long, List<FixedItem>> fixed = byEmp(store.fixedItems(enterCd, null));
        Map<Long, List<TaxFamily>> taxes = byEmp(store.taxFamilies(enterCd, null));
        Map<Long, List<Insurance>> ins = byEmp(store.insurances(enterCd, null));
        Map<Long, List<Account>> accts = byEmp(store.accounts(enterCd, null));
        List<Summary> out = new ArrayList<>();
        for (Emp e : store.employeesOn(enterCd, asOf)) {
            Optional<Wage> w = on(wages.get(e.empId()), asOf);
            Optional<Account> a = on(accts.get(e.empId()), asOf);
            Optional<TaxFamily> t = on(taxes.get(e.empId()), asOf);
            List<Insurance> i = allOn(ins.get(e.empId()), asOf);
            List<String> missing = missing(w.isPresent(), a.isPresent(), t.isPresent(), !i.isEmpty());
            if (missingOnly && missing.isEmpty()) {
                continue;
            }
            out.add(new Summary(e.empId(), e.empNo(), e.empName(), w.map(Wage::wageType).orElse(null),
                    a.map(Account::bankCode).orElse(null),
                    a.map(Account::accountNoMasked).orElse(null), t.map(TaxFamily::familyCount).orElse(null),
                    (int) i.stream().filter(x -> "ACQUIRED".equals(x.status())).count(),
                    allOn(fixed.get(e.empId()), asOf).size(), missing));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public Detail detail(AuthUser user, long empId, LocalDate asOf) {
        String enterCd = user.enterCd();
        Emp e = requireEmp(enterCd, empId);
        List<Wage> w = store.wages(enterCd, empId);
        List<TaxFamily> t = store.taxFamilies(enterCd, empId);
        List<Insurance> i = store.insurances(enterCd, empId);
        List<Account> a = store.accounts(enterCd, empId);
        List<String> missing = missing(on(w, asOf).isPresent(), on(a, asOf).isPresent(), on(t, asOf).isPresent(),
                !allOn(i, asOf).isEmpty());
        return new Detail(e.empId(), e.empNo(), e.empName(), asOf, w, store.fixedItems(enterCd, empId), t, i, a,
                store.contractWages(enterCd, empId), missing, store.foreignFlats(enterCd, empId));
    }

    // ---- 임금 ----

    @Transactional
    public Wage createWage(AuthUser user, long empId, WageRequest req) {
        return createWage(user.enterCd(), user.loginId(), empId, req);
    }

    /** 가져오기(#415)도 쓰는 저장. enterCd 는 세션 법인. */
    @Transactional
    public Wage createWage(String enterCd, String actor, long empId, WageRequest req) {
        lockForCreate(enterCd, empId);
        Wage w = validWage(enterCd, 0L, empId, req);
        for (Wage c : requireCloseOpen(enterCd, w,
                closeBefore(w, store.wages(enterCd, empId), x -> true, PayEmpInfoService::wageTo, "임금"))) {
            store.updateWage(enterCd, c, actor);
        }
        return store.wage(enterCd, store.insertWage(enterCd, w, actor)).orElseThrow();
    }

    /** 저장 전 검사(형식·겹침, 앞 이력은 새 시작일 전날로 닫은 뒤 기준). 가져오기 미리보기도 쓴다. */
    Wage checkWage(String enterCd, long empId, WageRequest req) {
        Wage w = validWage(enterCd, 0L, empId, req);
        requireCloseOpen(enterCd, w,
                closeBefore(w, store.wages(enterCd, empId), x -> true, PayEmpInfoService::wageTo, "임금"));
        return w;
    }

    @Transactional
    public Wage updateWage(AuthUser user, long id, WageRequest req) {
        String enterCd = user.enterCd();
        Wage cur = store.wage(enterCd, id).orElseThrow(PayEmpInfoService::notFound);
        lockEmp(user, cur.empId());
        Wage w = validWage(enterCd, id, cur.empId(), req);
        noOverlap(w, store.wages(enterCd, cur.empId()), x -> x.id() != id, "임금");
        store.updateWage(enterCd, w, user.loginId());
        return store.wage(enterCd, id).orElseThrow();
    }

    // ---- 고정 수당 ----

    @Transactional
    public FixedItem createFixedItem(AuthUser user, long empId, FixedItemRequest req) {
        String enterCd = user.enterCd();
        lockForCreate(enterCd, empId);
        FixedItem f = validFixed(enterCd, 0L, empId, req);
        for (FixedItem c : requireCloseOpen(enterCd, f, closeBefore(f, store.fixedItems(enterCd, empId),
                x -> x.itemCode().equals(f.itemCode()),
                (x, to) -> new FixedItem(x.id(), x.empId(), x.itemCode(), x.amount(), x.effectiveFrom(), to), "같은 고정 수당"))) {
            store.updateFixedItem(enterCd, c, user.loginId());
        }
        return store.fixedItem(enterCd, store.insertFixedItem(enterCd, f, user.loginId())).orElseThrow();
    }

    @Transactional
    public FixedItem updateFixedItem(AuthUser user, long id, FixedItemRequest req) {
        String enterCd = user.enterCd();
        FixedItem cur = store.fixedItem(enterCd, id).orElseThrow(PayEmpInfoService::notFound);
        lockEmp(user, cur.empId());
        FixedItem f = validFixed(enterCd, id, cur.empId(), req);
        noOverlap(f, store.fixedItems(enterCd, cur.empId()),
                x -> x.id() != id && x.itemCode().equals(f.itemCode()), "같은 고정 수당");
        store.updateFixedItem(enterCd, f, user.loginId());
        return store.fixedItem(enterCd, id).orElseThrow();
    }

    // ---- 공제대상 가족 수 ----

    @Transactional
    public TaxFamily createTaxFamily(AuthUser user, long empId, TaxFamilyRequest req) {
        return createTaxFamily(user.enterCd(), user.loginId(), empId, req);
    }

    @Transactional
    public TaxFamily createTaxFamily(String enterCd, String actor, long empId, TaxFamilyRequest req) {
        lockForCreate(enterCd, empId);
        TaxFamily t = validTax(0L, empId, req);
        for (TaxFamily c : requireCloseOpen(enterCd, t, closeBefore(t, store.taxFamilies(enterCd, empId), x -> true,
                PayEmpInfoService::taxTo, "공제대상 가족 수"))) {
            store.updateTaxFamily(enterCd, c, actor);
        }
        return store.taxFamily(enterCd, store.insertTaxFamily(enterCd, t, actor)).orElseThrow();
    }

    TaxFamily checkTaxFamily(String enterCd, long empId, TaxFamilyRequest req) {
        TaxFamily t = validTax(0L, empId, req);
        requireCloseOpen(enterCd, t,
                closeBefore(t, store.taxFamilies(enterCd, empId), x -> true, PayEmpInfoService::taxTo, "공제대상 가족 수"));
        return t;
    }

    @Transactional
    public TaxFamily updateTaxFamily(AuthUser user, long id, TaxFamilyRequest req) {
        String enterCd = user.enterCd();
        TaxFamily cur = store.taxFamily(enterCd, id).orElseThrow(PayEmpInfoService::notFound);
        lockEmp(user, cur.empId());
        TaxFamily t = validTax(id, cur.empId(), req);
        noOverlap(t, store.taxFamilies(enterCd, cur.empId()), x -> x.id() != id, "공제대상 가족 수");
        store.updateTaxFamily(enterCd, t, user.loginId());
        return store.taxFamily(enterCd, id).orElseThrow();
    }

    // ---- 보험 ----

    @Transactional
    public Insurance createInsurance(AuthUser user, long empId, InsuranceRequest req) {
        return applyInsurancePlan(user.enterCd(), user.loginId(), empId, req);   // 앞 이력은 새 시작일 전날로 닫는다(2026-12-30)
    }

    /** 보수월액 일괄 업로드 계획: 새 이력과, 시작이 앞선 같은 보험의 열린 이력이 있으면 새 시작일 전날로 닫은 모습. */
    record InsurancePlan(Insurance row, Insurance close, List<Insurance> history) {
    }

    /** 저장 전 검사(형식·같은 보험 겹침, 닫을 이력은 닫은 뒤 기준). 가져오기 미리보기도 쓴다. */
    InsurancePlan planInsurance(String enterCd, long empId, InsuranceRequest req) {
        Insurance i = validInsurance(0L, empId, req);
        List<Insurance> same = store.insurances(enterCd, empId).stream()
                .filter(x -> x.insurance().equals(i.insurance())).toList();
        Insurance close = same.stream()
                .filter(x -> x.effectiveFrom().isBefore(i.effectiveFrom())
                        && (x.effectiveTo() == null || !x.effectiveTo().isBefore(i.effectiveFrom()))).findFirst()
                .map(x -> new Insurance(x.id(), x.empId(), x.insurance(), x.status(), x.baseAmount(), x.eventDate(),
                        x.effectiveFrom(), i.effectiveFrom().minusDays(1), x.reason()))
                .orElse(null);
        List<Insurance> after = close == null ? same : same.stream().map(x -> x.id() == close.id() ? close : x).toList();
        noOverlap(i, after, x -> true, "같은 보험");
        requireCloseOpen(enterCd, i, close == null ? List.of() : List.of(close));
        return new InsurancePlan(i, close, same);
    }

    /**
     * 4대보험 관리 › 보수월액 일괄 업로드(2026-12-27). 같은 보험의 열린 이력이 앞서 있으면 새 시작일 전날로 닫고 새 이력을 넣는다
     * (정기 결정·보수 변경처럼 금액만 바뀌는 신고를 한 번에 올리게). enterCd 는 세션 법인.
     */
    @Transactional
    public Insurance applyInsurancePlan(String enterCd, String actor, long empId, InsuranceRequest req) {
        lockForCreate(enterCd, empId);
        InsurancePlan p = planInsurance(enterCd, empId, req);
        if (p.close() != null) {
            store.updateInsurance(enterCd, p.close(), actor);
        }
        return store.insurance(enterCd, store.insertInsurance(enterCd, p.row(), actor)).orElseThrow();
    }

    @Transactional
    public Insurance updateInsurance(AuthUser user, long id, InsuranceRequest req) {
        String enterCd = user.enterCd();
        Insurance cur = store.insurance(enterCd, id).orElseThrow(PayEmpInfoService::notFound);
        lockEmp(user, cur.empId());
        Insurance i = validInsurance(id, cur.empId(), req);
        noOverlap(i, store.insurances(enterCd, cur.empId()),
                x -> x.id() != id && x.insurance().equals(i.insurance()), "같은 보험");
        store.updateInsurance(enterCd, i, user.loginId());
        return store.insurance(enterCd, id).orElseThrow();
    }

    // ---- 외국인근로자 단일세율(#570) ----

    /** 새 적용 기간. 같은 급여 구분의 앞 이력은 새 시작일 전날로 닫는다(확정된 급여 월이면 409). */
    @Transactional
    public ForeignFlat createForeignFlat(AuthUser user, long empId, ForeignFlatRequest req) {
        String enterCd = user.enterCd();
        lockForCreate(enterCd, empId);
        ForeignFlat f = validForeignFlat(enterCd, 0L, empId, req);
        for (ForeignFlat c : requireCloseOpen(enterCd, f, closeBefore(f, store.foreignFlats(enterCd, empId),
                x -> x.payKind().equals(f.payKind()), ForeignFlat::withTo, "같은 급여 구분의 단일세율 신청"))) {
            if (c.withdrawnOn() != null) {
                throw PayrollInputException.conflict("포기신청서를 제출한 과세기간이 끝난 뒤에 새 신청을 등록해 주세요");
            }
            store.updateForeignFlat(enterCd, c, user.loginId());
        }
        return store.foreignFlat(enterCd, store.insertForeignFlat(enterCd, f, user.loginId())).orElseThrow();
    }

    @Transactional
    public ForeignFlat updateForeignFlat(AuthUser user, long id, ForeignFlatRequest req) {
        String enterCd = user.enterCd();
        ForeignFlat cur = store.foreignFlat(enterCd, id).orElseThrow(PayEmpInfoService::notFound);
        lockEmp(user, cur.empId());
        ForeignFlat f = validForeignFlat(enterCd, id, cur.empId(), req);
        noOverlap(f, store.foreignFlats(enterCd, cur.empId()),
                x -> x.id() != id && x.payKind().equals(f.payKind()), "같은 급여 구분의 단일세율 신청");
        store.updateForeignFlat(enterCd, f, user.loginId());
        return store.foreignFlat(enterCd, id).orElseThrow();
    }

    /**
     * 근거 없는 특례를 막는다: 조세특례제한법 제18조의2제2항의 요건(국내 최초 근로일이 개시 시한 이전, 적용 시작일의 과세기간이
     * 최초 근로일부터 적용 기간 안)을 적용 시작일에 유효한 legal_rate 로 확인한다. 상여·기타 급여 구분은 제4항이 소득세법
     * 제134조제1항만 명시해 제136조 상여 산식과의 관계가 미확인이라 국세청 해석 확인 전까지 받지 않는다(2027-01-01 저장소 주인 답).
     */
    private ForeignFlat validForeignFlat(String enterCd, long id, long empId, ForeignFlatRequest r) {
        String kind = r == null || r.payKind() == null || r.payKind().isBlank() ? PayRunService.REGULAR : r.payKind().strip();
        if (PayRunService.BONUS.equals(kind) || PayRunService.OTHER.equals(kind)) {
            throw PayrollInputException.badRequest("상여·기타 급여의 단일세율 원천징수는 국세청 해석 확인 전까지 등록할 수 없어요");
        }
        if (!PayRunService.REGULAR.equals(kind)) {
            throw PayrollInputException.badRequest("급여 구분은 정기(REGULAR)만 고를 수 있어요");
        }
        if (r.firstWorkDate() == null) {
            throw PayrollInputException.badRequest("국내 최초 근로일을 넣어 주세요");
        }
        if (r.appliedOn() == null) {
            throw PayrollInputException.badRequest("적용신청서 제출일을 넣어 주세요");
        }
        period(r.effectiveFrom(), r.effectiveTo());
        if (r.firstWorkDate().isAfter(r.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 시작일은 국내 최초 근로일과 같거나 뒤여야 해요");
        }
        if (legalRates == null) {
            throw PayrollInputException.conflict("외국인근로자 단일세율 기준값을 확인할 수 없어요");
        }
        IncomeTaxCalculator.FlatRule rule;
        try {
            rule = IncomeTaxCalculator.flatRule(
                    key -> legalRates.findEffective(key, r.effectiveFrom()).map(LegalRateRow::rateValue),
                    legalRates.firstEffectiveFrom(IncomeTaxCalculator.FLAT_MAX_YEARS_KEY).orElse(null));
        } catch (IncomeTaxCalculator.TaxInputException | LegalRateException e) {
            throw PayrollInputException.conflict("적용 시작일(" + r.effectiveFrom()
                    + ")에 유효한 외국인근로자 단일세율 기준값이 없어 등록할 수 없어요");
        }
        if (r.reentryWorkDate() != null) {
            // 법률 제12173호 부칙 제59조 경과조치(국세청 문답 4·5): 기간 요건 시행일 전에 최초 근로하고 출국했다가 시행일 이후
            // 다시 근무한 경우에만 재입국 근무일을 기산일로 쓴다.
            if (rule.periodFrom() == null || !r.firstWorkDate().isBefore(rule.periodFrom())
                    || r.reentryWorkDate().isBefore(rule.periodFrom())) {
                throw PayrollInputException.badRequest("재입국 근무일은 국내 최초 근로일이 " + rule.periodFrom()
                        + " 전이고 그날 이후 다시 근무한 경우에만 넣어요");
            }
            if (r.reentryWorkDate().isAfter(r.effectiveFrom())) {
                throw PayrollInputException.badRequest("적용 시작일은 재입국 근무일과 같거나 뒤여야 해요");
            }
        }
        String reason = IncomeTaxCalculator.flatIneligible(rule, r.firstWorkDate(), r.reentryWorkDate(), r.effectiveFrom());
        if (reason != null) {
            throw PayrollInputException.conflict("단일세율 특례 요건(조세특례제한법 제18조의2제2항)에 맞지 않아요: " + reason);
        }
        // 조세특례제한법 시행령 제16조의2제6항: 최초 적용할 근로 제공월의 다음 달 신청 기한 당일까지 허용한다.
        LocalDate deadline;
        try {
            int day = legalRates.findEffective("INCOME_TAX_FOREIGN_FLAT_FILE_DAY", r.effectiveFrom())
                    .orElseThrow(() -> PayrollInputException.conflict("단일세율 신청 기한 기준값이 없어요"))
                    .rateValue().intValueExact();
            deadline = YearMonth.from(r.effectiveFrom()).plusMonths(1).atDay(day);
        } catch (LegalRateException | ArithmeticException | java.time.DateTimeException e) {
            throw PayrollInputException.conflict("단일세율 신청 기한 기준값을 확인할 수 없어요");
        }
        if (r.appliedOn().isAfter(deadline)) {
            throw PayrollInputException.badRequest("적용 시작월의 단일세율 신청서 제출 기한(" + deadline + ")을 넘겼어요");
        }
        LocalDate end = r.effectiveTo();
        // 조세특례제한법 시행령 제16조의2제7항, 소득세법 제5조제1항: 포기서 제출 연도 말일까지 적용한다.
        if (r.withdrawnOn() != null) {
            if (r.withdrawnOn().isBefore(r.appliedOn())) {
                throw PayrollInputException.badRequest("포기신청서 제출일은 적용신청서 제출일보다 빠를 수 없어요");
            }
            LocalDate yearEnd = r.withdrawnOn().with(TemporalAdjusters.lastDayOfYear());
            if (yearEnd.isBefore(r.effectiveFrom()) || (end != null && !end.equals(yearEnd))) {
                throw PayrollInputException.badRequest("포기한 경우 적용 종료일은 제출한 해의 마지막 날(" + yearEnd + ")이어야 해요");
            }
            end = yearEnd;
        } else if (end != null && !end.equals(end.with(TemporalAdjusters.lastDayOfYear()))
                && !end.equals(requireEmp(enterCd, empId).retireDate())) {
            throw PayrollInputException.badRequest("퇴직일 외에는 연도 중에 적용을 끝낼 수 없어요. 포기신청서 제출일을 넣어 주세요");
        }
        return new ForeignFlat(id, empId, kind, r.firstWorkDate(), r.reentryWorkDate(), r.appliedOn(), r.effectiveFrom(),
                end, r.withdrawnOn());
    }

    /** 이력 한 버전 삭제(계좌 포함). 다른 법인·없는 id 는 404. */
    @Transactional
    public void delete(AuthUser user, Kind kind, long id) {
        String enterCd = user.enterCd();
        Optional<? extends Period> cur = switch (kind) {
            case WAGE -> store.wage(enterCd, id);
            case FIXED_ITEM -> store.fixedItem(enterCd, id);
            case TAX_FAMILY -> store.taxFamily(enterCd, id);
            case INSURANCE -> store.insurance(enterCd, id);
            case ACCOUNT -> store.account(enterCd, id);
            case FOREIGN_FLAT -> store.foreignFlat(enterCd, id);
        };
        Period p = cur.orElseThrow(PayEmpInfoService::notFound);
        lockEmp(user, p.empId());
        store.delete(enterCd, kind, id);
    }

    // ---- 공통 ----

    String lockEmp(AuthUser user, long empId) {
        return lockEmp(user.enterCd(), empId);
    }

    // 가져오기 미리보기는 잠그지 않는다. 저장은 첫 이력 조회 전에 법인 → 사원 순으로 잠근다.
    void lockForCreate(String enterCd, long empId) {
        if (periods != null) {
            periods.lockPayrollBoundary(enterCd);
        }
        lockEmp(enterCd, empId);
    }

    private String lockEmp(String enterCd, long empId) {
        requireEmp(enterCd, empId);
        store.lockEmployee(enterCd, empId);
        return enterCd;
    }

    private Emp requireEmp(String enterCd, long empId) {
        return store.employee(enterCd, empId)
                .orElseThrow(() -> PayrollInputException.notFound("사원을 찾을 수 없어요"));
    }

    static PayrollInputException notFound() {
        return PayrollInputException.notFound("급여 정보를 찾을 수 없어요");
    }

    static <T extends Period> void noOverlap(T row, List<T> existing, Predicate<T> sameKind, String label) {
        for (T o : existing) {
            if (!sameKind.test(o)) {
                continue;
            }
            boolean oEndsBefore = o.effectiveTo() != null && o.effectiveTo().isBefore(row.effectiveFrom());
            boolean rowEndsBefore = row.effectiveTo() != null && row.effectiveTo().isBefore(o.effectiveFrom());
            if (!oEndsBefore && !rowEndsBefore) {
                throw PayrollInputException.conflict(label + "의 다른 적용 기간(" + o.effectiveFrom() + "~"
                        + (o.effectiveTo() == null ? "" : o.effectiveTo()) + ")과 겹쳐요");
            }
        }
    }

    /**
     * 새 적용 기간을 넣을 때(2026-12-30 사용자 결정): 같은 종류 이력 중 시작이 앞서고 새 시작일까지 이어지는 것은
     * 새 시작일 전날로 닫는다. 닫은 뒤 기준으로 겹침을 검사하고(시작이 같거나 뒤인 이력과 겹치면 409), 닫을 이력을 돌려준다.
     */
    static <T extends Period> List<T> closeBefore(T row, List<T> existing, Predicate<T> sameKind,
            BiFunction<T, LocalDate, T> withTo, String label) {
        LocalDate end = row.effectiveFrom().minusDays(1);
        List<T> close = new ArrayList<>();
        List<T> after = new ArrayList<>();
        for (T o : existing) {
            if (!sameKind.test(o)) {
                continue;
            }
            boolean reaches = o.effectiveTo() == null || !o.effectiveTo().isBefore(row.effectiveFrom());
            if (o.effectiveFrom().isBefore(row.effectiveFrom()) && reaches) {
                T c = withTo.apply(o, end);
                close.add(c);
                after.add(c);
            } else {
                after.add(o);
            }
        }
        noOverlap(row, after, x -> true, label);
        return close;
    }

    static Wage wageTo(Wage x, LocalDate to) {
        return x.withTo(to);
    }

    static TaxFamily taxTo(TaxFamily x, LocalDate to) {
        return new TaxFamily(x.id(), x.empId(), x.familyCount(), x.childCount(), x.withholdingRatio(), x.effectiveFrom(), to);
    }

    static void period(LocalDate from, LocalDate to) {
        if (from == null) {
            throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        }
        if (to != null && to.isBefore(from)) {
            throw PayrollInputException.badRequest("적용 종료일은 시작일과 같거나 뒤여야 해요");
        }
    }

    static long amount(Long v, String label) {
        if (v == null || v < 0 || v > AMOUNT_MAX) {
            throw PayrollInputException.badRequest(label + "은(는) 0 이상 원 단위 정수로 넣어 주세요");
        }
        return v;
    }

    static String text(String v, int max, String label) {
        String s = v == null ? null : v.strip();
        if (s == null || s.isEmpty()) {
            return null;
        }
        if (s.length() > max) {
            throw PayrollInputException.badRequest(label + "은(는) " + max + "자까지 적어 주세요");
        }
        return s;
    }

    private Wage validWage(String enterCd, long id, long empId, WageRequest r) {
        if (r == null || r.wageType() == null || !WAGE_TYPES.contains(r.wageType())) {
            throw PayrollInputException.badRequest("임금 형태는 연봉·월급·일급·시급 중 하나예요");
        }
        period(r.effectiveFrom(), r.effectiveTo());
        String reason = text(r.reason(), TEXT_MAX, "변경 사유");
        String ref = text(r.sourceRef(), REF_MAX, "근거 번호");
        if (!Boolean.TRUE.equals(r.followTable())) {
            // 개인 임금 이력 우선(기본, #513)
            return new Wage(id, empId, r.wageType(), amount(r.amount(), "임금 금액"), r.effectiveFrom(),
                    r.effectiveTo(), reason, ref);
        }
        // 급여표 따름(#513): 직급은 인사 공통코드(JOB_GRADE), 금액은 적용 시작일에 유효한 급여표 칸. 저장 금액은 참고용이고
        // 급여 계산은 그 달 기준일에 유효한 버전 금액을 다시 읽는다.
        if (salaryTables == null) {
            throw PayrollInputException.badRequest("급여표를 쓸 수 없어요");
        }
        String grade = r.jobGradeCode() == null ? "" : r.jobGradeCode().strip();
        if (salaryTables.grades(enterCd).stream().noneMatch(g -> g.code().equals(grade))) {
            throw PayrollInputException.badRequest("급여표 따름은 공통코드 직급(JOB_GRADE)에 있는 직급을 골라 주세요");
        }
        if (r.step() == null || r.step() < 1 || r.step() > COUNT_MAX) {
            throw PayrollInputException.badRequest("호봉은 1~" + COUNT_MAX + " 사이 정수로 넣어 주세요");
        }
        long amt = salaryTables.amountOn(enterCd, grade, r.step(), r.effectiveFrom())
                .orElseThrow(() -> PayrollInputException.conflict("적용 시작일(" + r.effectiveFrom()
                        + ")에 유효한 급여표에 " + grade + " " + r.step() + "호봉 금액이 없어요"));
        return new Wage(id, empId, r.wageType(), amt, r.effectiveFrom(), r.effectiveTo(), reason, ref, true, grade,
                r.step());
    }

    private FixedItem validFixed(String enterCd, long id, long empId, FixedItemRequest r) {
        String code = r == null || r.itemCode() == null ? "" : r.itemCode().strip();
        if (!CODE.matcher(code).matches()) {
            throw PayrollInputException.badRequest("고정 수당의 급여항목 코드를 골라 주세요");
        }
        // 고정 수당·고정 공제는 급여항목 관리에 등록된 코드만(급여 모듈 안 읽기). 지급(PAY)은 고정 수당, 공제(DEDUCT)는 매달 같은 금액을
        // 빼는 고정 공제(노조회비 등, 2026-12-28). 코드의 버전을 잠가 읽어, 급여항목의 삭제·구분 변경(PayItemService)과 줄 세운다.
        boolean known = items.lockCode(enterCd, code).stream()
                .anyMatch(v -> PayItemService.PAY.equals(v.itemKind()) || PayItemService.DEDUCT.equals(v.itemKind()));
        if (!known) {
            throw PayrollInputException.badRequest("급여항목 관리에 지급·공제 항목으로 등록된 코드가 아니에요: " + code);
        }
        long amt = amount(r.amount(), "고정 수당 금액");
        period(r.effectiveFrom(), r.effectiveTo());
        return new FixedItem(id, empId, code, amt, r.effectiveFrom(), r.effectiveTo());
    }

    private TaxFamily validTax(long id, long empId, TaxFamilyRequest r) {
        if (r == null || r.familyCount() == null || r.familyCount() < 0 || r.familyCount() > COUNT_MAX) {
            throw PayrollInputException.badRequest("공제대상 가족 수는 0 이상 정수로 넣어 주세요");
        }
        int child = r.childCount() == null ? 0 : r.childCount();
        if (child < 0 || child > COUNT_MAX) {
            throw PayrollInputException.badRequest("자녀 수는 0 이상 정수로 넣어 주세요");
        }
        // 소득세법 시행령 별표 2 제3호: 공제 자녀는 "공제대상가족 중" 자녀이므로 가족 수를 넘을 수 없다.
        if (child > r.familyCount()) {
            throw PayrollInputException.badRequest("자녀 수는 공제대상 가족 수보다 많을 수 없어요");
        }
        // 원천징수 비율 선택지는 법령 데이터로 확인할 값이라 여기서 목록을 정하지 않는다(설계 2.3). 열 형식만 본다.
        Integer ratio = r.withholdingRatio();
        if (ratio != null && (ratio <= 0 || ratio > COUNT_MAX)) {
            throw PayrollInputException.badRequest("원천징수 비율은 % 단위 양의 정수로 넣어 주세요");
        }
        period(r.effectiveFrom(), r.effectiveTo());
        return new TaxFamily(id, empId, r.familyCount(), child, ratio, r.effectiveFrom(), r.effectiveTo());
    }

    private Insurance validInsurance(long id, long empId, InsuranceRequest r) {
        if (r == null || r.insurance() == null || !INSURANCES.contains(r.insurance())) {
            throw PayrollInputException.badRequest("보험 종류를 골라 주세요");
        }
        if (r.status() == null || !INSURANCE_STATUSES.contains(r.status())) {
            throw PayrollInputException.badRequest("보험 상태는 취득·상실·적용 제외 중 하나예요");
        }
        Long base = r.baseAmount() == null ? null : amount(r.baseAmount(), "신고 기준 금액");
        if (r.eventDate() == null) {
            throw PayrollInputException.badRequest("취득·상실·변경일을 넣어 주세요");
        }
        period(r.effectiveFrom(), r.effectiveTo());
        return new Insurance(id, empId, r.insurance(), r.status(), base, r.eventDate(), r.effectiveFrom(),
                r.effectiveTo(), text(r.reason(), TEXT_MAX, "사유"));
    }

    static <T extends Period> Optional<T> on(List<T> rows, LocalDate day) {
        return rows == null ? Optional.empty() : rows.stream().filter(r -> r.covers(day)).findFirst();
    }

    static <T extends Period> List<T> allOn(List<T> rows, LocalDate day) {
        return rows == null ? List.of() : rows.stream().filter(r -> r.covers(day)).toList();
    }

    private static <T extends Period> Map<Long, List<T>> byEmp(List<T> rows) {
        return rows.stream().collect(Collectors.groupingBy(Period::empId));
    }

    private static List<String> missing(boolean wage, boolean account, boolean tax, boolean insurance) {
        List<String> m = new ArrayList<>();
        if (!wage) {
            m.add("WAGE");
        }
        if (!account) {
            m.add("ACCOUNT");
        }
        if (!tax) {
            m.add("TAX_FAMILY");
        }
        if (!insurance) {
            m.add("INSURANCE");
        }
        return m.stream().filter(Objects::nonNull).toList();
    }
}
