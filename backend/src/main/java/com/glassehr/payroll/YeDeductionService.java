package com.glassehr.payroll;

import com.glassehr.attendance.LaborAgreementService.FileKind;
import com.glassehr.attendance.LaborAgreementService;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.legalrate.LegalRateException;
import com.glassehr.payroll.YeDeductionStore.Deduction;
import com.glassehr.payroll.YeDeductionStore.Dependent;
import com.glassehr.payroll.YeDeductionStore.Evidence;
import com.glassehr.payroll.YeDeductionStore.EvidenceFile;
import com.glassehr.payroll.YeDeductionStore.Hist;
import com.glassehr.payroll.YearEndSettlementStore.Target;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연말정산 직원 공제 자료와 증빙 등록(#564, docs/year-end-settlement-design.md 3장·7장).
 * <ul>
 *   <li>직원(본인): 세션 사원의 그 귀속연도 정산 대상만. 작성 중(DRAFT)일 때만 바꾼다(본인 마감 후 직접 수정 막음).</li>
 *   <li>관리자 대리 등록(PAYROLL_CLOSE): 세션 법인의 정산 대상. 담당자 마감 전(DRAFT·EMP_CLOSED)에만 바꾼다(#563 과 같은 기준).</li>
 *   <li>인적공제 대상은 직원이 직접 등록한다. 급여 정보의 공제대상 가족 수로 만들지 않는다.</li>
 *   <li>증빙: 같은 정산에 같은 파일(SHA-256)이나 같은 발급처+문서번호는 거부, 연결 금액 합계가 증빙 금액을 넘으면 거부.</li>
 *   <li>중복 후보(같은 항목·대상자·지급처·시작일·금액), 다른 직원과 같은 부양가족 기본공제·같은 증빙 파일, 기준판 한도 초과는
 *       경고로 보여 준다. 중복 후보는 '별개 거래' 사유를 남기면 풀린다.</li>
 *   <li>모든 변경은 ye_data_hist 에 전후 값·작업자·시각·사유로 남긴다. 조회·내려받기는 개인정보 조회 로그(PAY_INFO).</li>
 * </ul>
 * 공제액·세액 계산은 하지 않는다(계산 이슈). 한도는 legal_rate 기준판 값만 쓴다.
 */
@Service
public class YeDeductionService {

    /** 항목별 세부 구분(입력 분류 코드, 법정 수치 아님). 계산 이슈가 이 구분으로 요건·한도를 적용한다. */
    static final Map<String, List<String>> KINDS = new LinkedHashMap<>();

    static {
        KINDS.put("INSURANCE", List.of("GENERAL", "DISABLED"));
        KINDS.put("HOUSING", List.of("LEASE_LOAN", "MORTGAGE", "RENT"));
        KINDS.put("SAVINGS", List.of("HOUSING_SUBSCRIPTION", "OTHER"));
        KINDS.put("CARD", List.of("CREDIT", "DEBIT", "CASH_RECEIPT", "MARKET", "TRANSIT", "CULTURE"));
        KINDS.put("PENSION", List.of("PENSION_SAVINGS", "RETIREMENT_PENSION", "ISA_TRANSFER"));
        KINDS.put("MEDICAL", List.of("GENERAL", "SPECIAL", "INFERTILITY", "PRETERM"));
        KINDS.put("EDUCATION", List.of("SELF", "SCHOOL", "COLLEGE", "DISABLED"));
        KINDS.put("DONATION", List.of("POLITICAL", "HOMETOWN", "SPECIAL", "GENERAL", "RELIGIOUS"));
        KINDS.put("TAX_CREDIT", List.of("REDUCTION", "OTHER_CREDIT"));
    }

    static final Set<String> RELATIONS = Set.of("SPOUSE", "LINEAL_ASC", "LINEAL_DESC", "SIBLING", "RECIPIENT",
            "FOSTER_CHILD");
    static final int MAX_EVIDENCE_BYTES = 10 * 1024 * 1024;

    /**
     * 납입·지출액 기준 한도 경고. 공제액 한도(공제율 적용 뒤)는 계산 이슈에서 본다. perPerson 이면 대상자별로 합친다.
     */
    record LimitRule(String category, Set<String> kinds, String rateKey, boolean perPerson, String label) {
    }

    static final List<LimitRule> LIMITS = List.of(
            // 소득세법 제59조의4제1항제1호: 일반 보장성보험료는 연 한도(기준판 YE_INSURANCE_CREDIT_MAX_WON)까지 공제 대상
            new LimitRule("INSURANCE", Set.of("GENERAL"), "YE_INSURANCE_CREDIT_MAX_WON", false, "일반 보장성보험료"),
            // 소득세법 제59조의4제1항제2호: 장애인전용 보장성보험료 연 한도
            new LimitRule("INSURANCE", Set.of("DISABLED"), "YE_INSURANCE_CREDIT_DISABLED_MAX_WON", false,
                    "장애인전용 보장성보험료"),
            // 소득세법 제59조의3제1항 단서: 연금저축 납입액 한도
            new LimitRule("PENSION", Set.of("PENSION_SAVINGS"), "YE_PENSION_ACCOUNT_CREDIT_SAVINGS_MAX_WON", false,
                    "연금저축 납입액"),
            // 소득세법 제59조의3제1항 본문: 연금저축·퇴직연금 합산 납입액 한도
            new LimitRule("PENSION", Set.of("PENSION_SAVINGS", "RETIREMENT_PENSION"),
                    "YE_PENSION_ACCOUNT_CREDIT_TOTAL_MAX_WON", false, "연금저축·퇴직연금 합산 납입액"),
            // 소득세법 제59조의4제3항제1호 단서: 취학 전·초중고 1인당 교육비 한도
            new LimitRule("EDUCATION", Set.of("SCHOOL"), "YE_EDUCATION_CREDIT_SCHOOL_MAX_WON", true,
                    "취학 전·초중고 교육비(1인당)"),
            // 소득세법 제59조의4제3항제1호 단서: 대학생 1인당 교육비 한도
            new LimitRule("EDUCATION", Set.of("COLLEGE"), "YE_EDUCATION_CREDIT_COLLEGE_MAX_WON", true,
                    "대학생 교육비(1인당)"),
            // 조세특례제한법 제95조의2제1항: 월세액 연 한도
            new LimitRule("HOUSING", Set.of("RENT"), "YE_RENT_CREDIT_MAX_WON", false, "월세액"));

    public record DependentReq(String relation, String name, LocalDate birthDate, Boolean basic, Boolean disabled,
            Boolean woman, Boolean singleParent) {
    }

    public record DeductionReq(String category, String itemKind, Long depId, String payeeName, String payeeBizNo,
            LocalDate paidFrom, LocalDate paidTo, Long amount, Integer donationYear, Long evidenceId, String memo) {
    }

    public record DistinctReq(String reason) {
    }

    /** level: ERROR(제출 전 고쳐야 함) 또는 WARN. refType/refId 는 문제 행. */
    public record Warning(String code, String level, String message, String refType, Long refId) {
    }

    public record Sheet(long targetId, int year, long empId, String empNo, String empName, String stage,
            boolean editable, List<Dependent> dependents, List<Deduction> deductions, List<Evidence> evidences,
            List<Warning> warnings) {
    }

    public record EvidenceUpload(String issuerName, String docNo, Long totalAmount, String fileName, byte[] content) {
    }

    private final YearEndSettlementStore targets;
    private final YeDeductionStore store;
    private final YearEndSettlementRates rates;
    private final PrivacyAccessLogger privacy;

    public YeDeductionService(YearEndSettlementStore targets, YeDeductionStore store, YearEndSettlementRates rates,
            PrivacyAccessLogger privacy) {
        this.targets = targets;
        this.store = store;
        this.rates = rates;
        this.privacy = privacy;
    }

    // ---- 대상 찾기 ----

    /** 본인 정산: 세션 사원의 그 귀속연도 대상(제외 건 빼고). */
    public Target selfTarget(AuthUser user, int year) {
        if (user.empId() == null) {
            throw PayrollInputException.forbidden("사원 계정만 본인 연말정산 자료를 볼 수 있어요");
        }
        return targets.targetOf(user.enterCd(), year, user.empId()).filter(t -> !t.excluded())
                .orElseThrow(() -> PayrollInputException.notFound(year + "년 귀속 연말정산 대상이 아니에요"));
    }

    /** 관리자 대리 등록: 세션 법인의 정산 대상. */
    public Target adminTarget(AuthUser user, long targetId, String path) {
        return targets.target(user.enterCd(), targetId).orElseThrow(() -> {
            privacy.log(user, null, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                    PrivacyAccessLog.Result.NOT_FOUND, path);
            return PayrollInputException.notFound("연말정산 대상을 찾을 수 없어요");
        });
    }

    static boolean editable(Target t, boolean self) {
        if (t.excluded()) {
            return false;
        }
        return self ? "DRAFT".equals(t.stage()) : "DRAFT".equals(t.stage()) || "EMP_CLOSED".equals(t.stage());
    }

    private void requireEditable(String enterCd, Target t, boolean self) {
        if (!store.lockTarget(enterCd, t.targetId())) {
            throw PayrollInputException.notFound("연말정산 대상을 찾을 수 없어요");
        }
        Target now = targets.target(enterCd, t.targetId()).orElseThrow();
        if (!editable(now, self)) {
            throw PayrollInputException.conflict(self ? "작성 중인 정산만 고칠 수 있어요(본인 마감 뒤에는 담당자에게 반려를 요청해 주세요)"
                    : "담당자 마감 이후이거나 제외된 정산은 바꿀 수 없어요");
        }
    }

    // ---- 조회 ----

    @Transactional(readOnly = true)
    public Sheet sheet(AuthUser user, Target t, boolean self, String path) {
        String enterCd = user.enterCd();
        privacy.log(user, t.empId(), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, path);
        List<Dependent> deps = store.dependents(enterCd, t.targetId());
        List<Deduction> deds = store.deductions(enterCd, t.targetId());
        List<Evidence> evs = store.evidences(enterCd, t.targetId());
        return new Sheet(t.targetId(), t.year(), t.empId(), t.empNo(), t.empName(), t.stage(), editable(t, self), deps,
                deds, evs, checks(enterCd, t, deps, deds, evs, self));
    }

    @Transactional(readOnly = true)
    public List<Hist> history(AuthUser user, Target t, String path) {
        privacy.log(user, t.empId(), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, path);
        return store.hists(user.enterCd(), t.targetId());
    }

    List<Warning> checks(String enterCd, Target t, List<Dependent> deps, List<Deduction> deds, List<Evidence> evs,
            boolean self) {
        List<Warning> out = new ArrayList<>();
        // 같은 증빙 이중 계상(배분 합계 > 증빙 금액): 저장 때 막지만 남아 있으면 오류로 보인다.
        for (Evidence e : evs) {
            if (e.allocated() > e.totalAmount()) {
                out.add(new Warning("EVIDENCE_OVER", "ERROR", "증빙 '" + e.issuerName() + "'에 연결한 금액 합계가 증빙 금액보다 커요",
                        "EVIDENCE", e.evidenceId()));
            }
        }
        // 중복 후보: 같은 항목·세부·대상자·지급처·시작일·금액. 별개 거래 확인한 행은 뺀다.
        Map<String, List<Deduction>> groups = deds.stream().collect(Collectors.groupingBy(d -> String.join("|",
                d.category(), d.itemKind(), String.valueOf(d.depId()), norm(d.payeeName()), d.paidFrom().toString(),
                String.valueOf(d.amount())), LinkedHashMap::new, Collectors.toList()));
        for (List<Deduction> g : groups.values()) {
            if (g.size() > 1) {
                for (Deduction d : g) {
                    if (d.distinctReason() == null) {
                        out.add(new Warning("DUPLICATE_CANDIDATE", "ERROR", "같은 대상자·지급처·날짜·금액 자료가 "
                                + g.size() + "건 있어요. 중복이면 지우고, 별개 거래면 사유를 남겨 주세요", "DEDUCTION",
                                d.dedId()));
                    }
                }
            }
        }
        for (YeDeductionStore.DependentClash c : store.dependentClashes(enterCd, t.targetId())) {
            out.add(new Warning("DEPENDENT_DUPLICATE", "WARN", self
                    ? "다른 직원도 같은 가족(이름·생년월일)을 기본공제로 등록했어요. 한 사람만 공제받을 수 있어요"
                    : "같은 가족을 " + c.otherEmpName() + "(" + c.otherEmpNo() + ")도 기본공제로 등록했어요",
                    "DEPENDENT", c.depId()));
        }
        for (YeDeductionStore.EvidenceClash c : store.evidenceClashes(enterCd, t.targetId())) {
            out.add(new Warning("EVIDENCE_SHARED", "WARN", self ? "같은 증빙 파일을 다른 직원도 올렸어요. 이중 공제인지 확인해 주세요"
                    : "같은 증빙 파일을 " + c.otherEmpName() + "(" + c.otherEmpNo() + ")도 올렸어요",
                    "EVIDENCE", c.evidenceId()));
        }
        Map<Long, String> names = deps.stream().collect(Collectors.toMap(Dependent::depId, Dependent::name));
        for (LimitRule r : LIMITS) {
            Map<Long, Long> sums = new LinkedHashMap<>();
            for (Deduction d : deds) {
                if (r.category().equals(d.category()) && r.kinds().contains(d.itemKind())) {
                    Long key = r.perPerson() ? (d.depId() == null ? 0L : d.depId()) : 0L;
                    sums.merge(key, d.amount(), Math::addExact);
                }
            }
            if (sums.isEmpty()) {
                continue;
            }
            long max;
            try {
                max = rates.won(r.rateKey(), t.year());
            } catch (LegalRateException | IllegalStateException ex) {
                out.add(new Warning("LIMIT_UNAVAILABLE", "WARN", t.year() + "년 기준판에 " + r.label()
                        + " 한도가 없어 한도 초과를 확인하지 못했어요", null, null));
                continue;
            }
            for (Map.Entry<Long, Long> s : sums.entrySet()) {
                if (s.getValue() > max) {
                    String who = r.perPerson() ? (s.getKey() == 0L ? "본인" : names.getOrDefault(s.getKey(), "대상자")) + " " : "";
                    out.add(new Warning("LIMIT_OVER", "WARN", who + r.label() + " 합계 " + won(s.getValue())
                            + "원이 기준판 한도 " + won(max) + "원을 넘어요. 넘는 금액은 공제되지 않아요",
                            s.getKey() == 0L ? null : "DEPENDENT", s.getKey() == 0L ? null : s.getKey()));
                }
            }
        }
        return out;
    }

    // ---- 인적공제 ----

    @Transactional
    public Dependent saveDependent(AuthUser user, Target t, boolean self, Long depId, DependentReq req) {
        String enterCd = user.enterCd();
        requireEditable(enterCd, t, self);
        if (req == null) {
            throw PayrollInputException.badRequest("부양가족 내용을 보내 주세요");
        }
        String name = blank(req.name());
        List<String> errors = new ArrayList<>();
        if (req.relation() == null || !RELATIONS.contains(req.relation())) {
            errors.add("관계를 골라 주세요");
        }
        if (name == null || name.codePointCount(0, name.length()) > 50) {
            errors.add("이름을 50자 이내로 써 주세요");
        }
        if (req.birthDate() == null) {
            errors.add("생년월일을 써 주세요");
        } else if (req.birthDate().getYear() > t.year()) {
            errors.add("생년월일이 귀속연도 뒤예요");
        }
        if (!errors.isEmpty()) {
            throw PayrollInputException.badRequest(String.join(" / ", errors));
        }
        Dependent before = depId == null ? null : ownDependent(enterCd, t, depId);
        boolean dup = store.dependents(enterCd, t.targetId()).stream().anyMatch(d -> (depId == null || d.depId() != depId)
                &&d.name().equals(name) && d.birthDate().equals(req.birthDate()));
        if (dup) {
            throw PayrollInputException.conflict("같은 이름·생년월일의 부양가족이 이미 있어요");
        }
        Dependent d = new Dependent(depId == null ? 0 : depId, t.targetId(), req.relation(), name, req.birthDate(),
                !Boolean.FALSE.equals(req.basic()), Boolean.TRUE.equals(req.disabled()),
                Boolean.TRUE.equals(req.woman()), Boolean.TRUE.equals(req.singleParent()),
                before == null ? "MANUAL" : before.inputSource());
        long id;
        if (before == null) {
            id = store.insertDependent(enterCd, d, user.loginId());
        } else {
            store.updateDependent(enterCd, d, user.loginId());
            id = depId;
        }
        Dependent after = store.dependent(enterCd, id).orElseThrow();
        store.hist(enterCd, t.targetId(), "DEPENDENT", id, before == null ? "CREATE" : "UPDATE", text(before),
                text(after), self ? null : "관리자 대리 등록", user.loginId());
        return after;
    }

    @Transactional
    public void deleteDependent(AuthUser user, Target t, boolean self, long depId) {
        String enterCd = user.enterCd();
        requireEditable(enterCd, t, self);
        Dependent before = ownDependent(enterCd, t, depId);
        if (store.deductionCountOf(enterCd, depId) > 0) {
            throw PayrollInputException.conflict("이 가족에 연결된 공제 자료가 있어요. 먼저 그 자료를 지우거나 대상자를 바꿔 주세요");
        }
        store.deleteDependent(enterCd, depId);
        store.hist(enterCd, t.targetId(), "DEPENDENT", depId, "DELETE", text(before), null,
                self ? null : "관리자 대리 등록", user.loginId());
    }

    private Dependent ownDependent(String enterCd, Target t, long depId) {
        return store.dependent(enterCd, depId).filter(d -> d.targetId() == t.targetId())
                .orElseThrow(() -> PayrollInputException.notFound("부양가족을 찾을 수 없어요"));
    }

    // ---- 공제 자료 ----

    /** 수기·가져오기 공통 검사. 오류 문구 목록(비면 통과). 금액 값은 문구에 쓰지 않는다. */
    List<String> validate(String enterCd, Target t, DeductionReq req, long dedId) {
        List<String> errors = new ArrayList<>();
        if (req == null) {
            return List.of("공제 자료 내용을 보내 주세요");
        }
        List<String> kinds = req.category() == null ? null : KINDS.get(req.category());
        if (kinds == null) {
            errors.add("공제 항목을 골라 주세요");
        } else if (req.itemKind() == null || !kinds.contains(req.itemKind())) {
            errors.add("세부 구분을 골라 주세요");
        }
        String payee = blank(req.payeeName());
        if (payee == null || payee.codePointCount(0, payee.length()) > 100) {
            errors.add("지급처를 100자 이내로 써 주세요");
        }
        String biz = bizNo(req.payeeBizNo());
        if (biz != null && !biz.matches("^[0-9]{10}$")) {
            errors.add("지급처 사업자등록번호는 숫자 10자리로 써 주세요");
        }
        if (req.amount() == null || req.amount() <= 0) {
            errors.add("금액은 1원 이상이어야 해요");
        }
        Integer dy = req.donationYear();
        if (dy != null && !"DONATION".equals(req.category())) {
            errors.add("기부 연도는 기부금에만 써요");
        } else if (dy != null && (dy < 2000 || dy > t.year())) {
            errors.add("기부 연도는 2000년부터 귀속연도(" + t.year() + "년)까지예요");
        }
        int dateYear = dy == null ? t.year() : dy;
        if (req.paidFrom() == null || req.paidTo() == null) {
            errors.add("사용(납입) 기간을 써 주세요");
        } else if (req.paidTo().isBefore(req.paidFrom())) {
            errors.add("사용 기간 종료일이 시작일보다 빨라요");
        } else if (req.paidFrom().getYear() != dateYear || req.paidTo().getYear() != dateYear) {
            errors.add(dy == null ? "사용 기간은 귀속연도(" + t.year() + "년) 안이어야 해요"
                    : "이월 기부금의 기간은 기부 연도(" + dy + "년) 안이어야 해요");
        }
        String memo = blank(req.memo());
        if (memo != null && memo.codePointCount(0, memo.length()) > 500) {
            errors.add("메모는 500자 이내로 써 주세요");
        }
        if (req.depId() != null && store.dependent(enterCd, req.depId())
                .filter(d -> d.targetId() == t.targetId()).isEmpty()) {
            errors.add("대상자(부양가족)를 찾을 수 없어요");
        }
        if (req.evidenceId() != null) {
            Evidence e = store.evidence(enterCd, req.evidenceId()).filter(v -> v.targetId() == t.targetId())
                    .orElse(null);
            if (e == null) {
                errors.add("증빙을 찾을 수 없어요");
            } else if (req.amount() != null && req.amount() > 0
                    && Math.addExact(store.allocated(enterCd, e.evidenceId(), dedId), req.amount()) > e.totalAmount()) {
                errors.add("증빙 '" + e.issuerName() + "'에 연결한 금액 합계가 증빙 금액을 넘어요(같은 증빙 이중 계상)");
            }
        }
        return errors;
    }

    Deduction toDeduction(long dedId, Target t, DeductionReq req, String source) {
        return new Deduction(dedId, t.targetId(), req.category(), req.itemKind(), req.depId(), blank(req.payeeName()),
                bizNo(req.payeeBizNo()), req.paidFrom(), req.paidTo(), req.amount(), req.donationYear(),
                req.evidenceId(), source, null, blank(req.memo()));
    }

    @Transactional
    public Deduction saveDeduction(AuthUser user, Target t, boolean self, Long dedId, DeductionReq req) {
        String enterCd = user.enterCd();
        requireEditable(enterCd, t, self);
        Deduction before = dedId == null ? null : ownDeduction(enterCd, t, dedId);
        if (before != null && req != null && !before.category().equals(req.category())) {
            throw PayrollInputException.badRequest("공제 항목은 바꿀 수 없어요. 지우고 새로 등록해 주세요");
        }
        List<String> errors = validate(enterCd, t, req, dedId == null ? 0 : dedId);
        if (!errors.isEmpty()) {
            throw PayrollInputException.badRequest(String.join(" / ", errors));
        }
        Deduction d = toDeduction(dedId == null ? 0 : dedId, t, req, before == null ? "MANUAL" : before.inputSource());
        long id;
        if (before == null) {
            id = store.insertDeduction(enterCd, d, user.loginId());
        } else {
            store.updateDeduction(enterCd, d, user.loginId());
            id = dedId;
        }
        Deduction after = store.deduction(enterCd, id).orElseThrow();
        store.hist(enterCd, t.targetId(), "DEDUCTION", id, before == null ? "CREATE" : "UPDATE", text(before),
                text(after), self ? null : "관리자 대리 등록", user.loginId());
        return after;
    }

    @Transactional
    public void deleteDeduction(AuthUser user, Target t, boolean self, long dedId) {
        String enterCd = user.enterCd();
        requireEditable(enterCd, t, self);
        Deduction before = ownDeduction(enterCd, t, dedId);
        store.deleteDeduction(enterCd, dedId);
        store.hist(enterCd, t.targetId(), "DEDUCTION", dedId, "DELETE", text(before), null,
                self ? null : "관리자 대리 등록", user.loginId());
    }

    /** 중복 후보를 별개 거래로 확인한다. 사유·작업자·시각을 이력에 남긴다. */
    @Transactional
    public Deduction confirmDistinct(AuthUser user, Target t, boolean self, long dedId, DistinctReq req) {
        String enterCd = user.enterCd();
        requireEditable(enterCd, t, self);
        String reason = req == null ? null : blank(req.reason());
        if (reason == null || reason.codePointCount(0, reason.length()) > 500) {
            throw PayrollInputException.badRequest("별개 거래인 사유를 500자 이내로 써 주세요");
        }
        Deduction before = ownDeduction(enterCd, t, dedId);
        store.setDistinct(enterCd, dedId, reason, user.loginId());
        Deduction after = store.deduction(enterCd, dedId).orElseThrow();
        store.hist(enterCd, t.targetId(), "DEDUCTION", dedId, "DISTINCT", text(before), text(after), reason,
                user.loginId());
        return after;
    }

    private Deduction ownDeduction(String enterCd, Target t, long dedId) {
        return store.deduction(enterCd, dedId).filter(d -> d.targetId() == t.targetId())
                .orElseThrow(() -> PayrollInputException.notFound("공제 자료를 찾을 수 없어요"));
    }

    // ---- 증빙 ----

    @Transactional
    public Evidence addEvidence(AuthUser user, Target t, boolean self, EvidenceUpload up) {
        String enterCd = user.enterCd();
        requireEditable(enterCd, t, self);
        byte[] content = up == null ? null : up.content();
        if (content == null || content.length == 0) {
            throw PayrollInputException.badRequest("빈 파일은 올릴 수 없어요");
        }
        if (content.length > MAX_EVIDENCE_BYTES) {
            throw new PayrollInputException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "증빙 파일은 " + (MAX_EVIDENCE_BYTES / (1024 * 1024)) + "MB 이하만 올릴 수 있어요");
        }
        FileKind kind = FileKind.detect(content).orElseThrow(() -> new PayrollInputException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE, "증빙은 PDF·PNG·JPG 파일만 올릴 수 있어요"));
        String issuer = blank(up.issuerName());
        String docNo = blank(up.docNo());
        if (issuer == null || issuer.codePointCount(0, issuer.length()) > 100) {
            throw PayrollInputException.badRequest("발급처를 100자 이내로 써 주세요");
        }
        if (docNo != null && docNo.length() > 50) {
            throw PayrollInputException.badRequest("문서번호는 50자 이내로 써 주세요");
        }
        if (up.totalAmount() == null || up.totalAmount() <= 0) {
            throw PayrollInputException.badRequest("증빙 금액은 1원 이상이어야 해요");
        }
        String sha = LaborAgreementService.sha256(content);
        store.sameEvidence(enterCd, t.targetId(), sha, issuer, docNo).ifPresent(id -> {
            throw PayrollInputException.conflict("같은 증빙(파일 또는 발급처·문서번호)이 이미 올라가 있어요");
        });
        long id = store.insertEvidence(enterCd, t.targetId(), issuer, docNo, up.totalAmount(),
                LaborAgreementService.cleanName(up.fileName(), kind), kind.contentType, content, sha, user.loginId());
        Evidence after = store.evidence(enterCd, id).orElseThrow();
        store.hist(enterCd, t.targetId(), "EVIDENCE", id, "CREATE", null, evidenceText(after),
                self ? null : "관리자 대리 등록", user.loginId());
        return after;
    }

    @Transactional
    public void deleteEvidence(AuthUser user, Target t, boolean self, long evidenceId) {
        String enterCd = user.enterCd();
        requireEditable(enterCd, t, self);
        Evidence before = store.evidence(enterCd, evidenceId).filter(e -> e.targetId() == t.targetId())
                .orElseThrow(() -> PayrollInputException.notFound("증빙을 찾을 수 없어요"));
        if (before.allocated() > 0) {
            throw PayrollInputException.conflict("이 증빙에 연결된 공제 자료가 있어요. 먼저 연결을 풀어 주세요");
        }
        store.deleteEvidence(enterCd, evidenceId);
        store.hist(enterCd, t.targetId(), "EVIDENCE", evidenceId, "DELETE", evidenceText(before), null,
                self ? null : "관리자 대리 등록", user.loginId());
    }

    @Transactional(readOnly = true)
    public EvidenceFile evidenceFile(AuthUser user, Target t, long evidenceId, String path) {
        String enterCd = user.enterCd();
        boolean own = store.evidence(enterCd, evidenceId).filter(e -> e.targetId() == t.targetId()).isPresent();
        if (!own) {
            privacy.log(user, t.empId(), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD,
                    PrivacyAccessLog.Result.DENIED, path);
            throw PayrollInputException.notFound("증빙을 찾을 수 없어요");
        }
        EvidenceFile file = store.evidenceFile(enterCd, evidenceId).orElseThrow();
        privacy.log(user, t.empId(), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.DOWNLOAD,
                PrivacyAccessLog.Result.SUCCESS, path);
        return file;
    }

    // ---- 도움 ----

    static String text(Object o) {
        return o == null ? null : o.toString();
    }

    private static String evidenceText(Evidence e) {
        return "Evidence[issuer=" + e.issuerName() + ", docNo=" + e.docNo() + ", totalAmount=" + e.totalAmount()
                + ", fileName=" + e.fileName() + ", sha256=" + e.sha256() + "]";
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static String bizNo(String s) {
        String b = blank(s);
        return b == null ? null : b.replace("-", "");
    }

    private static String norm(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }

    private static String won(long v) {
        return String.format(Locale.ROOT, "%,d", v);
    }
}
