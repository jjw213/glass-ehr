package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.PayLaborCostService.Basis;
import com.glassehr.payroll.PayLaborCostService.GroupBy;
import com.glassehr.payroll.PayLaborCostService.Report;
import com.glassehr.payroll.PayLaborCostService.Row;
import com.glassehr.payroll.PayLaborCostStore.CurrentOrg;
import com.glassehr.payroll.PayLaborCostStore.Head;
import com.glassehr.payroll.PayLaborCostStore.LedgerRow;
import com.glassehr.payroll.PayLaborCostStore.OpeningRow;
import com.glassehr.payroll.PayYearTotalService.Source;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/** 인건비 통계(#516) 집계: 기간·조직 기준 전환·출처 중복 없음·급여대장 대사. 금액은 시험용 가짜 값이다. */
class PayLaborCostServiceTest {

    // 차수 1(우리 계산, 202603): 사원 1(영업1팀·대리), 2(개발팀·과장). 차수 2(외부 결과, 202604): 사원 1.
    private static final List<LedgerRow> LEDGER = List.of(
            new LedgerRow(1, 1, "202603", "INTERNAL", 1, 10L, "영업1팀", "G2", "대리", 3_000_000, 300_000, 2_700_000, 280_000),
            new LedgerRow(1, 1, "202603", "INTERNAL", 2, 20L, "개발팀", "G3", "과장", 4_000_000, 450_000, 3_550_000, 370_000),
            new LedgerRow(2, 2, "202604", "EXTERNAL", 1, 10L, "영업1팀", "G2", "대리", 3_100_000, 310_000, 2_790_000, 290_000));
    private static final List<Head> HEADS = List.of(
            new Head(1, 1, "202603", "3월 정기", 2, 7_000_000, 750_000, 6_250_000, 650_000),
            new Head(2, 2, "202604", "4월 정기", 1, 3_100_000, 310_000, 2_790_000, 290_000));

    private static Report build(Basis basis, GroupBy groupBy, List<OpeningRow> opening, List<Head> heads) {
        return PayLaborCostService.build("202601", "202604", basis, groupBy, LEDGER, heads, opening,
                Map.of(1L, new CurrentOrg(30L, "G3", "과장"), 2L, new CurrentOrg(20L, "G3", "과장"), 3L,
                        new CurrentOrg(20L, "G1", "사원")),
                Map.of(20L, "개발팀", 30L, "영업2팀"));
    }

    @Test
    void 부서명과_직급명이_바뀌어도_같은_식별자는_한_행에_모아_최근_이름으로_표시한다() {
        var march = new LedgerRow(1, 1, "202603", "INTERNAL", 1, 10L, "영업팀", "G2", "선임",
                3_000_000, 300_000, 2_700_000, 280_000);
        for (GroupBy group : GroupBy.values()) {
            Report report = PayLaborCostService.build("202603", "202604", Basis.PERIOD, group,
                    List.of(march, LEDGER.get(2)), List.of(), List.of(), Map.of(), Map.of());
            assertThat(report.rows()).singleElement().satisfies(row -> {
                assertThat(row.deptName()).isEqualTo(group == GroupBy.GRADE ? null : "영업1팀");
                assertThat(row.gradeName()).isEqualTo(group == GroupBy.DEPT ? null : "대리");
                assertThat(row.amounts().empCount()).isEqualTo(1);
                assertThat(row.amounts().laborCost()).isEqualTo(6_670_000);
            });
        }
    }

    @Test
    void 귀속월_당시_부서별로_지급_공제_회사부담_인건비를_모은다() {
        Report r = build(Basis.PERIOD, GroupBy.DEPT, List.of(), HEADS);
        assertThat(r.rows()).extracting(Row::deptName).containsExactly("개발팀", "영업1팀");
        Row sales = r.rows().get(1);
        assertThat(sales.amounts().empCount()).isEqualTo(1);
        assertThat(sales.amounts().gross()).isEqualTo(6_100_000);
        assertThat(sales.amounts().deduction()).isEqualTo(610_000);
        assertThat(sales.amounts().net()).isEqualTo(5_490_000);
        assertThat(sales.amounts().employer()).isEqualTo(570_000);
        assertThat(sales.amounts().laborCost()).isEqualTo(6_670_000);
        assertThat(r.total().gross()).isEqualTo(10_100_000);
        assertThat(r.total().empCount()).isEqualTo(2);
    }

