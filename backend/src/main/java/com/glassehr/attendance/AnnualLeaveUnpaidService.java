package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveAllocator.Pool;
import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.attendance.AnnualLeavePromotionMapper.NoticeRow;
import com.glassehr.attendance.AnnualLeavePromotionRules.Track;
import com.glassehr.attendance.AnnualLeavePromotionRules.WorkerType;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 연차 미사용 수당 대상 일수(#426). 근태는 일수만 넘기고 금액은 급여가 계산한다. 이 서비스는 연차 원장을 읽기만 하고
 * 급여를 부르지 않는다(급여 설계 1.1: 급여가 다른 모듈을 읽는다). 그래서 급여를 구독하지 않은 고객사의 연차 소멸 처리
 * ({@link AnnualLeaveLedgerService#sync})는 이 기능과 무관하게 그대로 동작한다.
 * <ul>
 *   <li>소멸: 원장 EXPIRE 행(근로기준법 제60조 제7항, 사용 기간이 지나 소멸한 남은 일수) 중 날짜가 기간 안인 것.
 *       근로기준법 제61조: 사용 촉진 조치를 했는데도 쓰지 않아 소멸한 휴가는 사용자가 보상할 의무가 없으므로,
 *       촉진을 마친 발생분은 {@link UnpaidDays#promotionExempt()} 로 표시하고 일수를 넘기지 않는다(판정은 {@link #exemption}).</li>
 *   <li>퇴직: 근로자 명부 퇴직일이 기간 안이면, 퇴직일까지 소멸하지 않은 발생분의 남은 일수(사용 기간 마지막 날이 퇴직일
 *       이후 — {@link AnnualLeaveLedgerService#sync} 가 소멸로 적지 않는 발생분)와 회계연도 기준 퇴직 정산(SETTLEMENT) 일수.
 *       퇴직으로 쓰지 못한 휴가는 사용 기간 만료로 소멸한 것이 아니어서 제61조 면제를 적용하지 않는다.</li>
 * </ul>
 */
@Service
public class AnnualLeaveUnpaidService {

    public static final String KIND_EXPIRE = "EXPIRE";
    public static final String KIND_RETIRE = "RETIRE";
    private static final String MONTHLY_FIRST_YEAR = "MONTHLY_FIRST_YEAR";

    /**
     * 한 사원의 미사용 일수 한 묶음. ref 는 같은 묶음을 두 번 넣지 않게 하는 출처 ID(소멸 = 원장 행, 퇴직 = 퇴직일).
     * promotionExempt 가 true 면 제61조로 보상 의무가 없는 일수(넘기지 않음), note 는 판정 근거.
     */
    public record UnpaidDays(long empId, String kind, String ref, long daysNum, long daysDen, LocalDate occurredOn,
            boolean promotionExempt, String note) {
    }

    private final AnnualLeaveLedgerMapper ledger;
    private final AnnualLeavePromotionMapper promotions;
    private final AnnualLeavePromotionLegalRates rates;
    private final LeavePromoRefusalRepository refusals;
    private final AttendancePunchRepository punches;
    private final EmployeeRepository employees;

    public AnnualLeaveUnpaidService(AnnualLeaveLedgerMapper ledger, AnnualLeavePromotionMapper promotions,
            AnnualLeavePromotionLegalRates rates, LeavePromoRefusalRepository refusals,
            AttendancePunchRepository punches, EmployeeRepository employees) {
        this.ledger = ledger;
        this.promotions = promotions;
        this.rates = rates;
        this.refusals = refusals;
        this.punches = punches;
        this.employees = employees;
    }

    /** 소멸일 또는 퇴직일이 from~to(양끝 포함)인 미사용 일수. 일수가 0 인 묶음은 뺀다. */
    @Transactional(readOnly = true)
    public List<UnpaidDays> unpaid(String enterCd, LocalDate from, LocalDate to) {
        List<UnpaidDays> out = new ArrayList<>();
        for (long empId : ledger.findUnpaidCandidates(enterCd, from, to)) {
            out.addAll(forEmployee(enterCd, empId, from, to));
        }
        return out;
    }

    List<UnpaidDays> forEmployee(String enterCd, long empId, LocalDate from, LocalDate to) {
        List<LedgerRow> rows = ledger.findEntries(enterCd, empId);
        List<UnpaidDays> out = new ArrayList<>();
        for (LedgerRow r : rows) {
            if (!"EXPIRE".equals(r.entryType()) || r.daysNum() <= 0 || r.entryDate().isBefore(from)
                    || r.entryDate().isAfter(to)) {
                continue;
            }
            Optional<String> exempt = exemption(enterCd, empId, r);
            String note = exempt.orElse("근로기준법 제60조 제7항: " + r.grantDate() + " 발생분, 사용 기간 " + r.lastUsableDate()
                    + " 까지 쓰지 않아 소멸");
            out.add(new UnpaidDays(empId, KIND_EXPIRE, "AL-EXPIRE:" + r.entryId(), r.daysNum(), r.daysDen(),
                    r.entryDate(), exempt.isPresent(), note));
        }
        Employee emp = employees.findByEnterCdAndEmpId(enterCd, empId).orElse(null);
        LocalDate retire = emp == null ? null : emp.getRetireDate();
        if (retire != null && !retire.isBefore(from) && !retire.isAfter(to)) {
            LeaveDays left = retireRemaining(rows, retire);
            if (left.signum() > 0) {
                out.add(new UnpaidDays(empId, KIND_RETIRE, "AL-RETIRE:" + retire, left.numerator(), left.denominator(),
                        retire, false, "퇴직(" + retire + ")으로 쓰지 못한 연차"));
            }
        }
        return out;
    }

    /**
     * 퇴직일까지 소멸하지 않은 발생분의 남은 일수 + 퇴직 정산 일수. 남은 일수가 음수(사용 초과)인 발생분은 빼지 않고 0 으로 본다
     * (다른 발생분 수당을 줄이지 않는다. 초과 사용은 연차 원장 반영 결과의 불일치로 따로 알린다).
     */
    static LeaveDays retireRemaining(List<LedgerRow> rows, LocalDate retire) {
        LeaveDays sum = LeaveDays.ZERO;
        for (Pool p : AnnualLeaveAllocator.pools(rows)) {
            if (!p.lastUsableDate.isBefore(retire) && !p.grantDate.isAfter(retire) && p.remaining.signum() > 0) {
                sum = sum.plus(p.remaining);
            }
        }
        for (LedgerRow r : rows) {
            if ("SETTLEMENT".equals(r.entryType()) && r.daysNum() > 0) {
                sum = sum.plus(new LeaveDays(r.daysNum(), r.daysDen()));
            }
        }
        return sum;
    }

    /**
     * 근로기준법 제61조 촉진 완료 판정. 완료면 판정 근거 문구, 아니면 빈 값(수당 대상).
     * 완료 = ① 1차 촉구(제1항 제1호·제2항 제1호)를 통지 가능 기간 안에 보내고 수신이 기록됐고, ② 근로자가 사용 시기를
     * 제출했거나 2차 지정 통보(제1항 제2호·제2항 제2호)를 기한 안에 보내 수신이 기록됐고, ③ 사용 시기로 정한 날 출근해
     * 근로를 받은 날이 없거나 그날 노무수령 거부 통지(#291)가 있다. 근로자가 제출한 날에는 거부 통지 기록 수단이 없어
     * 출근 기록이 있으면 완료로 보지 않는다(고용노동부 행정해석: 지정일에 노무를 수령하면 보상 의무가 남을 수 있음).
     * 촉진 대상이 아닌 발생분(부칙 제2조 등, trackOf 빈 값)은 완료가 될 수 없다.
     */
    Optional<String> exemption(String enterCd, long empId, LedgerRow r) {
        WorkerType type = MONTHLY_FIRST_YEAR.equals(r.accrualKind()) ? WorkerType.UNDER_ONE_YEAR
                : WorkerType.ONE_YEAR_OR_MORE;
        Optional<Track> track = rates.trackOf(type, r.grantDate(), r.lastUsableDate());
        if (track.isEmpty()) {
            return Optional.empty();
        }
        NoticeRow first = null;
        NoticeRow second = null;
        for (NoticeRow n : promotions.findByEmp(enterCd, empId)) {
            if (n.track().equals(track.get().name()) && n.useEndDate().equals(r.lastUsableDate())) {
                if ("FIRST".equals(n.stage())) {
                    first = n;
                } else if ("SECOND".equals(n.stage())) {
                    second = n;
                }
            }
        }
        if (!deliveredInTime(first)) {
            return Optional.empty();
        }
        boolean planned = first.planSubmittedAt() != null;
        NoticeRow datesOf = planned ? first : second;
        if (!planned && !deliveredInTime(second)) {
            return Optional.empty();
        }
        for (LocalDate d : promotions.findDates(enterCd, datesOf.noticeId())) {
            boolean worked = punches.findByEnterCdAndEmpIdAndWorkDateOrderByPunchedAtAscPunchIdAsc(enterCd, empId, d)
                    .stream().anyMatch(p -> p.getType() == AttendancePunch.Type.IN);
            if (worked && (planned || refusals.findOne(enterCd, empId, d).isEmpty())) {
                return Optional.empty();
            }
        }
        return Optional.of("근로기준법 제61조: 사용 촉진 완료(1차 촉구 " + first.sentAt().toLocalDate()
                + (planned ? ", 사용 시기 제출 " + first.planSubmittedAt().toLocalDate()
                        : ", 2차 지정 통보 " + second.sentAt().toLocalDate())
                + ")로 보상 의무 없음");
    }

    /** 통지가 있고, 보낸 날이 통지 가능 기간(시작일이 있으면 시작일부터) ~ 기한 안이고, 수신이 기록됐다. */
    private static boolean deliveredInTime(NoticeRow n) {
        if (n == null || n.sentAt() == null || n.receivedAt() == null || n.deadlineTo() == null) {
            return false;
        }
        LocalDate sent = n.sentAt().toLocalDate();
        return !sent.isAfter(n.deadlineTo()) && (n.deadlineFrom() == null || !sent.isBefore(n.deadlineFrom()));
    }
}
