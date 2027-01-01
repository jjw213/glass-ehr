package com.glassehr.payroll;

import com.glassehr.attendance.AnnualLeaveUnpaidService;
import com.glassehr.attendance.AnnualLeaveUnpaidService.UnpaidDays;
import com.glassehr.auth.AuthUser;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.overtime.OvertimeCompensationService;
import com.glassehr.overtime.OvertimeDtos.ExpiredCompLeaveView;
import com.glassehr.payroll.PayrollInputStore.Row;
import com.glassehr.payroll.PayrollInputWriter.Outcome;
import com.glassehr.payroll.PayrollInputWriter.Result;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여 입력 원장 API 업무(#216). 법인은 세션에서만 꺼낸다. 쓰기는 모두 {@link PayrollInputWriter}를 거친다.
 * <ul>
 *   <li>조회: 급여 모듈이 귀속월 ACTIVE 행(출처·근거 포함)을 읽는다.</li>
 *   <li>수기 입력: 그 달 값(source_ref = 귀속월) 또는 마감 뒤 소급 조정(source_ref = 원래 월, 귀속월보다 앞)</li>
 *   <li>보상휴가 기한 경과 미사용분 반영(근로기준법 제57조): 귀속월 말일(오늘이 더 이르면 오늘)까지 기한이 지난 미사용분을
 *       아직 다른 귀속월에 넣지 않은 것만 넣는다. 늦게 발견한 것은 열린 다음 귀속월로 들어간다.</li>
 * </ul>
 */
@Service
public class PayrollInputService {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    private final PayrollInputStore store;
    private final PayrollInputWriter writer;
    private final EmployeeRepository employees;
    private final OvertimeCompensationService compLeaves;
    private final AnnualLeaveUnpaidService annualLeaves;
    private final Clock clock;

    @Autowired
    public PayrollInputService(PayrollInputStore store, PayrollInputWriter writer, EmployeeRepository employees,
            OvertimeCompensationService compLeaves, AnnualLeaveUnpaidService annualLeaves) {
        this(store, writer, employees, compLeaves, annualLeaves, Clock.system(SEOUL));
    }

    PayrollInputService(PayrollInputStore store, PayrollInputWriter writer, EmployeeRepository employees,
            OvertimeCompensationService compLeaves, AnnualLeaveUnpaidService annualLeaves, Clock clock) {
        this.store = store;
        this.writer = writer;
        this.employees = employees;
        this.compLeaves = compLeaves;
        this.annualLeaves = annualLeaves;
        this.clock = clock;
    }

    /**
     * 수기 입력. originalMonth 가 없으면 그 달 값, 있으면 그 월에 대한 소급 조정(귀속월보다 앞이어야 함).
     * valueDen 은 일(DAY) 항목의 분수 일수 분모(#426, 예: 1.5일 = value 3, valueDen 2). 없으면 1.
     */
    public record ManualRequest(Long empId, String payMonth, String itemCode, Long value, String originalMonth,
            String reason, Long valueDen) {

        public ManualRequest(Long empId, String payMonth, String itemCode, Long value, String originalMonth,
                String reason) {
            this(empId, payMonth, itemCode, value, originalMonth, reason, null);
        }
    }

    public record CancelRequest(String reason) {
    }

    public record CollectResult(YearMonth month, LocalDate asOf, Map<Outcome, Integer> outcomes, int skippedPosted) {
    }

    @Transactional(readOnly = true)
    public List<Row> list(AuthUser user, YearMonth month, Long empId, boolean includeCancelled) {
        return store.list(user.enterCd(), month, empId, includeCancelled);
    }

    @Transactional
    public Row manual(AuthUser user, ManualRequest req) {
        if (req == null || req.empId() == null || req.value() == null) {
            throw PayrollInputException.badRequest("사원·값을 보내 주세요");
        }
        String enterCd = user.enterCd();
        employees.findByEnterCdAndEmpId(enterCd, req.empId())
                .orElseThrow(() -> PayrollInputException.notFound("사원을 찾을 수 없어요"));
        if (req.itemCode() == null || req.itemCode().isBlank()) {
            throw PayrollInputException.badRequest("급여 입력 항목을 골라 주세요");
        }
        // 시스템 수량 항목(근태 집계 등)이 아니면 급여항목 관리(#297)의 금액 항목이어야 한다(Writer 가 검사).
        PayrollInputItem item = PayrollInputItem.of(req.itemCode()).orElse(null);
        YearMonth payMonth = month(req.payMonth());
        YearMonth original = req.originalMonth() == null || req.originalMonth().isBlank() ? payMonth
                : month(req.originalMonth());
        if (original.isAfter(payMonth)) {
            throw PayrollInputException.badRequest("소급 조정의 원래 월은 귀속월보다 앞이어야 해요");
        }
        // 4대보험 정산은 환급(음수)이 그 달 공제에서 빠질 수 있다(#418).
        if (req.value() < 0 && original.equals(payMonth) && (item == null || item.settledInsurance() == null)) {
            throw PayrollInputException.badRequest("음수 값은 앞 달 소급 조정에서만 넣을 수 있어요");
        }
        long den = req.valueDen() == null ? 1L : req.valueDen();
        if (den != 1L && (item == null || !"DAY".equals(item.unit()))) {
            throw PayrollInputException.badRequest("분수 값은 일 단위 항목에만 넣을 수 있어요");
        }
        Result r = item != null && "DAY".equals(item.unit())
                ? writer.putDays(enterCd, req.empId(), payMonth, item, req.value(), den, PayrollInputSource.MANUAL,
                        PayrollInputStore.month(original), req.reason(), user.loginId())
                : item != null
                ? writer.put(enterCd, req.empId(), payMonth, item, req.value(), PayrollInputSource.MANUAL,
                        PayrollInputStore.month(original), req.reason(), user.loginId())
                : writer.putPayItem(enterCd, req.empId(), payMonth, req.itemCode().strip(), req.value(),
                        PayrollInputSource.MANUAL, PayrollInputStore.month(original), req.reason(), user.loginId());
        if (r.inputId() == null) {
            throw PayrollInputException.badRequest("넣을 값이 없어요(0)");
        }
        return store.find(enterCd, r.inputId()).orElseThrow();
    }

    @Transactional
    public Row cancel(AuthUser user, long inputId, CancelRequest req) {
        Row row = store.find(user.enterCd(), inputId)
                .orElseThrow(() -> PayrollInputException.notFound("급여 입력 행을 찾을 수 없어요"));
        if (PayrollInputSource.RETRO.name().equals(row.sourceType())) {
            throw PayrollInputException.conflict("소급 원장 행은 개별 취소할 수 없어요. 소급 반영 내역에서 해당 반영 건을 취소해 주세요");
        }
        return writer.cancel(user.enterCd(), inputId, req == null ? null : req.reason(), user.loginId());
    }

    /** 보상휴가 기한 경과 미사용분을 귀속월 원장에 넣는다(같은 발생 내역은 한 귀속월에만). */
    @Transactional
    public CollectResult collectExpiredCompLeave(AuthUser user, YearMonth month) {
        String enterCd = user.enterCd();
        LocalDate today = LocalDate.now(clock);
        LocalDate asOf = month.atEndOfMonth().isBefore(today) ? month.atEndOfMonth() : today;
        if (asOf.isBefore(month.atDay(1))) {
            throw PayrollInputException.badRequest("아직 시작하지 않은 귀속월이에요");
        }
        Map<Outcome, Integer> outcomes = new EnumMap<>(Outcome.class);
        int skipped = 0;
        for (ExpiredCompLeaveView g : compLeaves.expiredUnused(enterCd, asOf)) {
            String ref = Long.toString(g.grantId());
            // 발생 내역 행은 귀속월과 무관한 공통 잠금이다. 잠근 뒤 검사해야 서로 다른 월의 동시 수집도 직렬화된다.
            compLeaves.lockGrant(enterCd, g.grantId());
            if (store.activeInOtherMonth(enterCd, g.empId(), month, PayrollInputSource.COMP_LEAVE, ref,
                    PayrollInputItem.COMP_LEAVE_EXPIRED_MIN.name())) {
                skipped++;
                continue;
            }
            Result r = writer.put(enterCd, g.empId(), month, PayrollInputItem.COMP_LEAVE_EXPIRED_MIN,
                    g.remainingMinutes(), PayrollInputSource.COMP_LEAVE, ref,
                    "보상휴가 " + g.workDate() + " 근로분, 사용기한 " + g.expiresOn() + " 경과", user.loginId());
            outcomes.merge(r.outcome(), 1, Integer::sum);
        }
        return new CollectResult(month, asOf, outcomes, skipped);
    }

    /**
     * 연차 미사용 일수를 귀속월 원장에 넣는다(#426). 귀속월 말일(오늘이 더 이르면 오늘)까지 소멸한 연차(근로기준법 제60조
     * 제7항)와 퇴직으로 쓰지 못한 연차 중 아직 다른 귀속월에 넣지 않은 것만 넣는다(보상휴가 반영과 같은 규칙 — 늦게 발견한
     * 것은 열린 다음 귀속월로). 근로기준법 제61조로 보상 의무가 없는 소멸분(촉진 완료)은 넣지 않고 promotionExempt 로 센다.
     * 근태를 구독하지 않아 연차 원장이 비어 있으면 넣을 것이 없다 — 일수는 수기·엑셀로 넣는다.
     */
    @Transactional
    public AnnualLeaveCollectResult collectAnnualLeaveUnused(AuthUser user, YearMonth month) {
        String enterCd = user.enterCd();
        LocalDate asOf = asOf(month);
        Map<Outcome, Integer> outcomes = new EnumMap<>(Outcome.class);
        int skipped = 0;
        int exempt = 0;
        Long lockedEmpId = null;
        for (UnpaidDays u : annualLeaves.unpaid(enterCd, ANNUAL_LEAVE_FROM, asOf)) {
            // findUnpaidCandidates의 사원 번호 순으로 잠가 서로 다른 귀속월도 중복 검사부터 저장까지 직렬화한다.
            if (lockedEmpId == null || lockedEmpId != u.empId()) {
                employees.findForUpdate(enterCd, u.empId())
                        .orElseThrow(() -> PayrollInputException.notFound("사원을 찾을 수 없어요"));
                lockedEmpId = u.empId();
            }
            if (u.promotionExempt()) {
                exempt++;
                // 근로기준법 제61조: 뒤늦게 촉진 완료가 확인되면 같은 귀속월의 기존 입력을 취소한다.
                if (store.findActive(enterCd, u.empId(), month, PayrollInputSource.ATTENDANCE, u.ref(),
                        PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY.name()).isPresent()) {
                    Result cancelled = writer.putDays(enterCd, u.empId(), month, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY,
                            0, 1, PayrollInputSource.ATTENDANCE, u.ref(), u.note(), user.loginId());
                    outcomes.merge(cancelled.outcome(), 1, Integer::sum);
                }
                continue;
            }
            if (store.activeInOtherMonth(enterCd, u.empId(), month, PayrollInputSource.ATTENDANCE, u.ref(),
                    PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY.name())) {
                skipped++;
                continue;
            }
            Result r = writer.putDays(enterCd, u.empId(), month, PayrollInputItem.ANNUAL_LEAVE_UNUSED_DAY,
                    u.daysNum(), u.daysDen(), PayrollInputSource.ATTENDANCE, u.ref(), u.note(), user.loginId());
            outcomes.merge(r.outcome(), 1, Integer::sum);
        }
        return new AnnualLeaveCollectResult(month, asOf, outcomes, skipped, exempt);
    }

    /** 연차 반영 결과. promotionExempt = 제61조 촉진 완료로 넣지 않은 소멸 묶음 수. */
    public record AnnualLeaveCollectResult(YearMonth month, LocalDate asOf, Map<Outcome, Integer> outcomes,
            int skippedPosted, int promotionExempt) {
    }

    /** 연차 원장 조회 하한(제한 없음과 같음 — 보상휴가 반영처럼 아직 넣지 않은 과거 소멸분도 다음 귀속월로 넣는다). */
    private static final LocalDate ANNUAL_LEAVE_FROM = LocalDate.of(1900, 1, 1);

    private LocalDate asOf(YearMonth month) {
        LocalDate today = LocalDate.now(clock);
        LocalDate asOf = month.atEndOfMonth().isBefore(today) ? month.atEndOfMonth() : today;
        if (asOf.isBefore(month.atDay(1))) {
            throw PayrollInputException.badRequest("아직 시작하지 않은 귀속월이에요");
        }
        return asOf;
    }

    static YearMonth month(String s) {
        try {
            return YearMonth.parse(s == null ? "" : s);
        } catch (java.time.format.DateTimeParseException e) {
            throw PayrollInputException.badRequest("월은 YYYY-MM 형식으로 보내 주세요");
        }
    }
}
