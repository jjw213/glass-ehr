package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.attendance.AttendanceExceptionRequest.Kind;
import com.glassehr.attendance.WorkHoursCalculator.Interval;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 간주 실적에 승인된 예외 신청 반영(#285·#286, WorkHoursService.applyExceptions). 날짜는 가짜 값(2099년). */
class WorkHoursExceptionApplyTest {

    private static final LocalDate DAY = LocalDate.of(2099, 3, 2);
    private static final Interval DEEMED = new Interval(DAY.atTime(9, 0), DAY.atTime(18, 0));

    private static AttendanceExceptionRequest outing(int start, int end) {
        return new AttendanceExceptionRequest("C001", 5L, DAY, "OUTING", Kind.OUTING, null, start, end, "은행", null,
                DAY.atStartOfDay());
    }

    @Test
    void 야간_근무에서_다음_날_새벽_외출을_차감한다() {
        LocalDate tomorrow = DAY.plusDays(1);
        Interval night = new Interval(DAY.atTime(22, 0), tomorrow.atTime(7, 0));
        assertThat(WorkHoursService.applyExceptions(night, List.of(outing(1560, 1620)), new LinkedHashSet<>()))
                .containsExactly(new Interval(night.start(), tomorrow.atTime(2, 0)),
                        new Interval(tomorrow.atTime(3, 0), night.end()));
    }

    @Test
    void 외출_구간을_빼서_근무_구간이_둘로_나뉜다() {
        Set<String> issues = new LinkedHashSet<>();
        List<Interval> out = WorkHoursService.applyExceptions(DEEMED, List.of(outing(14 * 60, 15 * 60 + 30)), issues);
        assertThat(out).containsExactly(new Interval(DAY.atTime(9, 0), DAY.atTime(14, 0)),
                new Interval(DAY.atTime(15, 30), DAY.atTime(18, 0)));
        assertThat(issues).containsExactly(WorkHoursService.ISSUE_OUTING);
    }

    @Test
    void 근무_구간_밖_외출은_실적을_바꾸지_않고_지각과_함께_적용된다() {
        Set<String> issues = new LinkedHashSet<>();
        AttendanceExceptionRequest late = new AttendanceExceptionRequest("C001", 5L, DAY, Kind.LATE, 60, "교통",
                DAY.atStartOfDay());
        List<Interval> out = WorkHoursService.applyExceptions(DEEMED,
                List.of(late, outing(8 * 60, 10 * 60 + 30), outing(19 * 60, 20 * 60)), issues);
        assertThat(out).containsExactly(new Interval(DAY.atTime(10, 30), DAY.atTime(18, 0)));
        assertThat(issues).contains(WorkHoursService.ISSUE_LATE, WorkHoursService.ISSUE_OUTING);
    }

    @Test
    void 결근이면_근무_구간이_없다() {
        Set<String> issues = new LinkedHashSet<>();
        AttendanceExceptionRequest absent = new AttendanceExceptionRequest("C001", 5L, DAY, Kind.ABSENT, null, "사유",
                DAY.atStartOfDay());
        assertThat(WorkHoursService.applyExceptions(DEEMED, List.of(absent), issues)).isEmpty();
        assertThat(issues).containsExactly(WorkHoursService.ISSUE_EXCEPTION_ABSENT);
    }
}
