package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.attendance.WeekBoundary.WeekRange;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** 1주 경계 계산(#355). 날짜는 가상의 달력 예시이고 법정 수치를 담지 않는다. */
class WeekBoundaryTest {

    private static final LocalDate MON = LocalDate.of(2026, 11, 2);

    private static LocalDate d(int day) {
        return LocalDate.of(2026, 11, day);
    }

    private static WeekRange range(int from, int to) {
        return new WeekRange(d(from), d(to));
    }

    @Test
    void 기본_월요일_시작이면_월부터_일까지() {
        WeekBoundary b = WeekBoundary.ofEnter(DayOfWeek.MONDAY, new TreeMap<>());
        assertThat(b.weekOf(d(4))).isEqualTo(range(2, 8));
        assertThat(b.weekOf(MON)).isEqualTo(range(2, 8));
        assertThat(b.weekOf(d(8))).isEqualTo(range(2, 8));
    }

    @Test
    void 일요일_시작이면_일부터_토까지() {
        WeekBoundary b = WeekBoundary.ofEnter(DayOfWeek.SUNDAY, new TreeMap<>());
        assertThat(b.weekOf(d(4))).isEqualTo(range(1, 7));
        assertThat(b.weekOf(d(8))).isEqualTo(range(8, 14));
    }

    @Test
    void 법인_설정을_바꾼_날짜부터_새_주이고_직전_주는_짧은_주() {
        TreeMap<LocalDate, DayOfWeek> switches = new TreeMap<>();
        switches.put(d(4), DayOfWeek.SUNDAY); // 수요일에 월 → 일 시작으로 바꿈
        WeekBoundary b = WeekBoundary.ofEnter(DayOfWeek.MONDAY, switches);
        assertThat(b.weekOf(d(2))).isEqualTo(range(2, 3));
        assertThat(b.weekOf(d(3))).isEqualTo(range(2, 3));
        assertThat(b.weekOf(d(4))).isEqualTo(range(4, 7));
        assertThat(b.weekOf(d(8))).isEqualTo(range(8, 14));
        assertThat(b.weekOf(LocalDate.of(2026, 10, 30))).isEqualTo(new WeekRange(LocalDate.of(2026, 10, 26), d(1)));
    }

    @Test
    void 주_중간에_근무유형이_바뀌면_그_주는_바뀌기_전_경계를_끝까지_쓴다() {
        List<WeekBoundary.Override> overrides = List.of(new WeekBoundary.Override(d(4), null, DayOfWeek.SUNDAY));
        WeekBoundary b = new WeekBoundary(DayOfWeek.MONDAY, new TreeMap<>(), overrides);
        assertThat(b.weekOf(d(5))).isEqualTo(range(2, 8));
        assertThat(b.weekOf(d(8))).isEqualTo(range(2, 8));
        // 다음 주부터 새 경계(일요일 시작). 새 경계의 첫 주는 짧다.
        assertThat(b.weekOf(d(9))).isEqualTo(range(9, 14));
        assertThat(b.weekOf(d(15))).isEqualTo(range(15, 21));
    }

    @Test
    void 근무유형_덮어쓰기가_끝나면_법인_기준으로_돌아간다() {
        List<WeekBoundary.Override> overrides =
                List.of(new WeekBoundary.Override(d(1), d(11), DayOfWeek.SUNDAY)); // 11-01~11-10 일요일 시작
        WeekBoundary b = new WeekBoundary(DayOfWeek.MONDAY, new TreeMap<>(), overrides);
        assertThat(b.weekOf(d(9))).isEqualTo(range(8, 14));
        assertThat(b.weekOf(d(14))).isEqualTo(range(8, 14));
        assertThat(b.weekOf(d(15))).isEqualTo(range(15, 15));
        assertThat(b.weekOf(d(16))).isEqualTo(range(16, 22));
    }

    @Test
    void 기간에_걸친_주는_빈틈없이_이어진다() {
        TreeMap<LocalDate, DayOfWeek> switches = new TreeMap<>();
        switches.put(d(4), DayOfWeek.SUNDAY);
        WeekBoundary b = WeekBoundary.ofEnter(DayOfWeek.MONDAY, switches);
        List<WeekRange> weeks = b.weeksCovering(d(1), d(20));
        assertThat(weeks).containsExactly(new WeekRange(LocalDate.of(2026, 10, 26), d(1)), range(2, 3), range(4, 7),
                range(8, 14), range(15, 21));
        for (int i = 1; i < weeks.size(); i++) {
            assertThat(weeks.get(i).start()).isEqualTo(weeks.get(i - 1).end().plusDays(1));
        }
    }

    @Test
    void 주는_7일을_넘을_수_없다() {
        assertThatThrownBy(() -> new WeekRange(d(1), d(8))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 일곱_날보다_짧은_주만_짧은_주다() {
        assertThat(range(1, 7).isShort()).isFalse();
        assertThat(range(2, 3).isShort()).isTrue();
        assertThat(range(4, 4).isShort()).isTrue();
    }
}
