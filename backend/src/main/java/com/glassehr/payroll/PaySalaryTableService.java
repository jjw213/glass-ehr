package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PaySalaryTableStore.Cell;
import com.glassehr.payroll.PaySalaryTableStore.Follower;
import com.glassehr.payroll.PaySalaryTableStore.Grade;
import com.glassehr.payroll.PaySalaryTableStore.Version;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 직급·호봉별 급여표(#513). 적용 시작일별 버전과 버전마다 직급(JOB_GRADE)×호봉 금액. 법인은 세션에서만 꺼내고 다른 법인 버전은 404.
 * <ul>
 *   <li>회사가 정하는 임금표라 법정 수치·산식이 없다. 일괄 인상의 원 단위 맺음(단위·방식)은 회사마다 달라 요청마다 고른다(기본 1원 버림).</li>
 *   <li>버전 기간은 겹칠 수 없다. 새 버전이 열린 앞 버전 뒤에서 시작하면 앞 버전을 새 시작일 전날로 닫는다(사원 임금 이력과 같은 규칙,
 *       닫는 날이 확정된 급여 월이면 409). 시작일이 같거나 뒤인 버전과 겹치면 409.</li>
 *   <li>사원 적용: 임금 이력이 '급여표 따름'이면 급여 계산이 그 달 기준일에 유효한 버전 금액을 쓰고, 아니면 개인 임금 이력 금액이 우선이다.</li>
 * </ul>
 */
@Service
public class PaySalaryTableService {

    /** 일괄 인상 원 단위 맺음 단위(원). */
    static final Set<Long> UNITS = Set.of(1L, 10L, 100L, 1000L, 10000L);
    private static final Map<String, RoundingMode> ROUNDINGS = Map.of("DOWN", RoundingMode.DOWN,
            "HALF_UP", RoundingMode.HALF_UP, "UP", RoundingMode.UP);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    /** 인상률 범위(%): 0 이하로 깎는 것(-100% 이하)은 막고, 소수 둘째 자리까지. 법정 수치가 아니라 입력 형식. */
    private static final BigDecimal RATE_MIN = BigDecimal.valueOf(-100);
    private static final BigDecimal RATE_MAX = BigDecimal.valueOf(1000);
    private static final int STEP_MAX = 999;
    private static final int NOTE_MAX = 200;

    private final PaySalaryTableStore store;
    private final PayEmpInfoService empInfo;
    /** 급여 월 마감 확인(삭제). 단위 테스트에서는 없을 수 있다. */
    private final WorkPeriodGuard periods;

    @Autowired
    public PaySalaryTableService(PaySalaryTableStore store, PayEmpInfoService empInfo, WorkPeriodGuard periods) {
        this.store = store;
        this.empInfo = empInfo;
        this.periods = periods;
    }

    /** 일괄 인상: 기준 버전 금액에 율(%) 또는 금액(원)을 더한다. */
    public record Raise(Long baseTableId, String mode, BigDecimal value, Long unit, String rounding) {
    }

    /** 새 버전. cells 를 직접 넣거나 raise 로 기준 버전에서 만든다(둘 중 하나). */
    public record VersionRequest(LocalDate effectiveFrom, String note, List<Cell> cells, Raise raise) {
    }

    public record CellDiff(String jobGradeCode, int step, Long before, long after) {
    }

    /** 사원 임금 이력 한 건의 변경 전후(그 이력이 새 버전 기간에 닿는 첫날 기준). */
    public record EmpDiff(long empId, String empNo, String empName, String wageType, String jobGradeCode, int step,
            LocalDate from, Long before, Long after) {
    }

    /** 저장 전 비교. closePrevious 는 새 시작일 전날로 닫을 앞 버전(없으면 null). */
    public record Preview(LocalDate effectiveFrom, Version closePrevious, List<CellDiff> cells,
            List<EmpDiff> employees, List<String> warnings) {
    }

    public record Detail(Version version, List<Cell> cells) {
    }

    public record Overview(List<Version> versions, List<Grade> grades) {
    }

    @Transactional(readOnly = true)
    public Overview list(AuthUser user) {
        return new Overview(store.versions(user.enterCd()), store.grades(user.enterCd()));
    }

    @Transactional(readOnly = true)
    public Detail detail(AuthUser user, long id) {
        String enterCd = user.enterCd();
        Version v = store.version(enterCd, id).orElseThrow(PaySalaryTableService::notFound);
        return new Detail(v, store.cells(enterCd, id));
    }

    @Transactional(readOnly = true)
    public Preview preview(AuthUser user, VersionRequest req) {
        return plan(user.enterCd(), req).preview();
    }

    @Transactional
    public Detail create(AuthUser user, VersionRequest req) {
        String enterCd = user.enterCd();
        store.lock(enterCd);
        Plan p = plan(enterCd, req);
        if (p.preview().closePrevious() != null) {
            Version c = p.preview().closePrevious();
            store.updateTo(enterCd, c.id(), c.effectiveTo(), user.loginId());
        }
        long id = store.insertVersion(enterCd, p.from(), p.note(), user.loginId());
        store.insertCells(enterCd, id, p.from(), p.cells());
        return detail(user, id);
    }

    /**
     * 가장 최근 버전만 지운다(중간 버전을 지우면 기간에 구멍이 생긴다). 시작 달이 확정된 급여 월이면 409.
     * 앞 버전이 이 버전 전날로 닫혀 있으면 다시 연다.
     */
    @Transactional
    public void delete(AuthUser user, long id) {
        String enterCd = user.enterCd();
        store.lock(enterCd);
        Version v = store.version(enterCd, id).orElseThrow(PaySalaryTableService::notFound);
        List<Version> all = store.versions(enterCd);
        if (all.stream().anyMatch(o -> o.effectiveFrom().isAfter(v.effectiveFrom()))) {
            throw PayrollInputException.conflict("가장 최근 급여표 버전만 지울 수 있어요");
        }
        if (periods != null) {
            YearMonth start = YearMonth.from(v.effectiveFrom());
            periods.latestLocked(enterCd, WorkPeriodKind.PAYROLL_MONTH).filter(last -> !start.isAfter(last))
                    .ifPresent(last -> {
                        throw PayrollInputException.conflict("이미 확정된 급여 월(" + last + "까지)에 쓰인 급여표라 지울 수 없어요");
                    });
        }
        LocalDate dayBefore = v.effectiveFrom().minusDays(1);
        all.stream().filter(o -> dayBefore.equals(o.effectiveTo())).findFirst()
                .ifPresent(prev -> store.updateTo(enterCd, prev.id(), null, user.loginId()));
        store.delete(enterCd, id);
    }

    // ---- 계획(검사 + 비교) ----

    record Plan(LocalDate from, String note, List<Cell> cells, Preview preview) {
    }

    private Plan plan(String enterCd, VersionRequest req) {
        if (req == null) {
            throw PayrollInputException.badRequest("급여표 내용을 넣어 주세요");
        }
        PayEmpInfoService.period(req.effectiveFrom(), null);
        LocalDate from = req.effectiveFrom();
        String note = PayEmpInfoService.text(req.note(), NOTE_MAX, "메모");
        List<Version> versions = store.versions(enterCd);
        Version row = new Version(0L, from, null, note, 0);
        List<Version> close = empInfo.requireCloseOpen(enterCd, row,
                PayEmpInfoService.closeBefore(row, versions, x -> true, Version::withTo, "급여표"));
        Set<String> grades = store.grades(enterCd).stream().map(Grade::code).collect(Collectors.toSet());
        List<Cell> cells;
        if (req.raise() != null) {
            if (req.cells() != null && !req.cells().isEmpty()) {
                throw PayrollInputException.badRequest("금액 직접 입력과 일괄 인상 중 하나만 골라 주세요");
            }
            Raise r = req.raise();
            if (r.baseTableId() == null) {
                throw PayrollInputException.badRequest("인상 기준 급여표 버전을 골라 주세요");
            }
            store.version(enterCd, r.baseTableId()).orElseThrow(PaySalaryTableService::notFound);
            cells = raise(store.cells(enterCd, r.baseTableId()), r);
        } else {
            cells = req.cells();
        }
        cells = validCells(cells, grades);
        // 변경 전: 새 시작일에 지금 유효한 버전(없으면 비교할 금액 없음)
        Optional<Version> current = versions.stream().filter(v -> v.covers(from)).findFirst();
        Map<String, Long> before = new HashMap<>();
        current.ifPresent(v -> store.cells(enterCd, v.id()).forEach(c -> before.put(key(c.jobGradeCode(), c.step()), c.amount())));
        Preview p = compare(from, close.isEmpty() ? null : close.get(0), before, cells, store.followers(enterCd),
                (grade, step, day) -> store.amountOn(enterCd, grade, step, day).orElse(null));
        return new Plan(from, note, cells, p);
    }

    /** 그 날 지금 유효한 금액(없으면 null). */
    interface CurrentAmount {
        Long on(String grade, int step, LocalDate day);
    }

    /**
     * 변경 전후 비교. 새 버전은 항상 가장 뒤 버전이라 [from, 계속) 기간이다. 그 기간에 닿는 '급여표 따름' 임금 이력마다
     * 닿는 첫날 기준 지금 금액(before)과 새 금액(after)을 보인다. 새 버전에 직급·호봉 칸이 없으면 경고한다.
     */
    static Preview compare(LocalDate from, Version closePrevious, Map<String, Long> before, List<Cell> cells,
            List<Follower> followers, CurrentAmount current) {
        Map<String, Long> after = new HashMap<>();
        List<CellDiff> diffs = new ArrayList<>();
        for (Cell c : cells) {
            after.put(key(c.jobGradeCode(), c.step()), c.amount());
            diffs.add(new CellDiff(c.jobGradeCode(), c.step(), before.get(key(c.jobGradeCode(), c.step())), c.amount()));
        }
        List<EmpDiff> emps = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (Follower f : followers) {
            if (f.effectiveTo() != null && f.effectiveTo().isBefore(from)) {
                continue;
            }
            LocalDate day = f.effectiveFrom().isAfter(from) ? f.effectiveFrom() : from;
            Long now = current.on(f.jobGradeCode(), f.step(), day);
            Long next = after.get(key(f.jobGradeCode(), f.step()));
            emps.add(new EmpDiff(f.empId(), f.empNo(), f.empName(), f.wageType(), f.jobGradeCode(), f.step(), day,
                    now, next));
            if (next == null) {
                warnings.add(f.empName() + "(" + f.empNo() + ")의 " + f.jobGradeCode() + " " + f.step()
                        + "호봉 금액이 새 급여표에 없어요. 급여 계산에서 임금이 빠져요");
            }
        }
        return new Preview(from, closePrevious, diffs, emps, warnings);
    }

    /**
     * 일괄 인상. 율: 기준 금액 × (100 + 율) ÷ 100, 금액: 기준 금액 + 금액. 율은 고른 단위·방식으로 맺는다(회사 임금 정함, 법정 산식 없음).
     * BigDecimal 로 계산하고 원 정수로 돌려준다(부동소수점 금지).
     */
    static List<Cell> raise(List<Cell> base, Raise r) {
        if (base.isEmpty()) {
            throw PayrollInputException.badRequest("인상 기준 급여표에 금액이 없어요");
        }
        java.util.function.LongUnaryOperator f = raiser(r.mode(), r.value(), r.unit(), r.rounding());
        List<Cell> out = new ArrayList<>();
        for (Cell c : base) {
            out.add(new Cell(c.jobGradeCode(), c.step(), f.applyAsLong(c.amount())));
        }
        return out;
    }

    /**
     * 금액 하나에 적용할 인상 함수(형식 검사 포함). 급여표 일괄 인상과 연봉 인상 시뮬레이션(#514)이 같이 쓴다.
     * 율: 기준 × (100 + 율) ÷ 100 을 단위·방식으로 맺음, 금액: 기준 + 금액(원). 0원 미만이 되면 400.
     */
    static java.util.function.LongUnaryOperator raiser(String raiseMode, BigDecimal value, Long unitValue,
            String rounding) {
        if (value == null) {
            throw PayrollInputException.badRequest("인상률이나 인상 금액을 넣어 주세요");
        }
        long unit = unitValue == null ? 1L : unitValue;
        if (!UNITS.contains(unit)) {
            throw PayrollInputException.badRequest("맺음 단위는 1·10·100·1,000·10,000원 중 하나예요");
        }
        RoundingMode mode = ROUNDINGS.get(rounding == null ? "DOWN" : rounding);
        if (mode == null) {
            throw PayrollInputException.badRequest("맺음 방식은 버림·반올림·올림 중 하나예요");
        }
        switch (raiseMode == null ? "" : raiseMode) {
            case "RATE" -> {
                if (value.scale() > 2 || value.compareTo(RATE_MIN) <= 0 || value.compareTo(RATE_MAX) > 0) {
                    throw PayrollInputException.badRequest("인상률(%)은 -100 초과 1000 이하, 소수 둘째 자리까지 넣어 주세요");
                }
                BigDecimal factor = HUNDRED.add(value);
                BigDecimal u = BigDecimal.valueOf(unit);
                return base -> {
                    BigDecimal raw = BigDecimal.valueOf(base).multiply(factor).divide(HUNDRED);
                    long amt = raw.divide(u, 0, mode).multiply(u).longValueExact();
                    return PayEmpInfoService.amount(amt, "인상 후 금액");
                };
            }
            case "AMOUNT" -> {
                long add;
                try {
                    add = value.longValueExact();
                } catch (ArithmeticException e) {
                    throw PayrollInputException.badRequest("인상 금액은 원 단위 정수로 넣어 주세요");
                }
                return base -> {
                    long amt;
                    try {
                        amt = Math.addExact(base, add);
                    } catch (ArithmeticException e) {
                        throw PayrollInputException.badRequest("인상 후 금액이 너무 커요");
                    }
                    if (amt < 0) {
                        throw PayrollInputException.badRequest("인상 후 금액이 0원보다 작아지는 칸이 있어요");
                    }
                    return PayEmpInfoService.amount(amt, "인상 후 금액");
                };
            }
            default -> throw PayrollInputException.badRequest("인상 방식은 율(%) 또는 금액(원)이에요");
        }
    }

    static List<Cell> validCells(List<Cell> cells, Set<String> grades) {
        if (cells == null || cells.isEmpty()) {
            throw PayrollInputException.badRequest("직급·호봉 금액을 하나 이상 넣어 주세요");
        }
        Set<String> seen = new HashSet<>();
        List<Cell> out = new ArrayList<>();
        for (Cell c : cells) {
            if (c == null || c.jobGradeCode() == null || !grades.contains(c.jobGradeCode())) {
                throw PayrollInputException.badRequest("직급은 공통코드 직급(JOB_GRADE)에 있는 코드만 넣을 수 있어요");
            }
            if (c.step() < 1 || c.step() > STEP_MAX) {
                throw PayrollInputException.badRequest("호봉은 1~" + STEP_MAX + " 사이 정수로 넣어 주세요");
            }
            if (!seen.add(key(c.jobGradeCode(), c.step()))) {
                throw PayrollInputException.badRequest(c.jobGradeCode() + " " + c.step() + "호봉이 두 번 있어요");
            }
            out.add(new Cell(c.jobGradeCode(), c.step(), PayEmpInfoService.amount(c.amount(), "급여표 금액")));
        }
        out.sort(Comparator.comparing(Cell::jobGradeCode).thenComparingInt(Cell::step));
        return out;
    }

    private static String key(String grade, int step) {
        return grade + "#" + step;
    }

    static PayrollInputException notFound() {
        return PayrollInputException.notFound("급여표 버전을 찾을 수 없어요");
    }
}
