package com.glassehr.payroll;

import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 사원의 해당 연도 급여 누계(#419, docs/payroll-design.md 6.5·7.1). 출처별 합계와 전체 합계를 함께 돌려줘
 * 연말정산·중간 구독 기초 데이터·상여 기납부세액 계산이 출처를 구분해 합칠 수 있게 한다.
 * <ul>
 *   <li>{@link Source#CALC}: 우리 계산(calc_mode=INTERNAL) 확정 차수.</li>
 *   <li>{@link Source#EXTERNAL}: 외부 결과(calc_mode=EXTERNAL) 확정 차수. 확정 때 pay_result 로 옮긴다(설계 6.4).</li>
 *   <li>{@link Source#OPENING}: 중간 구독 기초 데이터(pay_opening_balance, 설계 7.1). 테이블이 아직 없어 이 출처는 비어 있다.</li>
 * </ul>
 * 연도는 귀속 연도(pay_run.pay_month)다. 4대보험료 칸은 보험료 계산(#418)이 결과에 칸을 더한 뒤 붙인다.
 * 법인은 호출자가 세션에서 꺼내 넘긴다(API 없음 — 다른 급여 서비스가 쓴다).
 */
@Service
public class PayYearTotalService {

    public enum Source { CALC, EXTERNAL, OPENING }

    public record Total(Source source, long taxable, long nontax, long incomeTax, long localTax, int runCount) {
    }

    public record YearTotals(long empId, int year, List<Total> bySource, Total sum) {
    }

    private final PayCalcStore store;

    public PayYearTotalService(PayCalcStore store) {
        this.store = store;
    }

    @Transactional(readOnly = true)
    public YearTotals totals(String enterCd, long empId, int year) {
        List<Total> parts = new ArrayList<>();
        for (PayCalcStore.YearTotalRow r : store.yearTotals(enterCd, empId, year)) {
            Source s = "EXTERNAL".equals(r.calcMode()) ? Source.EXTERNAL : Source.CALC;
            parts.add(new Total(s, r.taxable(), r.nontax(), r.incomeTax(), r.localTax(), r.runCount()));
        }
        return new YearTotals(empId, year, List.copyOf(parts), sum(parts));
    }

    static Total sum(List<Total> parts) {
        long taxable = 0;
        long nontax = 0;
        long income = 0;
        long local = 0;
        int runs = 0;
        for (Total t : parts) {
            taxable += t.taxable();
            nontax += t.nontax();
            income += t.incomeTax();
            local += t.localTax();
            runs += t.runCount();
        }
        return new Total(null, taxable, nontax, income, local, runs);
    }
}
