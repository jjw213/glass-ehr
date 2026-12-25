package com.glassehr.payroll;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사원의 해당 연도 급여 누계(#419, docs/payroll-design.md 6.5·7.1). 출처별 합계와 전체 합계를 함께 돌려줘
 * 연말정산·중간 구독 기초 데이터·상여 기납부세액 계산이 출처를 구분해 합칠 수 있게 한다.
 * <ul>
 *   <li>{@link Source#OPENING}: 중간 구독 기초 데이터(pay_opening_month, #422). 우리 차수가 없는 달만 들어 있다(가져오기가 겹침을 거부).</li>
 *   <li>{@link Source#CALC}: 우리 계산(calc_mode=INTERNAL) 확정 차수.</li>
 *   <li>{@link Source#EXTERNAL}: 외부 결과(calc_mode=EXTERNAL) 확정 차수. 확정 때 pay_result 로 옮긴다(설계 6.4).</li>
 * </ul>
 * 연도는 귀속 연도(pay_run.pay_month)다. 보험료(근로자분) 칸은 지금 기초 데이터만 채운다 — 우리 계산 결과의 보험료 칸은
 * 보험료 계산(#418)이 결과에 칸을 더한 뒤 붙인다. count 는 차수 결과 수(기초 데이터는 귀속월 수).
 * 법인은 호출자가 세션에서 꺼내 넘긴다(API 없음 — 다른 급여 서비스가 쓴다).
 */
@Service
public class PayYearTotalService {

    public enum Source { OPENING, CALC, EXTERNAL }

    public record Total(Source source, long taxable, long nontax, long incomeTax, long localTax, long npEmp,
            long hiEmp, long ltcEmp, long eiEmp, int count) {
    }

    public record YearTotals(long empId, int year, List<Total> bySource, Total sum) {
    }

    private final PayCalcStore store;
    private final PayOpeningStore opening;

    public PayYearTotalService(PayCalcStore store, PayOpeningStore opening) {
        this.store = store;
        this.opening = opening;
    }

    @Transactional(readOnly = true)
    public YearTotals totals(String enterCd, long empId, int year) {
        List<Total> parts = new ArrayList<>();
        PayOpeningStore.YearSum o = opening.yearSum(enterCd, empId, year);
        if (o.months() > 0) {
            parts.add(new Total(Source.OPENING, o.taxable(), o.nontax(), o.incomeTax(), o.localTax(), o.npEmp(),
                    o.hiEmp(), o.ltcEmp(), o.eiEmp(), o.months()));
        }
        for (PayCalcStore.YearTotalRow r : store.yearTotals(enterCd, empId, year)) {
            Source s = "EXTERNAL".equals(r.calcMode()) ? Source.EXTERNAL : Source.CALC;
            parts.add(new Total(s, r.taxable(), r.nontax(), r.incomeTax(), r.localTax(), 0L, 0L, 0L, 0L,
                    r.runCount()));
        }
        return new YearTotals(empId, year, List.copyOf(parts), sum(parts));
    }

    static Total sum(List<Total> parts) {
        long[] v = new long[8];
        int count = 0;
        for (Total t : parts) {
            v[0] += t.taxable();
            v[1] += t.nontax();
            v[2] += t.incomeTax();
            v[3] += t.localTax();
            v[4] += t.npEmp();
            v[5] += t.hiEmp();
            v[6] += t.ltcEmp();
            v[7] += t.eiEmp();
            count += t.count();
        }
        return new Total(null, v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], count);
    }
}
