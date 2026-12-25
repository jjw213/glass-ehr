package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/**
 * 모듈 읽기 전용 기간 경계(#428). 날짜는 Asia/Seoul 기준 달력 날짜(DbTenantModuleResolver 가 LocalDate.now(SEOUL)로 넘긴다).
 * DB 행으로 확인하는 것은 TenantModuleOracleTest.
 */
class ModuleReadOnlyPeriodTest {

    private static final LocalDate START = LocalDate.of(2026, 1, 1);
    private static final LocalDate END = LocalDate.of(2026, 1, 31);

    private static LocalDate until(boolean enabled, LocalDate endsAt, LocalDate disabledOn, int days, LocalDate date) {
        LocalDate lastOn = DbTenantModuleResolver.lastOnDay(enabled, START, endsAt, disabledOn);
        return lastOn == null ? null : DbTenantModuleResolver.readOnlyUntil(lastOn, days, date);
    }

    @Test
    void 종료일_당일은_켜짐이고_다음_날부터_기간_마지막_날까지_읽기_전용_그다음_날_꺼짐() {
        LocalDate last = LocalDate.of(2026, 3, 2); // 1/31 + 30일
        assertThat(until(true, END, null, 30, END)).isNull(); // 당일: 아직 켜짐(읽기 전용 아님)
        assertThat(until(true, END, null, 30, END.plusDays(1))).isEqualTo(last); // 다음 날
        assertThat(until(true, END, null, 30, last)).isEqualTo(last); // 기간 마지막 날
        assertThat(until(true, END, null, 30, last.plusDays(1))).isNull(); // 그다음 날: 꺼짐
    }

    @Test
    void 윤년_2월_말_종료도_달력_날짜로_센다() {
        LocalDate end = LocalDate.of(2028, 2, 28);
        assertThat(until(true, end, null, 1, LocalDate.of(2028, 2, 29))).isEqualTo(LocalDate.of(2028, 2, 29));
        assertThat(until(true, end, null, 1, LocalDate.of(2028, 3, 1))).isNull();
    }

    @Test
    void 기간_0일이면_종료일_다음_날_바로_꺼진다() {
        assertThat(until(true, END, null, 0, END.plusDays(1))).isNull();
        assertThat(until(false, null, LocalDate.of(2026, 2, 10), 0, LocalDate.of(2026, 2, 10))).isNull();
    }

    @Test
    void 바로_끈_모듈은_끈_날부터_읽기_전용() {
        LocalDate off = LocalDate.of(2026, 2, 10);
        assertThat(until(false, null, off, 5, off)).isEqualTo(LocalDate.of(2026, 2, 14));
        assertThat(until(false, null, off, 5, LocalDate.of(2026, 2, 14))).isEqualTo(LocalDate.of(2026, 2, 14));
        assertThat(until(false, null, off, 5, LocalDate.of(2026, 2, 15))).isNull();
        // 종료일이 끈 날보다 이르면 종료일 기준(이미 지난 기간을 끄는 것으로 늘리지 않는다)
        assertThat(until(false, END, off, 5, off)).isNull();
        assertThat(until(false, END, off, 5, LocalDate.of(2026, 2, 5))).isEqualTo(LocalDate.of(2026, 2, 5));
        // 끈 날을 모르는 옛 행(V129 전)은 지금처럼 바로 꺼짐
        assertThat(until(false, null, null, 5, off)).isNull();
    }

    @Test
    void 끝이_없거나_켜지기_전에_끝난_구독은_읽기_전용이_없다() {
        assertThat(DbTenantModuleResolver.lastOnDay(true, START, null, null)).isNull();
        assertThat(DbTenantModuleResolver.lastOnDay(false, START, null, START)).isNull(); // 시작일에 끔: 켜진 날 없음
        assertThat(DbTenantModuleResolver.lastOnDay(true, LocalDate.of(2026, 2, 1), END, null)).isNull();
    }
}
