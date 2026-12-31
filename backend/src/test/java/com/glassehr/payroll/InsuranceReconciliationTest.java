package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.InsuranceLedgerStore.*;
import com.glassehr.payroll.InsuranceReconciliation.Review;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class InsuranceReconciliationTest {
    private final InsuranceLedgerStore store = mock(InsuranceLedgerStore.class);
    private final InsuranceNoticeStore notices = mock(InsuranceNoticeStore.class);
    private final PayEmpInfoStore info = mock(PayEmpInfoStore.class);
    private final SocialInsuranceAdminService admin = mock(SocialInsuranceAdminService.class);
    private final InsuranceReconciliation service = new InsuranceReconciliation(store, notices, info, admin);
    private static final YearMonth MONTH = YearMonth.of(2026,12);
    private static final String KIND = "HEALTH";

    private Candidate member(long id) {
        return new Candidate(new Member(id,"TEST-"+id,"예시"+id,"S01","예시 사업장"), id != 3, null, null);
    }

    private PayEmpInfoStore.Insurance qualification(long id, String status) {
        return new PayEmpInfoStore.Insurance(id,id,KIND,status,null,MONTH.atDay(1),MONTH.atDay(1),null,null);
    }

    @Test
    void 일치_일부고지누락_급여누락_정산_영원고지를_한번씩_대사한다() {
        when(store.candidates("C001", MONTH, KIND)).thenReturn(List.of(member(1),member(2),member(3),member(4),
                member(5),member(6),member(7),member(8)));
        when(info.insurances("C001",null)).thenReturn(List.of(qualification(2,"ACQUIRED"),
                qualification(6,"EXEMPT"),qualification(7,"LOST"),qualification(8,"ACQUIRED")));
        when(notices.byEmployee("C001", MONTH)).thenReturn(Map.of(
                1L,Map.of(KIND,new long[]{100,100}),2L,Map.of("EMPLOYMENT",new long[]{10,10}),
                3L,Map.of(KIND,new long[]{40,60}),4L,Map.of(KIND,new long[]{100,100,10}),
                5L,Map.of(KIND,new long[]{0,0})));
        when(store.empSums("C001",MONTH)).thenReturn(List.of(new EmpSum(1,KIND,100,100),new EmpSum(2,KIND,80,90),
                new EmpSum(4,KIND,120,100,20,true,1,false,false),new EmpSum(5,KIND,0,0)));
        when(store.leaveAmounts("C001",MONTH,KIND)).thenReturn(Map.of(4L,new LeaveAmounts(30,10,10,5,0)));
        var rows = service.rows("C001",MONTH,KIND);
        assertThat(rows).hasSize(6);
        assertThat(rows.get(0).employeeDiff()).isZero();
        assertThat(rows.get(1).missingNotice()).isTrue();
        assertThat(rows.get(2).missingPay()).isTrue();
        assertThat(rows.get(3).changed()).isFalse();
        assertThat(rows.get(3).leave().worker()).isEqualTo(30);
        assertThat(rows.get(3).employeeDiff()).isEqualTo(20);
        assertThat(rows.get(4).noticeEmployee()).isZero();
        assertThat(rows.get(4).missingNotice()).isFalse();
        assertThat(rows.get(5).missingPay() && rows.get(5).missingNotice()).isTrue();
        var ledger = InsuranceLedgerService.rows("202612",List.of(new MonthSum("202612",KIND,300,290)),
                List.of(new Remit("202612",KIND,500,null)),Map.of(KIND,500L)).getFirst();
        assertThat(rows.stream().mapToLong(r -> r.employeeDiff()+r.employerDiff()).sum()).isEqualTo(ledger.diff());
        assertThat(InsuranceReconciliation.csv(MONTH,KIND,rows).toString()).contains("미등록","고지 직접 공제","자체 계산");
    }

    @Test
    void 월중_상실자는_별도_정산을_제외한_확정_보험료가_있으면_고지_누락으로_표시한다() {
        var loss = MONTH.atDay(16);
        when(store.candidates("C001", MONTH, KIND)).thenReturn(List.of(member(1), member(2)));
        when(info.insurances("C001", null)).thenReturn(List.of(
                new PayEmpInfoStore.Insurance(1, 1, KIND, "LOST", null, loss, loss, null, null),
                new PayEmpInfoStore.Insurance(2, 2, KIND, "LOST", null, loss, loss, null, null)));
        when(store.empSums("C001", MONTH)).thenReturn(List.of(
                new EmpSum(1, KIND, 100, 100), new EmpSum(2, KIND, 20, 0, 20, true, 0, false, false)));

        var rows = service.rows("C001", MONTH, KIND);
        assertThat(rows).extracting(InsuranceReconciliation.Row::missingNotice).containsExactly(true, false);
    }

    @Test
    void 건강보험_자격을_따르는_요양도_휴직_유예와_명시적_제외에는_누락을_표시하지_않는다() {
        String care = "LONG_TERM_CARE";
        when(store.candidates("C001", MONTH, care)).thenReturn(List.of(member(1), member(2), member(3), member(4)));
        when(info.insurances("C001", null)).thenReturn(List.of(qualification(1, "ACQUIRED"), qualification(2, "ACQUIRED"),
                qualification(3, "ACQUIRED"), qualification(4, "ACQUIRED"),
                new PayEmpInfoStore.Insurance(5, 2, care, "EXEMPT", null, MONTH.atDay(1), MONTH.atDay(1), null, null)));
        when(store.empSums("C001", MONTH)).thenReturn(List.of(new EmpSum(1, care, 0, 0, 0, true, 0, false, true)));
        var rows = service.rows("C001", MONTH, care);
        assertThat(rows).extracting(r -> r.member().empId()).containsExactly(1L, 4L);
        assertThat(rows.getFirst().missingNotice()).isFalse();
        assertThat(rows.getLast().missingNotice()).isTrue();
    }

    @Test
    void 산재_신고가_없는_고용보험_취득자는_산재_고지와_급여가_모두_없어도_대사한다() {
        String accident = "INDUSTRIAL_ACCIDENT";
        var start = MONTH.atDay(1);
        when(admin.noticeMode("C001", MONTH.atEndOfMonth())).thenReturn(1);
        when(store.candidates("C001", MONTH, accident)).thenReturn(List.of(member(1), member(2), member(4)));
        when(info.insurances("C001", null)).thenReturn(List.of(
                new PayEmpInfoStore.Insurance(1, 1, "EMPLOYMENT", "ACQUIRED", null, start, start, null, null),
                new PayEmpInfoStore.Insurance(2, 2, "EMPLOYMENT", "ACQUIRED", null, start, start, null, null),
                new PayEmpInfoStore.Insurance(3, 2, accident, "EXEMPT", null, start, start, null, null),
                new PayEmpInfoStore.Insurance(4, 4, accident, "LOST", null, start, start, start, null),
                new PayEmpInfoStore.Insurance(5, 4, "EMPLOYMENT", "ACQUIRED", null, start, start, null, null)));

        var rows = service.rows("C001", MONTH, accident);
        assertThat(rows).extracting(r -> r.member().empId()).containsExactly(1L);
        assertThat(rows.getFirst().direct()).isTrue();
        assertThat(rows.getFirst().missingNotice()).isTrue();
        assertThat(rows.getFirst().missingPay()).isTrue();
        assertThat(InsuranceReconciliation.csv(MONTH, accident, rows).toString()).contains(",Y,Y,,0,");
    }

    @Test
    void 직접공제_중복과_변경을_표시하고_법인내_대상만_저장한다() {
        when(store.candidates("C001",MONTH,KIND)).thenReturn(List.of(member(1),member(2)));
        when(notices.byEmployee("C001",MONTH)).thenReturn(Map.of(1L,Map.of(KIND,new long[]{10,20}),
                2L,Map.of(KIND,new long[]{11,22})));
        when(store.empSums("C001",MONTH)).thenReturn(List.of(new EmpSum(1,KIND,20,40,0,true,2,false,false),
                new EmpSum(2,KIND,11,22,0,true,1,true,false)));
        var rows = service.rows("C001",MONTH,KIND);
        assertThat(rows).allMatch(InsuranceReconciliation.Row::changed);
        assertThat(rows.getFirst().directRuns()).isEqualTo(2);
        assertThat(rows.getFirst().employeeDiff()).isEqualTo(10);
        var user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn("C001");
        when(user.loginId()).thenReturn("example");
        service.save(user,MONTH,KIND,new Review(1,"DONE"," 확인 "));
        verify(store).review("C001",MONTH,KIND,1,"DONE","확인","example");
        for (var bad : List.of(new Review(3,"DONE",null),new Review(1,"OTHER",null),
                new Review(1,"DONE","가".repeat(201)))) {
            assertThatThrownBy(() -> service.save(user,MONTH,KIND,bad)).isInstanceOf(PayrollInputException.class);
        }
    }
}
