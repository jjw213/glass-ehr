package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.dataimport.DataImportException;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.dataimport.DataImportService.Confirmed;
import com.glassehr.dataimport.DataImportService.Preview;
import com.glassehr.dataimport.ImportBatchStore;
import com.glassehr.employee.RequestActor;
import com.glassehr.payroll.PayOpeningStore.Month;
import com.glassehr.payroll.PayOpeningStore.Wage;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;

/**
 * 중간 구독 기초 데이터 가져오기(#422): 올해 누계·최근 임금. 우리 차수가 있는 달과 겹치면 거부, 끊겼다가 재구독한 빈 달 채우기,
 * 되돌리기 거부. 고객사는 2026-01~03 우리 계산 → 04~06 끊김 → 07 재구독 상황. 금액은 가짜 값.
 */
class PayOpeningImportTargetTest {

    private static final String ENTER = "C001";
    private static final RequestActor ACTOR = new RequestActor("pay1", RequestActor.Role.HR, "127.0.0.1", ENTER);
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-26T03:00:00Z"), ZoneId.of("Asia/Seoul"));
    private static final Set<YearMonth> RUN_MONTHS = Set.of(YearMonth.of(2026, 1), YearMonth.of(2026, 2),
            YearMonth.of(2026, 3), YearMonth.of(2026, 7));
    private static final String MONTH_HEADER = "사번,귀속월,과세지급액,비과세지급액,소득세,지방소득세,국민연금근로자분,건강보험근로자분,"
            + "장기요양보험근로자분,고용보험근로자분";
    private static final String WAGE_HEADER = "사번,시작일,종료일,일수,임금총액";

    private PayOpeningStore store;
    private PayRunStore runs;
    private PayOpeningMonthImportTarget months;
    private PayOpeningWageImportTarget wages;
    private final DataImportService svc = new DataImportService(mock(ImportBatchStore.class));

    @BeforeEach
    void setUp() {
        store = mock(PayOpeningStore.class);
        runs = mock(PayRunStore.class);
        PayEmpInfoStore emps = mock(PayEmpInfoStore.class);
        when(emps.empIdByNo(ENTER, "X0001")).thenReturn(Optional.of(1L));
        when(emps.empIdByNo(ENTER, "X0002")).thenReturn(Optional.of(2L));
        when(emps.empIdByNo(ENTER, "NOPE")).thenReturn(Optional.empty());
        when(store.runExists(eq(ENTER), any())).thenAnswer(a -> RUN_MONTHS.contains(a.getArgument(1)));
        when(store.firstRunMonth(eq(ENTER), any(), any())).thenAnswer(a -> {
            YearMonth from = a.getArgument(1);
            YearMonth to = a.getArgument(2);
            return RUN_MONTHS.stream().filter(m -> !m.isBefore(from) && !m.isAfter(to)).sorted().findFirst();
        });
        when(store.insertMonth(eq(ENTER), any(), eq("pay1"))).thenReturn(101L, 102L, 103L, 104L);
        when(store.insertWage(eq(ENTER), any(), eq("pay1"))).thenReturn(201L, 202L);
        months = new PayOpeningMonthImportTarget(store, emps, runs, CLOCK);
        wages = new PayOpeningWageImportTarget(store, emps, runs, CLOCK);
    }

