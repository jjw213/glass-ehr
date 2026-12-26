package com.glassehr.appointment;

import com.glassehr.appointment.HrAppointment.Snapshot;
import com.glassehr.code.CodeSysTypes.AppointmentType;
import com.glassehr.employee.Employee;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 한 사원의 확정 발령 이력으로 기준일의 소속·직급·직책·재직상태와 휴직 기간을 계산한다. 저장소를 쓰지 않는다.
 * 설계: docs/hr-appointment-design.md 6장.
 *
 * <ul>
 *   <li>이력 = 확정된 발령 중 취소 발령이 아니고, 확정된 취소 발령으로 되돌려지지 않은 것. 순서는 발령일 → 확정일시 → ID
 *       (같은 날 여러 발령은 먼저 확정한 것부터 적용).</li>
 *   <li>기준일 값 = 기준일까지(당일 포함) 이력 중 마지막 발령의 이후 값. 미래 날짜 발령은 그날부터 반영된다.</li>
 *   <li>기준일까지 이력이 없으면 가장 앞선 확정 발령(취소된 것 포함)의 이전 값. 확정 발령이 하나도 없으면 사원 행 값,
 *       재직상태는 퇴직일 기준(퇴직일 당일까지는 재직).</li>
 *   <li>입사일 전 날짜는 값이 없다.</li>
 *   <li>퇴직 발령(2026-12-26): 사원 퇴직일이 발령일과 같으면(법인 설정 '발령일이 퇴직일') 퇴직일 다음 날부터 퇴직으로 본다.
 *       퇴직일이 발령일 전날이거나 비어 있으면 발령일부터 퇴직. 근로자 명부 퇴직일(당일까지 재직)과 재직상태가 하루도
 *       어긋나지 않게 한다({@link #applyDate}). 이때 같은 날 나중에 확정한 발령의 소속·직급·직책은 퇴직 뒤에도
 *       유지하고 재직상태만 퇴직으로 본다.</li>
 * </ul>
 */
final class AppointmentHistory {

    static final Comparator<HrAppointment> ORDER = Comparator.comparing(HrAppointment::getEffectiveDate)
            .thenComparing(HrAppointment::getConfirmedAt, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(HrAppointment::getApptId, Comparator.nullsLast(Comparator.naturalOrder()));

    /**
     * 휴직 1건. 시작일·종료일 모두 포함. {@code endDate}는 복직·퇴직 발령으로 앞당겨졌으면 그 발령일 전날,
     * 아니면 종료 예정일. {@code endedByApptId}는 휴직을 끝낸 복직·퇴직 발령(없으면 null).
     */
    record LeavePeriod(long empId, long leaveApptId, LocalDate startDate, LocalDate plannedEndDate, LocalDate endDate,
            Long endedByApptId, String reason, String leaveTypeCode) {

        boolean overlaps(LocalDate from, LocalDate to) {
            return !endDate.isBefore(from) && !startDate.isAfter(to);
        }
    }

    private final Employee employee;
    /** 확정된 발령 전체(취소 발령·취소된 발령 포함), 순서대로. */
    private final List<HrAppointment> confirmed;
    /** 이력(취소 발령과 취소된 원 발령 제외), 순서대로. */
    private final List<HrAppointment> active;
    /** 발령코드 → 처리방식(#142). 휴직·복직·퇴직은 코드값이 아니라 처리방식으로 본다. */
    private final Map<String, AppointmentType> types;

    /**
     * @param appointments 이 사원의 발령(미확정 포함, 순서 무관)
     * @param cancelLinks  취소 발령 ID → 원 발령 ID (이 사원 것만 들어 있지 않아도 된다)
     * @param types        그 법인의 발령코드 → 처리방식
     */
    AppointmentHistory(Employee employee, Collection<HrAppointment> appointments, Map<Long, Long> cancelLinks,
            Map<String, AppointmentType> types) {
        this.employee = employee;
        this.types = types;
        this.confirmed = appointments.stream().filter(HrAppointment::isConfirmed).sorted(ORDER).toList();
        Set<Long> cancelIds = appointments.stream().map(HrAppointment::getApptId)
                .filter(cancelLinks::containsKey).collect(Collectors.toSet());
        Set<Long> cancelledIds = confirmed.stream().map(HrAppointment::getApptId)
                .filter(cancelIds::contains).map(cancelLinks::get).collect(Collectors.toSet());
        this.active = confirmed.stream()
                .filter(a -> !cancelIds.contains(a.getApptId()))
                .filter(a -> !cancelledIds.contains(a.getApptId()))
                .toList();
    }

    /** 이력에 들어 있는(확정됐고 취소되지 않은) 발령인지. */
    boolean isActive(long apptId) {
        return active.stream().anyMatch(a -> a.getApptId() == apptId);
    }

    Optional<HrAppointment> retirement() {
        return active.stream().filter(a -> typeOf(a) == AppointmentType.RETIREMENT).findFirst();
    }

    /** 이력의 마지막 발령. */
    Optional<HrAppointment> last() {
        return active.isEmpty() ? Optional.empty() : Optional.of(active.get(active.size() - 1));
    }

    Long departmentAtHire() {
        return stateOn(employee.getHireDate()).orElseThrow().deptId();
    }

    /** 기준일 값. 입사일 전이면 빈 값. */
    Optional<Snapshot> stateOn(LocalDate date) {
        if (date.isBefore(employee.getHireDate())) {
            return Optional.empty();
        }
        // 소속·직급·직책은 기준일까지 반영된 발령 중 순서상 마지막 것, 재직상태는 반영일이 가장 늦은 것(같으면 나중 확정).
        // 퇴직 발령은 반영일이 발령일 다음 날일 수 있어, 퇴직 발령(발령일이 퇴직일) 뒤에 같은 날 전보를 확정하면
        // 다음 날은 전보 뒤 소속 그대로 퇴직 상태가 된다.
        HrAppointment lastByOrder = null;
        HrAppointment lastByApply = null;
        for (HrAppointment a : active) {
            if (applyDate(a).isAfter(date)) {
                continue;
            }
            lastByOrder = a;
            if (lastByApply == null || !applyDate(a).isBefore(applyDate(lastByApply))) {
                lastByApply = a;
            }
        }
        if (lastByOrder != null) {
            Snapshot org = lastByOrder.after();
            return Optional.of(new Snapshot(org.deptId(), org.jobGradeCode(), org.jobTitleCode(),
                    lastByApply.after().status()));
        }
        if (!confirmed.isEmpty() && confirmed.get(0).before().status() != null) {
            return Optional.of(confirmed.get(0).before());
        }
        EmpStatus status = employee.getRetireDate() != null && employee.getRetireDate().isBefore(date)
                ? EmpStatus.RETIRED : EmpStatus.ACTIVE;
        return Optional.of(new Snapshot(employee.getCurrentDeptId(), employee.getJobGradeCode(),
                employee.getJobTitleCode(), status));
    }

    /** 기준일 및 그 뒤 발령일의 최종 상태를 검사한다. 같은 날 발령은 마지막 확정 결과만 센다. */
    boolean belongsToDeptOnOrAfter(long deptId, LocalDate date) {
        LocalDate start = date.isBefore(employee.getHireDate()) ? employee.getHireDate() : date;
        java.util.Set<LocalDate> points = new java.util.TreeSet<>();
        points.add(start);
        active.stream().map(this::applyDate).filter(d -> d.isAfter(start)).forEach(points::add);
        return points.stream().anyMatch(d -> stateOn(d)
                .filter(s -> Objects.equals(s.deptId(), deptId) && s.status() != EmpStatus.RETIRED).isPresent());
    }

    /**
     * 휴직 기간(확정·미취소 휴직 발령). 휴직 뒤 처음 나오는 복직·퇴직 발령의 발령일이 종료 예정일 이하이면 그 전날에 끝난다.
     * 휴직 시작 전에 복직·퇴직했으면 휴직 기간이 없다. from~to(양끝 포함)와 겹치는 것만 돌려준다.
     */
    List<LeavePeriod> leavePeriods(LocalDate from, LocalDate to) {
        List<LeavePeriod> out = new ArrayList<>();
        for (int i = 0; i < active.size(); i++) {
            HrAppointment leave = active.get(i);
            if (typeOf(leave) != AppointmentType.LEAVE) {
                continue;
            }
            LocalDate end = leave.getLeaveEndDate();
            Long endedBy = null;
            for (int j = i + 1; j < active.size(); j++) {
                HrAppointment next = active.get(j);
                AppointmentType nextType = typeOf(next);
                if (nextType == AppointmentType.RETURN || nextType == AppointmentType.RETIREMENT) {
                    LocalDate dayBefore = applyDate(next).minusDays(1);
                    if (!dayBefore.isAfter(end)) {
                        end = dayBefore;
                        endedBy = next.getApptId();
                    }
                    break;
                }
            }
            // 퇴직 발령(발령일이 퇴직일)은 다음 날 반영되므로 같은 날 나중에 확정한 휴직보다 순서가 앞설 수 있다.
            // 휴직 발령일 뒤에 반영되는 앞선 퇴직도 휴직을 끝낸다.
            for (int j = 0; j < i; j++) {
                HrAppointment prev = active.get(j);
                if (typeOf(prev) == AppointmentType.RETIREMENT && applyDate(prev).isAfter(leave.getEffectiveDate())) {
                    LocalDate dayBefore = applyDate(prev).minusDays(1);
                    if (!dayBefore.isAfter(end)) {
                        end = dayBefore;
                        endedBy = prev.getApptId();
                    }
                }
            }
            if (end.isBefore(leave.getLeaveStartDate())) {
                continue;
            }
            LeavePeriod p = new LeavePeriod(Objects.requireNonNull(leave.getEmpId()), leave.getApptId(),
                    leave.getLeaveStartDate(), leave.getLeaveEndDate(), end, endedBy, leave.getReason(), leave.getLeaveTypeCode());
            if (p.overlaps(from, to)) {
                out.add(p);
            }
        }
        return out;
    }

    /**
     * 발령의 이후 값이 적용되는 첫날. 퇴직 발령이고 사원 퇴직일이 발령일과 같으면(퇴직일 당일까지 재직) 다음 날,
     * 그 밖에는 발령일.
     */
    LocalDate applyDate(HrAppointment a) {
        LocalDate d = a.getEffectiveDate();
        if (typeOf(a) == AppointmentType.RETIREMENT && d.equals(employee.getRetireDate())) {
            return d.plusDays(1);
        }
        return d;
    }

    /** 발령의 처리방식. 코드가 목록에 없으면(삭제는 참조 중이면 막힌다) null. */
    private AppointmentType typeOf(HrAppointment a) {
        return types.get(a.getApptTypeCode());
    }
}