    @Test
    void 현재_조직_기준으로_바꾸면_인사_정보의_부서_직급으로_묶는다() {
        Report r = build(Basis.CURRENT, GroupBy.DEPT_GRADE, List.of(), HEADS);
        assertThat(r.rows()).extracting(Row::deptName, Row::gradeName)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("개발팀", "과장"),
                        org.assertj.core.groups.Tuple.tuple("영업2팀", "과장"));
        assertThat(r.rows().get(1).amounts().gross()).isEqualTo(6_100_000);
        assertThat(r.total().gross()).isEqualTo(10_100_000);
    }

    @Test
    void 직급별로_묶고_직급이_없는_옛_확정본은_미기록으로_모은다() {
        List<LedgerRow> ledger = List.of(LEDGER.get(0), LEDGER.get(1),
                new LedgerRow(3, 1, "202602", "INTERNAL", 1, 10L, "영업1팀", null, null, 1_000, 100, 900, 50));
        Report r = PayLaborCostService.build("202601", "202604", Basis.PERIOD, GroupBy.GRADE, ledger, List.of(),
                List.of(), Map.of(), Map.of());
        assertThat(r.rows()).extracting(Row::gradeName).containsExactly("과장", "대리", PayLaborCostService.UNKNOWN);
        assertThat(r.rows()).extracting(Row::deptName).containsOnlyNulls();
    }

    @Test
    void 기초_데이터는_출처를_나누고_같은_사원_귀속월에_확정본이_있으면_빼서_두번_세지_않는다() {
        List<OpeningRow> opening = List.of(new OpeningRow(1, "202601", 2_900_000, 290_000),
                new OpeningRow(1, "202603", 3_000_000, 300_000));
        Report r = build(Basis.PERIOD, GroupBy.DEPT, opening, HEADS);
        assertThat(r.skippedOpening()).isEqualTo(1);
        assertThat(r.bySource()).extracting(PayLaborCostService.SourceTotal::source)
                .containsExactly(Source.OPENING, Source.CALC, Source.EXTERNAL);
        var open = r.bySource().get(0).amounts();
        assertThat(open.gross()).isEqualTo(2_900_000);
        assertThat(open.employer()).isZero();
        assertThat(r.total().gross()).isEqualTo(10_100_000 + 2_900_000);
        long sum = r.bySource().stream().mapToLong(s -> s.amounts().gross()).sum();
        assertThat(sum).isEqualTo(r.total().gross());
        assertThat(r.rows()).extracting(Row::deptName).contains(PayLaborCostService.UNKNOWN);
    }

    @Test
    void 차수마다_통계_합계가_급여대장_확정본_합계와_같은지_대사한다() {
        Report ok = build(Basis.PERIOD, GroupBy.DEPT, List.of(), HEADS);
        assertThat(ok.ledgerMatched()).isTrue();
        assertThat(ok.checks()).allMatch(PayLaborCostService.RunCheck::matched);
        long ledgerGross = HEADS.stream().mapToLong(Head::gross).sum();
        long ledgerEmployer = HEADS.stream().mapToLong(Head::employer).sum();
        assertThat(ok.total().gross()).isEqualTo(ledgerGross);
        assertThat(ok.total().employer()).isEqualTo(ledgerEmployer);

        List<Head> off = List.of(HEADS.get(0), new Head(2, 2, "202604", "4월 정기", 1, 3_100_001, 310_000, 2_790_001, 290_000));
        Report bad = build(Basis.PERIOD, GroupBy.DEPT, List.of(), off);
        assertThat(bad.ledgerMatched()).isFalse();
        assertThat(bad.checks()).extracting(PayLaborCostService.RunCheck::matched).containsExactly(true, false);
    }

    @Test
    void 법인은_세션에서_꺼내고_기간_형식을_검사한다() {
        PayLaborCostStore store = mock(PayLaborCostStore.class);
        PayLedgerStore ledger = mock(PayLedgerStore.class);
        AuthUser user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn("C002");
        PayLaborCostService service = new PayLaborCostService(store, ledger);
        Report r = service.report(user, "2026-01", "2026-04", null, null);
        verify(store).ledgerRows("C002", "202601", "202604");
        verify(store).openingRows("C002", "202601", "202604");
        verify(store, never()).currentOrg(org.mockito.ArgumentMatchers.anyString());
        assertThat(r.basis()).isEqualTo(Basis.PERIOD);
        assertThat(r.rows()).isEmpty();
        assertThatThrownBy(() -> service.report(user, "2026-05", "2026-04", null, null))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.report(user, "202601", "2026-04", null, null))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.report(user, "2026-01", "2026-04", "NOW", null))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 엑셀에는_묶음_합계_출처_행이_들어간다() throws Exception {
        byte[] xlsx = PayLaborCostService.xlsx(build(Basis.PERIOD, GroupBy.DEPT,
                List.of(new OpeningRow(1, "202601", 1_000, 100)), HEADS));
        String sheet = "";
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(xlsx))) {
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (e.getName().contains("sheet1")) {
                    sheet = new String(zip.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        assertThat(sheet).contains("영업1팀", "합계", "급여대장 대사 일치", "기초 데이터", "우리 계산", "외부 결과")
                .contains("<v>10101000</v>");
    }
}