    private static byte[] csv(String header, String... rows) {
        return ("﻿" + header + "\r\n" + String.join("\r\n", rows) + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void 재구독_사이_빈_달은_올해_누계로_채운다() {
        byte[] f = csv(MONTH_HEADER, "X0001,2026-04,3000000,200000,90000,9000,1,2,3,4",
                "X0001,2026-05,3000000,200000,90000,9000,1,2,3,4",
                "X0001,202606,3000000,,90000,9000,,,,");
        Preview p = svc.preview(months, ENTER, f);
        assertThat(p.confirmable()).as("%s", p.rows()).isTrue();
        // 금액 열은 미리보기에 보이지 않는다.
        assertThat(p.rows().toString()).doesNotContain("3000000");

        Confirmed c = svc.confirm(months, ENTER, f, "opening.csv", ACTOR);
        assertThat(c.labels()).containsExactly("X0001 2026-04", "X0001 2026-05", "X0001 2026-06");
        ArgumentCaptor<Month> m = ArgumentCaptor.forClass(Month.class);
        verify(store, org.mockito.Mockito.times(3)).insertMonth(eq(ENTER), m.capture(), eq("pay1"));
        Month june = m.getAllValues().get(2);
        assertThat(june.payMonth()).isEqualTo(YearMonth.of(2026, 6));
        assertThat(june.taxable()).isEqualTo(3_000_000L);
        assertThat(june.nontax()).isZero();
        assertThat(m.getAllValues().get(0).eiEmp()).isEqualTo(4L);
        // 확정 때 법인 잠금으로 차수 만들기와 줄 세운다.
        verify(runs, org.mockito.Mockito.atLeastOnce()).lockEnter(ENTER);
    }

    @Test
    void 우리_차수가_있는_달과_겹치면_거부한다() {
        byte[] f = csv(MONTH_HEADER, "X0001,2026-03,1,0,0,0,0,0,0,0", "X0002,2026-07,1,0,0,0,0,0,0,0",
                "X0002,2026-04,1,0,0,0,0,0,0,0");
        Preview p = svc.preview(months, ENTER, f);
        assertThat(p.confirmable()).isFalse();
        assertThat(p.rows().get(0).errors()).anyMatch(e -> e.contains("우리 급여 차수가 있는 달"));
        assertThat(p.rows().get(1).errors()).anyMatch(e -> e.contains("우리 급여 차수가 있는 달"));
        assertThat(p.rows().get(2).errors()).isEmpty();
        assertThatThrownBy(() -> svc.confirm(months, ENTER, f, "opening.csv", ACTOR))
                .isInstanceOf(DataImportService.NotConfirmableException.class);
        verify(store, never()).insertMonth(any(), any(), any());
    }

    @Test
    void 검사_뒤_같은_달_차수가_생기면_확정을_거부한다() {
        when(store.runExists(ENTER, YearMonth.of(2026, 4))).thenReturn(false, true);
        byte[] f = csv(MONTH_HEADER, "X0001,2026-04,1,0,0,0,0,0,0,0");
        assertThatThrownBy(() -> svc.confirm(months, ENTER, f, "opening.csv", ACTOR))
                .isInstanceOf(DataImportException.class)
                .satisfies(e -> assertThat(((DataImportException) e).status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insertMonth(any(), any(), any());
    }

    @Test
    void 올해_누계_행별_오류() {
        when(store.monthExists(ENTER, 2L, YearMonth.of(2026, 5))).thenReturn(true);
        byte[] f = csv(MONTH_HEADER,
                "NOPE,2026-04,1,0,0,0,0,0,0,0",
                "X0001,2026-13,1,0,0,0,0,0,0,0",
                "X0001,2027-01,1,0,0,0,0,0,0,0",
                "X0001,2026-04,-1,0,0,0,0,0,0,0",
                "X0002,2026-04,1,0,0,0,0,0,0,0",
                "X0002,2026-04,1,0,0,0,0,0,0,0",
                "X0002,2026-05,1,0,0,0,0,0,0,0");
        Preview p = svc.preview(months, ENTER, f);
        assertThat(p.rows().get(0).errors()).anyMatch(e -> e.contains("없는 사번"));
        assertThat(p.rows().get(1).errors()).anyMatch(e -> e.contains("YYYY-MM"));
        assertThat(p.rows().get(2).errors()).anyMatch(e -> e.contains("아직 오지 않은"));
        assertThat(p.rows().get(3).errors()).anyMatch(e -> e.contains("0 이상"));
        assertThat(p.rows().get(4).errors()).isEmpty();
        assertThat(p.rows().get(5).errors()).anyMatch(e -> e.contains("두 번"));
        assertThat(p.rows().get(6).errors()).anyMatch(e -> e.contains("이미 있어요"));
        // 오류 문구에 금액을 쓰지 않는다.
        assertThat(p.rows().get(3).toString()).doesNotContain("-1");
    }

    @Test
    void 그_사원의_같은_해_뒤_확정_차수가_있으면_미리보기와_확정에서_거부한다() {
        // 7월 차수가 이미 지급된 사원의 4월 누계는 넣으면 되돌릴 수 없으므로 처음부터 받지 않는다.
        when(store.confirmedRunAfter(ENTER, 1L, YearMonth.of(2026, 4), 2026)).thenReturn(true);
        byte[] f = csv(MONTH_HEADER, "X0001,2026-04,1,0,0,0,0,0,0,0", "X0002,2026-04,1,0,0,0,0,0,0,0");
        Preview p = svc.preview(months, ENTER, f);
        assertThat(p.confirmable()).isFalse();
        assertThat(p.rows().get(0).errors()).anyMatch(e -> e.contains("확정·지급한 급여 차수"));
        assertThat(p.rows().get(1).errors()).isEmpty();
        assertThatThrownBy(() -> svc.confirm(months, ENTER, f, "opening.csv", ACTOR))
                .isInstanceOf(DataImportService.NotConfirmableException.class);
        verify(store, never()).insertMonth(any(), any(), any());
    }

    @Test
    void 검사_뒤_그_사원의_뒤_확정_차수가_생기면_확정을_거부한다() {
        when(store.confirmedRunAfter(ENTER, 1L, YearMonth.of(2026, 4), 2026)).thenReturn(false, true);
        byte[] f = csv(MONTH_HEADER, "X0001,2026-04,1,0,0,0,0,0,0,0");
        assertThatThrownBy(() -> svc.confirm(months, ENTER, f, "opening.csv", ACTOR))
                .isInstanceOf(DataImportException.class)
                .satisfies(e -> assertThat(((DataImportException) e).status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insertMonth(any(), any(), any());
    }

    @Test
    void 올해_누계_되돌리기는_그_뒤_확정_차수가_있으면_거부한다() {
        when(store.findMonth(ENTER, 101L)).thenReturn(Optional.of(new Month(1L, YearMonth.of(2026, 4), 0, 0, 0, 0, 0, 0,
                0, 0)));
        when(store.confirmedRunAfter(ENTER, 1L, YearMonth.of(2026, 4), 2026)).thenReturn(true);
        assertThatThrownBy(() -> months.undo(ENTER, 101L, "X0001 2026-04", ACTOR))
                .isInstanceOf(DataImportException.class)
                .satisfies(e -> assertThat(((DataImportException) e).status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).deleteMonth(any(), anyLong());

        when(store.findMonth(ENTER, 102L)).thenReturn(Optional.of(new Month(1L, YearMonth.of(2026, 5), 0, 0, 0, 0, 0, 0,
                0, 0)));
        months.undo(ENTER, 102L, "X0001 2026-05", ACTOR);
        verify(store).deleteMonth(ENTER, 102L);
    }

    @Test
    void 최근_임금은_차수_없는_기간만_받는다() {
        byte[] f = csv(WAGE_HEADER, "X0001,2026-04-01,2026-06-30,91,9000000",
                "X0002,2026-03-01,2026-04-30,61,1",
                "X0002,2026-04-01,2026-04-30,31,1",
                "X0002,2026-05-01,2026-05-31,30,1",
                "X0002,2026-05-15,2026-06-14,31,1",
                "X0002,2026-06-30,2026-06-01,1,1",
                "X0002,2026-12-01,2026-12-26,26,1");
        Preview p = svc.preview(wages, ENTER, f);
        assertThat(p.rows().get(0).errors()).isEmpty();
        assertThat(p.rows().get(1).errors()).anyMatch(e -> e.contains("2026-03") && e.contains("우리 급여 차수"));
        assertThat(p.rows().get(2).errors()).anyMatch(e -> e.contains("일수"));
        assertThat(p.rows().get(3).errors()).isEmpty();
        assertThat(p.rows().get(4).errors()).anyMatch(e -> e.contains("겹치는 기간"));
        assertThat(p.rows().get(5).errors()).anyMatch(e -> e.contains("종료일이 시작일보다"));
        assertThat(p.rows().get(6).errors()).anyMatch(e -> e.contains("오늘 전"));
        assertThat(p.rows().toString()).doesNotContain("9000000");
    }

    @Test
    void 최근_임금_저장과_기존_기간_겹침() {
        when(store.wageOverlaps(ENTER, 2L, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31))).thenReturn(true);
        Preview bad = svc.preview(wages, ENTER, csv(WAGE_HEADER, "X0002,2026-05-01,2026-05-31,31,1"));
        assertThat(bad.rows().get(0).errors()).anyMatch(e -> e.contains("이미 넣은"));

        Confirmed c = svc.confirm(wages, ENTER, csv(WAGE_HEADER, "X0001,2026-04-01,2026-06-30,91,9000000"), "w.csv",
                ACTOR);
        assertThat(c.labels()).containsExactly("X0001 2026-04-01~2026-06-30");
        ArgumentCaptor<Wage> w = ArgumentCaptor.forClass(Wage.class);
        verify(store).insertWage(eq(ENTER), w.capture(), eq("pay1"));
        assertThat(w.getValue().days()).isEqualTo(91);
        assertThat(w.getValue().amount()).isEqualTo(9_000_000L);
        assertThat(List.of(w.getValue().from(), w.getValue().to()))
                .containsExactly(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 30));
    }
}
