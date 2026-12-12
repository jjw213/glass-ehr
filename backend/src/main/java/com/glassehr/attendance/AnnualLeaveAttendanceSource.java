package com.glassehr.attendance;

import com.glassehr.appointment.LeaveAttendancePeriods;
import com.glassehr.attendance.AnnualLeaveRules.Attendance;
import com.glassehr.attendance.AnnualLeaveRules.DateRange;
import com.glassehr.attendance.DailyAttendanceService.Day;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 연차 출근율 입력(근로기준법 제60조 제1항·제2항·제6항)을 모은다. 일별 판정(#114 {@link DailyAttendanceService})으로
 * 소정근로일·결근일을, 휴직 기간(#115 {@link LeaveAttendancePeriods})과 승인된 법정휴가(#36)로 출근 간주 기간을 만든다.
 *
 * <p>값을 추정하지 않는다. 출근율에 어떻게 넣을지 법령 근거(fixture)가 아직 없는 날·기간이 있으면
 * {@link Input#unresolved()}에 사유를 남기고 그 사원은 원장에 쓰지 않는다:
 * 근무유형 미배정일(소정근로일을 알 수 없음), 법정휴가가 아닌 무급 휴가일과 반일 결근(출근·결근·제외 중 어느 것인지),
 * 소정근로일 제외 휴직(제외 후 비례 부여 여부).
 */
@Component
public class AnnualLeaveAttendanceSource {

    private static final Set<LeaveRequest.Status> APPROVED = Set.of(LeaveRequest.Status.APPROVED);

    private final DailyAttendanceService daily;
    private final LeaveAttendancePeriods leavePeriods;
    private final LeaveRequestRepository leaveRequests;

    public AnnualLeaveAttendanceSource(DailyAttendanceService daily, LeaveAttendancePeriods leavePeriods,
            LeaveRequestRepository leaveRequests) {
        this.daily = daily;
        this.leavePeriods = leavePeriods;
        this.leaveRequests = leaveRequests;
    }

    /**
     * @param attendance 출근율 판단 자료
     * @param unresolved 처리할 수 없는 날·기간 사유(비어 있어야 계산에 쓴다)
     * @param inputNotes 연결되지 않은 입력 표시(값은 비워 두고 표시만 남긴다)
     */
    public record Input(Attendance attendance, List<String> unresolved, Set<String> inputNotes) {
    }

    /** [from, to](양 끝 포함)의 입력. to 가 from 보다 앞이면 빈 자료. */
    public Input load(String enterCd, long empId, LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            return new Input(new Attendance(Set.of(), Set.of(), List.of()), List.of(), Set.of());
        }
        List<Day> days = new ArrayList<>();
        for (LocalDate s = from; !s.isAfter(to); s = s.plusDays(DailyAttendanceService.MAX_RANGE_DAYS)) {
            LocalDate e = s.plusDays(DailyAttendanceService.MAX_RANGE_DAYS - 1L);
            days.addAll(daily.judge(enterCd, empId, s, e.isAfter(to) ? to : e).days());
        }
        List<DateRange> statutory = leaveRequests.findOverlapping(enterCd, List.of(empId), APPROVED, from, to).stream()
                .filter(r -> r.getProcessType() == LeaveRequest.ProcessType.STATUTORY)
                .map(r -> new DateRange(r.getStartDate(), r.getEndDate()))
                .toList();
        return build(days, leavePeriods.periods(enterCd, empId, from, to), statutory);
    }

    /**
     * 날별 판정, 휴직 기간, 승인된 법정휴가 기간을 출근율 자료로 바꾼다.
     *
     * @param statutory 승인된 법정휴가(출산전후휴가·배우자 출산휴가·생리휴가·가족돌봄휴가) 기간. 근로기준법 제60조 제6항
     *                  제2호(출산전후휴가)와 고용노동부 출근율 해석(배우자 출산·생리·가족돌봄휴가)에 따라 출근으로 본다
     *                  (tests/legal-fixtures/annual-leave.csv 출산전후휴가_출근간주·배우자출산휴가_사용월_개근 등).
     */
    static Input build(List<Day> days, List<LeaveAttendancePeriods.Period> periods, List<DateRange> statutory) {
        Set<LocalDate> scheduled = new HashSet<>();
        Set<LocalDate> absent = new HashSet<>();
        Set<String> unresolved = new LinkedHashSet<>();
        for (Day d : days) {
            switch (d.status()) {
                case PRESENT -> scheduled.add(d.date());
                case ABSENT -> {
                    scheduled.add(d.date());
                    absent.add(d.date());
                }
                case PAID_LEAVE -> {
                    // 근로기준법 제60조의 연차 유급휴가를 포함한 승인 유급휴가일은 소정근로일이지만 결근일은 아니다.
                    scheduled.add(d.date());
                }
                case HOLIDAY, OFF_DAY -> {
                    // 근로기준법 제55조 휴일·휴무일은 소정근로일이 아니다.
                }
                case NOT_SCHEDULED -> unresolved.add("근무유형 미배정일이 있어 소정근로일을 알 수 없어요: " + d.date());
                case UNPAID_LEAVE -> {
                    if (within(statutory, d.date())) {
                        // 무급 법정휴가일(생리휴가·가족돌봄휴가, 출산전후휴가 유급 일수 뒤)도 출근 간주 기간이다.
                        scheduled.add(d.date());
                    } else {
                        unresolved.add("출근율 처리 기준이 없는 날이에요(" + d.status() + "): " + d.date());
                    }
                }
                case HALF_DAY_ABSENT ->
                        unresolved.add("출근율 처리 기준이 없는 날이에요(" + d.status() + "): " + d.date());
                case NEEDS_REVIEW ->
                        // #285 미타각 확인 필요: 결근으로 세지도, 출근으로 단정하지도 않는다(담당자 확인 뒤 재계산).
                        unresolved.add("출근 기록 확인이 필요한 날이 있어요: " + d.date());
            }
        }
        List<DateRange> deemed = new ArrayList<>(statutory);
        for (LeaveAttendancePeriods.Period p : periods) {
            if (p.treatment() == LeaveAttendancePeriods.Treatment.DEEMED_ATTENDANCE) {
                // 제60조 제6항: 출근한 것으로 본다(휴직 유형 규칙 hr_leave_attendance_rule 의 근거 문구 참고).
                deemed.add(new DateRange(p.startDate(), p.endDate()));
            } else {
                unresolved.add("소정근로일 제외 휴직의 연차 처리 기준이 없어요(" + p.typeCode() + "): "
                        + p.startDate() + "~" + p.endDate());
            }
        }
        // 출근 간주 기간의 날은 결근 판정이어도 출근으로 센다(Attendance#absentIn).
        return new Input(new Attendance(scheduled, absent, deemed), List.copyOf(unresolved), Set.of());
    }

    static Input build(List<Day> days, List<LeaveAttendancePeriods.Period> periods) {
        return build(days, periods, List.of());
    }

    private static boolean within(List<DateRange> ranges, LocalDate d) {
        return ranges.stream().anyMatch(r -> !d.isBefore(r.from()) && !d.isAfter(r.to()));
    }
}
