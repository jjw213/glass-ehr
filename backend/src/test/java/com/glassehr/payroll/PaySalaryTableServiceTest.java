package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.payroll.PayEmpInfoStore.Wage;
import com.glassehr.payroll.PaySalaryTableService.Preview;
import com.glassehr.payroll.PaySalaryTableService.Raise;
import com.glassehr.payroll.PaySalaryTableService.VersionRequest;
import com.glassehr.payroll.PaySalaryTableStore.Cell;
import com.glassehr.payroll.PaySalaryTableStore.Follower;
import com.glassehr.payroll.PaySalaryTableStore.Grade;
import com.glassehr.payroll.PaySalaryTableStore.Version;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 급여표(#513): 버전·기간 경계·일괄 인상·우선순위. */
class PaySalaryTableServiceTest {

    private static final LocalDate JAN = LocalDate.of(2027, 1, 1);
    private static final LocalDate MAR = LocalDate.of(2027, 3, 1);

    private final AuthUser user = new AuthUser("T001", "C001", "C001", "pay", null, Set.of("PAYROLL"),
            EnumSet.of(Permission.PAYROLL_CLOSE), Set.of(), "127.0.0.1");
    private final PaySalaryTableStore store = mock(PaySalaryTableStore.class);
    private final PayEmpInfoService empInfo = new PayEmpInfoService(mock(PayEmpInfoStore.class),
            mock(PayItemStore.class), null, store);
    private final PaySalaryTableService service = new PaySalaryTableService(store, empInfo, null);

    private void grades() {
        when(store.grades("C001")).thenReturn(List.of(new Grade("G1", "사원"), new Grade("G2", "대리")));
    }

    // ---- 일괄 인상 ----

    @Test
    void 율_인상은_정한_단위로_맺는다() {
        List<Cell> base = List.of(new Cell("G1", 1, 2_345_678L), new Cell("G1", 2, 2_500_000L));
        assertThat(PaySalaryTableService.raise(base, new Raise(1L, "RATE", new BigDecimal("3.5"), 1000L, "DOWN")))
                .containsExactly(new Cell("G1", 1, 2_427_000L), new Cell("G1", 2, 2_587_000L));
        assertThat(PaySalaryTableService.raise(base, new Raise(1L, "RATE", new BigDecimal("3.5"), 1000L, "HALF_UP")))
                .containsExactly(new Cell("G1", 1, 2_428_000L), new Cell("G1", 2, 2_588_000L));
        // 기본 1원 버림: 2,345,678 × 1.035 = 2,427,776.73
        assertThat(PaySalaryTableService.raise(base, new Raise(1L, "RATE", new BigDecimal("3.5"), null, null)).get(0)
                .amount()).isEqualTo(2_427_776L);
    }

    @Test
    void 금액_인상은_모든_칸에_더한다() {
        List<Cell> base = List.of(new Cell("G1", 1, 2_000_000L), new Cell("G2", 1, 2_500_000L));
        assertThat(PaySalaryTableService.raise(base, new Raise(1L, "AMOUNT", new BigDecimal("50000"), null, null)))
                .containsExactly(new Cell("G1", 1, 2_050_000L), new Cell("G2", 1, 2_550_000L));
        assertThatThrownBy(() -> PaySalaryTableService.raise(base,
                new Raise(1L, "AMOUNT", new BigDecimal("-2100000"), null, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> PaySalaryTableService.raise(base,
                new Raise(1L, "AMOUNT", new BigDecimal("10.5"), null, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 인상률_범위와_맺음_단위를_검사한다() {
        List<Cell> base = List.of(new Cell("G1", 1, 2_000_000L));
        assertThatThrownBy(() -> PaySalaryTableService.raise(base, new Raise(1L, "RATE", new BigDecimal("-100"), null, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> PaySalaryTableService.raise(base, new Raise(1L, "RATE", new BigDecimal("1.234"), null, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> PaySalaryTableService.raise(base, new Raise(1L, "RATE", BigDecimal.ONE, 7L, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> PaySalaryTableService.raise(base, new Raise(1L, "X", BigDecimal.ONE, null, null)))
                .isInstanceOf(PayrollInputException.class);
    }

    @Test
    void 칸_검사는_직급코드_호봉_중복을_막는다() {
        Set<String> g = Set.of("G1");
        assertThatThrownBy(() -> PaySalaryTableService.validCells(List.of(new Cell("ZZ", 1, 1L)), g))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> PaySalaryTableService.validCells(List.of(new Cell("G1", 0, 1L)), g))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> PaySalaryTableService.validCells(
                List.of(new Cell("G1", 1, 1L), new Cell("G1", 1, 2L)), g)).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> PaySalaryTableService.validCells(List.of(), g)).isInstanceOf(PayrollInputException.class);
    }

    // ---- 버전·기간 경계 ----

    @Test
    void 새_버전은_열린_앞_버전을_전날로_닫는다() {
        grades();
        when(store.versions("C001")).thenReturn(List.of(new Version(1L, JAN, null, null, 1)));
        when(store.version("C001", 1L)).thenReturn(Optional.of(new Version(1L, JAN, null, null, 1)));
        when(store.cells("C001", 1L)).thenReturn(List.of(new Cell("G1", 1, 2_000_000L)));
        when(store.insertVersion(eq("C001"), eq(MAR), any(), eq("pay"))).thenReturn(2L);
        when(store.version("C001", 2L)).thenReturn(Optional.of(new Version(2L, MAR, null, null, 1)));

        service.create(user, new VersionRequest(MAR, null, null,
                new Raise(1L, "AMOUNT", new BigDecimal("100000"), null, null)));

        // 2월 말일(윤년 아님 2027-02-28)로 닫힘
        verify(store).updateTo("C001", 1L, LocalDate.of(2027, 2, 28), "pay");
        verify(store).insertCells("C001", 2L, MAR, List.of(new Cell("G1", 1, 2_100_000L)));
    }

    @Test
    void 시작일이_같거나_앞선_버전과_겹치면_막는다() {
        grades();
        when(store.versions("C001")).thenReturn(List.of(new Version(1L, MAR, null, null, 1)));
        List<Cell> cells = List.of(new Cell("G1", 1, 2_000_000L));
        assertThatThrownBy(() -> service.create(user, new VersionRequest(MAR, null, cells, null)))
                .isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> service.create(user, new VersionRequest(JAN, null, cells, null)))
                .isInstanceOf(PayrollInputException.class);
        verify(store, never()).insertVersion(anyString(), any(), any(), anyString());
    }

    @Test
    void 가장_최근_버전만_지우고_앞_버전을_다시_연다() {
        Version v1 = new Version(1L, JAN, LocalDate.of(2027, 2, 28), null, 1);
        Version v2 = new Version(2L, MAR, null, null, 1);
        when(store.versions("C001")).thenReturn(List.of(v1, v2));
        when(store.version("C001", 1L)).thenReturn(Optional.of(v1));
        when(store.version("C001", 2L)).thenReturn(Optional.of(v2));
        assertThatThrownBy(() -> service.delete(user, 1L)).isInstanceOf(PayrollInputException.class);
        service.delete(user, 2L);
        verify(store).updateTo("C001", 1L, null, "pay");
        verify(store).delete("C001", 2L);
    }

    @Test
    void 다른_법인_버전은_찾을_수_없다() {
        when(store.version("C001", 9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.detail(user, 9L)).isInstanceOf(PayrollInputException.class)
                .hasMessageContaining("찾을 수 없어요");
    }

    // ---- 변경 전후 비교 ----

    @Test
    void 비교는_기간에_닿는_따름_사원만_보이고_빠진_칸을_경고한다() {
        List<Follower> followers = List.of(
                new Follower(1L, 10L, "E01", "가나", "MONTHLY", "G1", 1, JAN, null),
                new Follower(2L, 11L, "E02", "다라", "MONTHLY", "G1", 1, JAN, LocalDate.of(2027, 2, 28)),
                new Follower(3L, 12L, "E03", "마바", "MONTHLY", "G2", 3, LocalDate.of(2027, 4, 1), null));
        Preview p = PaySalaryTableService.compare(MAR, null, Map.of("G1#1", 2_000_000L),
                List.of(new Cell("G1", 1, 2_100_000L)), followers, (g, s, d) -> "G1".equals(g) ? 2_000_000L : null);
        assertThat(p.cells()).singleElement().satisfies(c -> {
            assertThat(c.before()).isEqualTo(2_000_000L);
            assertThat(c.after()).isEqualTo(2_100_000L);
        });
        // 2월 말 종료 이력(E02)은 빠지고, 4월 시작 이력(E03)은 4월 1일 기준
        assertThat(p.employees()).extracting(e -> e.empNo()).containsExactly("E01", "E03");
        assertThat(p.employees().get(0).after()).isEqualTo(2_100_000L);
        assertThat(p.employees().get(1).from()).isEqualTo(LocalDate.of(2027, 4, 1));
        assertThat(p.employees().get(1).after()).isNull();
        assertThat(p.warnings()).singleElement().asString().contains("E03");
    }

    // ---- 우선순위 ----

    @Test
    void 개인_임금_이력이_기본으로_우선한다() {
        Wage own = new Wage(1L, 10L, "MONTHLY", 3_000_000L, JAN, null, null, null);
        List<PayCalcEngine.Warning> w = new ArrayList<>();
        assertThat(PayCalcService.applySalaryTable(Optional.of(own), MAR, (x, d) -> Optional.of(9L), w))
                .contains(own);
        assertThat(w).isEmpty();
    }

    @Test
    void 급여표_따름이면_그_날_유효한_버전_금액을_쓴다() {
        Wage follow = new Wage(1L, 10L, "MONTHLY", 2_000_000L, JAN, null, null, null, true, "G1", 1);
        // 기간 경계: 2월 28일까지 1버전, 3월 1일부터 2버전
        java.util.function.BiFunction<Wage, LocalDate, Optional<Long>> table =
                (x, d) -> Optional.of(d.isBefore(MAR) ? 2_000_000L : 2_100_000L);
        List<PayCalcEngine.Warning> w = new ArrayList<>();
        assertThat(PayCalcService.applySalaryTable(Optional.of(follow), LocalDate.of(2027, 2, 28), table, w)
                .orElseThrow().amount()).isEqualTo(2_000_000L);
        assertThat(PayCalcService.applySalaryTable(Optional.of(follow), MAR, table, w)
                .orElseThrow().amount()).isEqualTo(2_100_000L);
        assertThat(PayCalcService.applySalaryTable(Optional.of(follow), MAR, (x, d) -> Optional.empty(), w)).isEmpty();
        assertThat(w).singleElement().extracting(PayCalcEngine.Warning::code).isEqualTo("SALARY_TABLE_MISSING");
    }

    @Test
    void 급여표_따름_임금은_적용일_급여표_금액으로_저장한다() {
        grades();
        when(store.amountOn("C001", "G2", 3, MAR)).thenReturn(Optional.of(2_700_000L));
        Wage w = empInfo.checkWage("C001", 10L, new PayEmpInfoService.WageRequest("MONTHLY", null, MAR, null, null,
                null, true, "G2", 3));
        assertThat(w.amount()).isEqualTo(2_700_000L);
        assertThat(w.followTable()).isTrue();
        when(store.amountOn(anyString(), anyString(), anyInt(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> empInfo.checkWage("C001", 10L, new PayEmpInfoService.WageRequest("MONTHLY", null,
                MAR, null, null, null, true, "G2", 4))).isInstanceOf(PayrollInputException.class);
        assertThatThrownBy(() -> empInfo.checkWage("C001", 10L, new PayEmpInfoService.WageRequest("MONTHLY", null,
                MAR, null, null, null, true, "ZZ", 1))).isInstanceOf(PayrollInputException.class);
        verify(store, never()).cells(anyString(), anyLong());
    }
}
