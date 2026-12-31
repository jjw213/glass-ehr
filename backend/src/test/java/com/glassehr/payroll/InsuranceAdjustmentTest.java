package com.glassehr.payroll;

import static org.junit.jupiter.api.Assertions.*;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InsuranceAdjustmentTest {
    private final YearMonth first = YearMonth.of(2026, 4);
    private final List<PayCalcEngine.Warning> warnings = new ArrayList<>();
    private final List<PayCalcStore.InsuranceRow> rows = new ArrayList<>();

    private InsuranceAdjustment source(String insurance, String payer, long total, String plan, long applied, int count) {
        return new InsuranceAdjustment(1, 2, "ANNUAL", insurance, payer, total,
                InsuranceAdjustment.parse(plan, total, first), applied, count);
    }

    @Test void signedAmountsStaySeparate() {
        var health = source("HEALTH","EMPLOYEE",300,"2026-04:300",0,0);
        var care = source("LONG_TERM_CARE","EMPLOYER",-45,"2026-04:-45",0,0);
        var refund = source("LONG_TERM_CARE","EMPLOYEE",-30,"2026-04:-30",0,0);
        var postings = InsuranceAdjustment.apply(List.of(health,care,refund),first,false,false,Map.of(),rows,warnings);
        assertEquals(3,postings.size());
        assertEquals(300,rows.get(0).employeeAmount());
        assertEquals(0,rows.get(0).employerAmount());
        assertEquals(-45,rows.get(1).employerAmount());
        assertEquals(-30,rows.get(1).employeeAmount());
    }

    @Test void onlyConfirmedHistoryAdvancesPlan() {
        String plan = "2026-04:N110|2026-05:90";
        var initial = source("HEALTH","EMPLOYEE",200,plan,0,0);
        var prior = source("HEALTH","EMPLOYEE",200,plan,110,1);
        rows.add(new PayCalcStore.InsuranceRow(2,"HEALTH",0,410,0,410,0,false,"고지"));
        var postings = InsuranceAdjustment.apply(List.of(initial),first,true,true,
                Map.of("HEALTH",new long[]{410,0}),rows,warnings);
        assertEquals(410,rows.get(0).employeeAmount());
        assertEquals(110,postings.get(0).payment().amount());
        assertTrue(warnings.get(0).message().contains("90원"));
        for (int i=0; i<2; i++) {
            rows.clear();
            InsuranceAdjustment.apply(List.of(prior),first.plusMonths(1),false,false,Map.of(),rows,warnings);
            assertEquals(90,rows.get(0).employeeAmount());
        }
        rows.clear();
        assertTrue(InsuranceAdjustment.apply(List.of(initial),first.plusMonths(1),false,false,Map.of(),rows,warnings).isEmpty());
        assertTrue(warnings.get(1).message().contains("200원"));
        assertThrows(PayrollInputException.class, () -> InsuranceAdjustment.apply(List.of(initial),first,false,
                true,Map.of(),rows,warnings));
    }

    @Test void rejectUnbalancedOrOutOfOrderPlans() {
        for (String plan : List.of("2026-04:10","2026-04:10|2026-04:10","2026-03:20","2026-04:-5|2026-05:25"))
            assertThrows(IllegalArgumentException.class, () -> InsuranceAdjustment.parse(plan,20,first));
    }
}
