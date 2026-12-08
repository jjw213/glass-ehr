package com.glassehr.appointment;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Service;

/**
 * 연차 출근율 산정용 기간 조회(#115). (사원, 기간) → 유형별 기간 목록. 연차 발생(#33)이 쓴다.
 *
 * <p>근로기준법 제60조 제6항: 업무상 부상·질병 휴업(제1호), 임신 중 여성의 휴가(제2호), 육아휴직(제3호) 기간은
 * 출근한 것으로 본다. 그 밖의 휴직처럼 근로제공 의무가 정지된 기간은 소정근로일에서 뺀다.
 * 어느 쪽인지는 코드에 두지 않고 기간을 공급하는 쪽이 기준값(휴직은 hr_leave_attendance_rule)에서 읽어 채운다.
 *
 * <p>공급원은 {@link LeavePeriodSource} 빈 전체다. 지금은 휴직 발령({@link AppointmentLeavePeriodSource})뿐이고,
 * 출산전후휴가(#36)는 같은 인터페이스를 구현해 빈으로 등록하면 함께 조회된다.
 */
@Service
public class LeaveAttendancePeriods {

    /** 출근율 처리. 값은 hr_leave_attendance_rule.attendance_treatment(V078)와 같다. */
    public enum Treatment {
        /** 출근한 것으로 본다(근로기준법 제60조 제6항 각 호) */
        DEEMED_ATTENDANCE,
        /** 소정근로일에서 뺀다 */
        EXCLUDED
    }

    /**
     * 기간 1건(양끝 포함, 조회 기간으로 잘라 돌려준다).
     *
     * @param source      공급원 이름(예: APPOINTMENT_LEAVE)
     * @param sourceId    공급원 안의 ID(휴직 발령 ID 등)
     * @param typeCode    유형 코드(휴직이면 LEAVE_OF_ABSENCE_TYPE 코드)
     * @param processType 유형의 처리방식(휴직이면 CodeSysTypes.LeaveOfAbsenceType)
     * @param legalBasis  출근율 처리 근거 문구
     */
    public record Period(long empId, String source, long sourceId, String typeCode, String typeName,
            String processType, Treatment treatment, String legalBasis, LocalDate startDate, LocalDate endDate) {

        public Period {
            Objects.requireNonNull(treatment, "treatment");
            if (endDate.isBefore(startDate)) {
                throw new IllegalArgumentException("종료일이 시작일보다 앞서요: " + startDate + "~" + endDate);
            }
        }

        /** from~to(양끝 포함)로 자른 기간. 겹치지 않으면 null. */
        Period clip(LocalDate from, LocalDate to) {
            LocalDate s = startDate.isBefore(from) ? from : startDate;
            LocalDate e = endDate.isAfter(to) ? to : endDate;
            if (e.isBefore(s)) {
                return null;
            }
            return new Period(empId, source, sourceId, typeCode, typeName, processType, treatment, legalBasis, s, e);
        }
    }

    /** 출근율 기간 공급원. 구현은 from~to와 겹치는 기간을 돌려준다(자르지 않아도 된다). */
    public interface LeavePeriodSource {

        List<Period> periods(String enterCd, long empId, LocalDate from, LocalDate to);
    }

    private final List<LeavePeriodSource> sources;

    public LeaveAttendancePeriods(List<LeavePeriodSource> sources) {
        this.sources = List.copyOf(sources);
    }

    /** 사원의 from~to(양끝 포함) 기간 목록. 조회 기간으로 잘라 시작일 순으로 돌려준다. */
    public List<Period> periods(String enterCd, long empId, LocalDate from, LocalDate to) {
        if (from == null || to == null) {
            throw AppointmentException.badRequest("조회 시작일과 종료일을 입력해 주세요");
        }
        if (to.isBefore(from)) {
            throw AppointmentException.badRequest("조회 종료일은 시작일 이후여야 해요");
        }
        return sources.stream()
                .flatMap(s -> s.periods(enterCd, empId, from, to).stream())
                .map(p -> p.clip(from, to))
                .filter(Objects::nonNull)
                .sorted(Comparator.comparing(Period::startDate).thenComparing(Period::source)
                        .thenComparingLong(Period::sourceId))
                .toList();
    }
}
