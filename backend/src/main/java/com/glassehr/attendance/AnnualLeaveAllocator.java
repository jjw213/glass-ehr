package com.glassehr.attendance;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 연차 휴가일을 연차 원장(#33 V079)의 발생분에 나눠 담는다(#34). 순수 계산.
 *
 * <ul>
 *   <li>그날 쓸 수 있는 발생분 = 발생일 ≤ 그날 ≤ 마지막 사용일(근로기준법 제60조 제7항: 발생일부터 1년, 최초 1년 월 단위분은
 *       최초 1년 끝까지)이고 소멸 행이 없는 것. 남은 일수 = 발생 − 사용(USE).</li>
 *   <li>쓸 수 있는 발생분이 여럿이면 마지막 사용일이 빠른 것부터(먼저 소멸하는 연차를 먼저 쓴다), 같으면 발생일 순.</li>
 *   <li>발생 전 연차를 미리 당겨 쓰지 않는다. 퇴직 정산(SETTLEMENT)은 퇴직 뒤 정산분이라 사용 대상이 아니다.</li>
 * </ul>
 */
final class AnnualLeaveAllocator {

    private AnnualLeaveAllocator() {
    }

    /** 발생분 하나와 그 남은 일수(나눠 담으면서 줄어든다). */
    static final class Pool {
        final String leaveBasis;
        final String accrualKind;
        final LocalDate grantDate;
        final LocalDate lastUsableDate;
        final LeaveDays accrued;
        final LeaveDays used;
        LeaveDays remaining;

        Pool(String leaveBasis, String accrualKind, LocalDate grantDate, LocalDate lastUsableDate, LeaveDays accrued,
                LeaveDays used) {
            this.leaveBasis = leaveBasis;
            this.accrualKind = accrualKind;
            this.grantDate = grantDate;
            this.lastUsableDate = lastUsableDate;
            this.accrued = accrued;
            this.used = used;
            this.remaining = accrued.minus(used);
        }

        boolean usableOn(LocalDate d) {
            return !d.isBefore(grantDate) && !d.isAfter(lastUsableDate);
        }
    }

    /** 나눠 담을 휴가일 하나. */
    record Day(LocalDate date, LeaveDays days) {
    }

    /** 발생분 하나에서 그날 쓴 일수. */
    record Use(Pool pool, LocalDate date, LeaveDays days) {
    }

    /** shortDate 가 null 이면 모두 담았다. 아니면 그날 shortage 만큼 모자랐다. */
    record Result(List<Use> uses, LocalDate shortDate, LeaveDays shortage) {
        boolean ok() {
            return shortDate == null;
        }
    }

    /** 원장 행에서 발생분 목록. 소멸된 발생분은 뺀다. */
    static List<Pool> pools(List<LedgerRow> ledger) {
        Map<String, LedgerRow> accrued = new HashMap<>();
        Map<String, LeaveDays> used = new HashMap<>();
        Set<String> expired = new HashSet<>();
        for (LedgerRow r : ledger) {
            String key = r.accrualKind() + "|" + r.grantDate();
            switch (r.entryType()) {
                case "ACCRUAL" -> accrued.put(key, r);
                case "USE" -> used.merge(key, new LeaveDays(r.daysNum(), r.daysDen()), LeaveDays::plus);
                // V119(#357): 가져온 휴가를 되돌린 사용 취소
                case "USE_CANCEL" -> used.merge(key, LeaveDays.ZERO.minus(new LeaveDays(r.daysNum(), r.daysDen())),
                        LeaveDays::plus);
                case "EXPIRE" -> expired.add(key);
                default -> { /* SETTLEMENT: 사용 대상 아님 */ }
            }
        }
        List<Pool> pools = new ArrayList<>();
        accrued.forEach((key, r) -> {
            if (!expired.contains(key)) {
                pools.add(new Pool(r.leaveBasis(), r.accrualKind(), r.grantDate(), r.lastUsableDate(),
                        new LeaveDays(r.daysNum(), r.daysDen()), used.getOrDefault(key, LeaveDays.ZERO)));
            }
        });
        pools.sort(ORDER);
        return pools;
    }

    private static final Comparator<Pool> ORDER = Comparator.comparing((Pool p) -> p.lastUsableDate)
            .thenComparing(p -> p.grantDate).thenComparing(p -> p.accrualKind);

    /** 날짜 순으로 나눠 담는다. pools 의 남은 일수를 줄인다. 모자라면 그 자리에서 멈춘다. */
    static Result allocate(List<Pool> pools, List<Day> days) {
        List<Use> uses = new ArrayList<>();
        List<Day> sorted = days.stream().sorted(Comparator.comparing(Day::date)).toList();
        List<Pool> ordered = pools.stream().sorted(ORDER).toList();
        for (Day day : sorted) {
            LeaveDays need = day.days();
            for (Pool p : ordered) {
                if (need.signum() <= 0) {
                    break;
                }
                if (!p.usableOn(day.date()) || p.remaining.signum() <= 0) {
                    continue;
                }
                LeaveDays take = p.remaining.minus(need).signum() >= 0 ? need : p.remaining;
                p.remaining = p.remaining.minus(take);
                need = need.minus(take);
                uses.add(new Use(p, day.date(), take));
            }
            if (need.signum() > 0) {
                return new Result(List.copyOf(uses), day.date(), need);
            }
        }
        return new Result(List.copyOf(uses), null, LeaveDays.ZERO);
    }
}
