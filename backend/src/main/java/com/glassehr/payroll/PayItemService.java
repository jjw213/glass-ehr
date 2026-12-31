package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.formula.Formula;
import com.glassehr.formula.FormulaException;
import com.glassehr.formula.FormulaVariable;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.legalrate.LegalRateRow;
import com.glassehr.legalrate.LegalRateService;
import com.glassehr.legalrate.LegalRateUnit;
import com.glassehr.payroll.PayItemStore.NontaxKind;
import com.glassehr.payroll.PayItemStore.Row;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여항목(지급·공제) 마스터(#297). 법인은 세션에서만 꺼낸다.
 * <ul>
 *   <li>같은 코드의 속성이 바뀌면 적용 기간이 다른 버전을 더한다. 같은 코드의 기간은 겹칠 수 없고 지급/공제 구분은 같다.
 *       기준일은 귀속월 말일(docs/common-parts-design.md 1.3)이다.</li>
 *   <li>과세 구분 기본값은 과세. 관리자가 비과세 종류(payroll_nontax_kind, 법령 데이터)를 명시적으로 고른 경우만 비과세다.
 *       같은 학자금도 본인 학자금은 소득세법 시행령 제11조 요건을 갖춘 경우 비과세, 자녀 학자금은 과세처럼 항목마다 정한다.</li>
 *   <li>비과세 한도는 종류에 등록된 legal_rate 항목(단위 WON)을 기준일로 읽는다. 값이 없으면 기본값 없이 실패한다.</li>
 *   <li>급여 입력 원장(payroll_input)이 이 코드를 쓴 귀속월은 계속 어떤 버전이 덮어야 한다. 덮지 못하게 되는 변경·삭제는 409.</li>
 *   <li>사원 고정 수당(pay_emp_fixed_item)이 참조하는 코드는 지급/공제 구분을 바꾸거나 마지막 버전을 삭제할 수 없다(409).
 *       고정 수당 저장도 같은 코드를 잠가(lockCode) 이 검사와 줄 선다.</li>
 * </ul>
 */
@Service
public class PayItemService {

    static final String TAXABLE = "TAXABLE";
    static final String NONTAX = "NONTAX";
    static final String REDUCED = "REDUCED";
    static final String PAY = "PAY";
    static final String DEDUCT = "DEDUCT";
    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]*$");
    private static final int CODE_MAX = 50;
    private static final int NAME_MAX = 100;
    private static final int FORMULA_MAX = 1000;

    private final PayItemStore store;
    private final LegalRateService legalRates;

    public PayItemService(PayItemStore store, LegalRateService legalRates) {
        this.store = store;
        this.legalRates = legalRates;
    }

    /** 저장 요청. 과세 구분이 비어 있으면 과세. 수정에서는 itemCode 를 보지 않는다(코드는 바꿀 수 없다). */
    public record SaveRequest(String itemCode, String itemName, String itemKind, String taxType, String nontaxKind,
            Boolean insurance, Boolean ordinaryWage, Boolean averageWage, Boolean use, LocalDate effectiveFrom,
            LocalDate effectiveTo, String calcMethod, String formula, String premiumKind, Boolean prorate, Boolean payDuringLeave,
            Integer carryPriority, Integer carryCount) {
        public SaveRequest(String itemCode, String itemName, String itemKind, String taxType, String nontaxKind,
            Boolean insurance, Boolean ordinaryWage, Boolean averageWage, Boolean use, LocalDate effectiveFrom,
            LocalDate effectiveTo, String calcMethod, String formula, String premiumKind, Boolean prorate, Boolean payDuringLeave) {
            this(itemCode, itemName, itemKind, taxType, nontaxKind, insurance, ordinaryWage, averageWage, use,
                    effectiveFrom, effectiveTo, calcMethod, formula, premiumKind, prorate, payDuringLeave, 1, 1);
        }

        public SaveRequest(String itemCode, String itemName, String itemKind, String taxType, String nontaxKind,
            Boolean insurance, Boolean ordinaryWage, Boolean averageWage, Boolean use, LocalDate effectiveFrom,
            LocalDate effectiveTo, String calcMethod, String formula, String premiumKind, Boolean prorate) {
            this(itemCode, itemName, itemKind, taxType, nontaxKind, insurance, ordinaryWage, averageWage, use,
                    effectiveFrom, effectiveTo, calcMethod, formula, premiumKind, prorate, false);
        }

        /** 계산 방식 없이 보내는 요청(원장 금액 INPUT). */
        public SaveRequest(String itemCode, String itemName, String itemKind, String taxType, String nontaxKind,
                Boolean insurance, Boolean ordinaryWage, Boolean averageWage, Boolean use, LocalDate effectiveFrom,
                LocalDate effectiveTo) {
            this(itemCode, itemName, itemKind, taxType, nontaxKind, insurance, ordinaryWage, averageWage, use,
                    effectiveFrom, effectiveTo, null, null, null, null);
        }
    }

    /** 비과세 종류와 기준일의 한도. 한도가 없는 종류는 limitPeriod·limitWon 이 null. 한도 값이 아직 없으면 limitMissing. */
    public record NontaxLimit(String kindCode, String kindName, String legalBasis, String limitPeriod,
            String limitItemCode, Long limitWon, boolean limitMissing) {
    }

    @Transactional(readOnly = true, noRollbackFor = RuntimeException.class)
    public List<Row> list(AuthUser user) {
        return store.list(user.enterCd());
    }

    @Transactional
    public Row create(AuthUser user, SaveRequest req) {
        String enterCd = user.enterCd();
        String code = req == null || req.itemCode() == null ? "" : req.itemCode().strip();
        if (code.isEmpty() || code.length() > CODE_MAX || !CODE.matcher(code).matches()) {
            throw PayrollInputException.badRequest("항목 코드는 영문 대문자로 시작하고 대문자·숫자·_ 로 " + CODE_MAX
                    + "자까지 적어 주세요");
        }
        if (PayrollInputItem.of(code).isPresent()) {
            throw PayrollInputException.badRequest("근태 집계가 쓰는 시스템 입력 항목 코드예요: " + code);
        }
        Row row = validated(0L, code, req);
        // 아직 없는 코드는 lockCode 가 잠글 행이 없다. 법인 행을 먼저 잠가 같은 코드의 최초 동시 등록이 기간 검사를 함께 통과하지 않게 한다.
        store.lockEnter(enterCd);
        List<Row> versions = store.lockCode(enterCd, code);
        checkSiblings(row, versions);
        long id = store.insert(enterCd, row, user.loginId());
        return store.find(enterCd, id).orElseThrow();
    }

    @Transactional
    public Row update(AuthUser user, long id, SaveRequest req) {
        String enterCd = user.enterCd();
        Row current = store.find(enterCd, id)
                .orElseThrow(() -> PayrollInputException.notFound("급여항목을 찾을 수 없어요"));
        List<Row> versions = store.lockCode(enterCd, current.itemCode());
        Row row = validated(id, current.itemCode(), req);
        List<Row> others = versions.stream().filter(v -> v.payItemId() != id).toList();
        checkSiblings(row, others);
        boolean incompatible = !current.itemKind().equals(row.itemKind()) || row.premiumKind() != null;
        if ((incompatible || row.ordinaryWage()) && store.hasRules(enterCd, id, true, !incompatible)) {
            throw PayrollInputException.conflict("적용 중인 조건·예외를 먼저 취소해 주세요");
        }
        if (!current.itemKind().equals(row.itemKind()) && !store.ledgerMonths(enterCd, current.itemCode()).isEmpty()) {
            throw PayrollInputException.conflict("급여 입력 원장이 쓰는 항목은 지급/공제 구분을 바꿀 수 없어요");
        }
        if (!current.itemKind().equals(row.itemKind()) && store.fixedItemUsed(enterCd, current.itemCode())) {
            throw PayrollInputException.conflict("사원 고정 수당이 쓰는 항목은 지급/공제 구분을 바꿀 수 없어요");
        }
        List<Row> after = new ArrayList<>(others);
        after.add(row);
        requireLedgerCovered(enterCd, current.itemCode(), after);
        store.update(enterCd, row, user.loginId());
        return store.find(enterCd, id).orElseThrow();
    }

    @Transactional
    public void delete(AuthUser user, long id) {
        String enterCd = user.enterCd();
        Row current = store.find(enterCd, id)
                .orElseThrow(() -> PayrollInputException.notFound("급여항목을 찾을 수 없어요"));
        List<Row> after = store.lockCode(enterCd, current.itemCode()).stream()
                .filter(v -> v.payItemId() != id).toList();
        requireLedgerCovered(enterCd, current.itemCode(), after);
        if (after.isEmpty() && store.fixedItemUsed(enterCd, current.itemCode())) {
            throw PayrollInputException.conflict("사원 고정 수당이 쓰는 항목은 마지막 버전을 삭제할 수 없어요");
        }
        if (store.hasRules(enterCd, id, false, false)) {
            throw PayrollInputException.conflict("조건·예외 이력이 있는 항목은 삭제 대신 사용을 꺼 주세요");
        }
        store.delete(enterCd, id);
    }

    /**
     * 원장 쓰기용: 귀속월 말일에 적용되는 사용 중인 버전을 잠가 돌려준다. 없으면 400.
     * 같은 코드의 버전 변경·삭제와 줄 세워, 원장 행이 덮이지 않는 버전을 가리키는 일이 없게 한다.
     */
    @Transactional
    public Row lockForLedger(String enterCd, String code, YearMonth payMonth) {
        return lockCovering(enterCd, code, payMonth, true);
    }

    /**
     * 승인 후 취소 정산용(#298): 귀속월 말일에 적용되는 버전을 사용 여부와 관계없이 잠가 돌려준다. 없으면 400.
     * 사용 중지는 신규 지급만 막는다 — 이미 지급한 금액을 되돌리는 정산까지 막으면 항목을 다시 켜야만 환수할 수 있다.
     */
    @Transactional
    public Row lockForSettlement(String enterCd, String code, YearMonth payMonth) {
        return lockCovering(enterCd, code, payMonth, false);
    }

    private Row lockCovering(String enterCd, String code, YearMonth payMonth, boolean requireUse) {
        LocalDate day = payMonth.atEndOfMonth();
        return store.lockCode(enterCd, code).stream().filter(v -> v.covers(day)).findFirst()
                .filter(v -> !requireUse || v.use())
                .orElseThrow(() -> PayrollInputException.badRequest("급여항목 관리에 " + payMonth
                        + " 귀속월에 쓰는 항목이 없어요: " + code));
    }

    /** 비과세 종류 목록과 기준일의 한도(한도 값이 없는 종류도 limitMissing 으로 보인다). */
    @Transactional(readOnly = true, noRollbackFor = RuntimeException.class)
    public List<NontaxLimit> nontaxKinds(LocalDate asOf) {
        List<NontaxLimit> out = new ArrayList<>();
        for (NontaxKind k : store.nontaxKinds()) {
            try {
                out.add(limitOf(k, asOf));
            } catch (LegalRateException e) {
                out.add(new NontaxLimit(k.kindCode(), k.kindName(), k.legalBasis(), k.limitPeriod(),
                        k.limitItemCode(), null, true));
            }
        }
        return out;
    }

    /**
     * 비과세 종류의 기준일 한도. 한도가 없는 종류는 limitWon null. 한도 legal_rate 값이 없거나 단위가 WON 이 아니면
     * {@link LegalRateException}·{@link IllegalStateException}(기본값을 쓰지 않는다).
     */
    // 읽기 전용 조회: 값 없음 예외를 호출한 쪽(급여 계산 등)이 잡아 경고로 바꾸므로 바깥 트랜잭션을 rollback-only 로 만들지 않는다
    // (2026-12-27 급여 계산 UnexpectedRollbackException 500).
    @Transactional(readOnly = true, noRollbackFor = RuntimeException.class)
    public NontaxLimit nontaxLimit(String kindCode, LocalDate asOf) {
        NontaxKind k = store.nontaxKind(kindCode)
                .orElseThrow(() -> PayrollInputException.notFound("비과세 종류를 찾을 수 없어요: " + kindCode));
        return limitOf(k, asOf);
    }

    private NontaxLimit limitOf(NontaxKind k, LocalDate asOf) {
        Long won = null;
        if (k.limitItemCode() != null) {
            // 비과세 한도는 legal_rate 기준일 값(조문 표기 원 금액). 근거는 종류 사전의 legal_basis·legal_rate 행.
            LegalRateRow r = legalRates.getEffective(k.limitItemCode(), asOf);
            if (!LegalRateUnit.WON.equals(r.unit())) {
                throw new IllegalStateException("비과세 한도 단위가 WON 이 아니다: " + k.limitItemCode());
            }
            won = r.rateValue().longValueExact();
        }
        return new NontaxLimit(k.kindCode(), k.kindName(), k.legalBasis(), k.limitPeriod(), k.limitItemCode(), won,
                false);
    }

    private Row validated(long id, String code, SaveRequest req) {
        if (req == null) {
            throw PayrollInputException.badRequest("급여항목 내용을 보내 주세요");
        }
        String name = req.itemName() == null ? "" : req.itemName().strip();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw PayrollInputException.badRequest("항목 이름은 1~" + NAME_MAX + "자로 적어 주세요");
        }
        String kind = req.itemKind();
        if (!PAY.equals(kind) && !DEDUCT.equals(kind)) {
            throw PayrollInputException.badRequest("지급(PAY)·공제(DEDUCT) 중 하나를 골라 주세요");
        }
        // 기본값은 과세. 비과세는 관리자가 비과세 종류를 명시적으로 고른 경우만.
        String tax = req.taxType() == null || req.taxType().isBlank() ? TAXABLE : req.taxType();
        String nontax = req.nontaxKind() == null || req.nontaxKind().isBlank() ? null : req.nontaxKind().strip();
        if (!TAXABLE.equals(tax) && !NONTAX.equals(tax) && !REDUCED.equals(tax)) {
            throw PayrollInputException.badRequest("과세 구분은 과세·비과세·감면 중 하나예요");
        }
        if (NONTAX.equals(tax)) {
            if (nontax == null) {
                throw PayrollInputException.badRequest("비과세는 비과세 종류를 골라야 해요");
            }
            if (store.nontaxKind(nontax).isEmpty()) {
                throw PayrollInputException.badRequest("등록되지 않은 비과세 종류예요: " + nontax);
            }
        } else if (nontax != null) {
            throw PayrollInputException.badRequest("비과세 종류는 과세 구분이 비과세일 때만 고를 수 있어요");
        }
        boolean ins = Boolean.TRUE.equals(req.insurance());
        boolean ord = Boolean.TRUE.equals(req.ordinaryWage());
        boolean avg = Boolean.TRUE.equals(req.averageWage());
        if (DEDUCT.equals(kind) && (!TAXABLE.equals(tax) || ins || ord || avg)) {
            throw PayrollInputException.badRequest("공제 항목에는 과세 구분·4대보험·통상임금·평균임금을 정하지 않아요");
        }
        if (req.effectiveFrom() == null) {
            throw PayrollInputException.badRequest("적용 시작일을 넣어 주세요");
        }
        if (req.effectiveTo() != null && req.effectiveTo().isBefore(req.effectiveFrom())) {
            throw PayrollInputException.badRequest("적용 종료일은 시작일과 같거나 뒤여야 해요");
        }
        // 계산 방식(#417, 설계 4.1). 비어 있으면 원장 금액(INPUT).
        String method = req.calcMethod() == null || req.calcMethod().isBlank() ? "INPUT" : req.calcMethod();
        PayCalcEngine.CalcMethod cm;
        try {
            cm = PayCalcEngine.CalcMethod.valueOf(method);
        } catch (IllegalArgumentException e) {
            throw PayrollInputException.badRequest("계산 방식은 임금·고정 수당·원장 금액·계산식·가산수당 중 하나예요");
        }
        // 공제 항목: 원장 금액(입력·고정 공제) 또는 계산식(비율 공제 등, 2026-12-28 — 지급 항목 금액 ITEM_·원장 INPUT_ 을 읽는다)
        if (DEDUCT.equals(kind) && cm != PayCalcEngine.CalcMethod.INPUT && cm != PayCalcEngine.CalcMethod.FORMULA) {
            throw PayrollInputException.badRequest("공제 항목의 계산 방식은 원장 금액·계산식 중 하나예요");
        }
        String formula = req.formula() == null || req.formula().isBlank() ? null : req.formula().strip();
        String premium = req.premiumKind() == null || req.premiumKind().isBlank() ? null : req.premiumKind();
        if (cm == PayCalcEngine.CalcMethod.FORMULA) {
            if (formula == null || formula.length() > FORMULA_MAX) {
                throw PayrollInputException.badRequest("계산식을 1~" + FORMULA_MAX + "자로 적어 주세요");
            }
            try {
                Formula.compile(formula, FormulaVariable.Unit.WON);
            } catch (FormulaException e) {
                throw PayrollInputException.badRequest("계산식 오류: " + e.getMessage());
            }
        } else if (formula != null) {
            throw PayrollInputException.badRequest("계산식은 계산 방식이 계산식일 때만 적어요");
        }
        if (cm == PayCalcEngine.CalcMethod.PREMIUM) {
            boolean known = premium != null && Arrays.stream(PayCalcEngine.Premium.values())
                    .anyMatch(p -> p.input.name().equals(premium));
            if (!known) {
                throw PayrollInputException.badRequest(
                        "가산수당은 원장의 연장·야간·휴일·휴일 초과·보상휴가 소멸 분 중 하나를 골라 주세요");
            }
            if (ord) {
                throw PayrollInputException.badRequest("가산수당은 통상임금으로 계산하므로 통상임금 포함으로 둘 수 없어요");
            }
        } else if (premium != null) {
            throw PayrollInputException.badRequest("원장 분 항목은 계산 방식이 가산수당일 때만 골라요");
        }
        boolean prorate = Boolean.TRUE.equals(req.prorate());
        if (prorate && (cm == PayCalcEngine.CalcMethod.INPUT || cm == PayCalcEngine.CalcMethod.PREMIUM)) {
            throw PayrollInputException.badRequest("원장 금액·가산수당 항목은 일할하지 않아요(그 달 값 그대로)");
        }
        boolean payDuringLeave = Boolean.TRUE.equals(req.payDuringLeave());
        if (payDuringLeave && (DEDUCT.equals(kind) || cm == PayCalcEngine.CalcMethod.INPUT
                || cm == PayCalcEngine.CalcMethod.PREMIUM)) {
            throw PayrollInputException.badRequest("휴직 중 지급은 임금·고정 수당·지급 계산식에만 설정할 수 있어요");
        }
        int priority = !DEDUCT.equals(kind) ? 0 : req.carryPriority() == null ? 1 : req.carryPriority();
        int count = req.carryCount() == null ? 1 : req.carryCount();
        if (priority < 0 || priority > 99999 || count < 1 || count > 99999) {
            throw PayrollInputException.badRequest("공제 순위는 0~99,999, 회수 횟수는 1~99,999로 입력해 주세요");
        }
        return new Row(id, code, name, kind, tax, nontax, ins, ord, avg, req.use() == null || req.use(),
                req.effectiveFrom(), req.effectiveTo(), cm.name(), formula, premium, prorate, payDuringLeave, priority, count);
    }

    private static void checkSiblings(Row row, List<Row> others) {
        for (Row o : others) {
            if (!o.itemKind().equals(row.itemKind())) {
                throw PayrollInputException.badRequest("같은 코드의 다른 기간과 지급/공제 구분이 달라요");
            }
            if (overlaps(o, row)) {
                throw PayrollInputException.conflict("같은 코드의 적용 기간(" + o.effectiveFrom() + "~"
                        + (o.effectiveTo() == null ? "" : o.effectiveTo()) + ")과 겹쳐요");
            }
        }
    }

    static boolean overlaps(Row a, Row b) {
        boolean aEndsBeforeB = a.effectiveTo() != null && a.effectiveTo().isBefore(b.effectiveFrom());
        boolean bEndsBeforeA = b.effectiveTo() != null && b.effectiveTo().isBefore(a.effectiveFrom());
        return !aEndsBeforeB && !bEndsBeforeA;
    }

    /** 원장이 이 코드를 쓴 귀속월마다 그 말일을 덮는 버전이 남아야 한다(사용 여부와 무관, 이력 참조 무결성). */
    private void requireLedgerCovered(String enterCd, String code, List<Row> after) {
        for (String m : store.ledgerMonths(enterCd, code)) {
            LocalDate day = YearMonth.of(Integer.parseInt(m.substring(0, 4)), Integer.parseInt(m.substring(4)))
                    .atEndOfMonth();
            Optional<Row> cover = after.stream().filter(v -> v.covers(day)).findFirst();
            if (cover.isEmpty()) {
                throw PayrollInputException.conflict("급여 입력 원장이 " + m.substring(0, 4) + "-" + m.substring(4)
                        + " 귀속월에 이 항목을 쓰고 있어 그 달을 빼는 변경·삭제는 할 수 없어요. 사용 안 함으로 바꿔 주세요");
            }
        }
    }
}
