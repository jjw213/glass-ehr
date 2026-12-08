package com.glassehr.appointment;

import com.glassehr.appointment.LeaveAttendancePeriods.LeavePeriodSource;
import com.glassehr.appointment.LeaveAttendancePeriods.Period;
import com.glassehr.appointment.LeaveAttendancePeriods.Treatment;
import com.glassehr.code.CodeGroups;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 휴직 발령의 휴직 기간(#59 {@link AppointmentService#leavePeriods})을 출근율 기간으로 공급한다(#115).
 * 휴직 유형 코드의 처리방식으로 법인별 규칙(hr_leave_attendance_rule, V078)을 찾아 출근 간주·소정근로일 제외를 정한다.
 * 근로기준법 제60조 제6항 제1호(업무상 부상·질병 휴업)·제3호(육아휴직)는 출근 간주 — 값은 규칙 테이블에 있다.
 */
@Component
class AppointmentLeavePeriodSource implements LeavePeriodSource {

    static final String SOURCE = "APPOINTMENT_LEAVE";

    /** 휴직 유형 코드 1개의 규칙. */
    record Rule(String typeName, String processType, Treatment treatment, String legalBasis) {
    }

    /** 법인의 휴직 유형 코드 → 규칙. */
    interface Rules {

        Map<String, Rule> of(String enterCd);
    }

    /** DB 에서 읽는 규칙(공통코드 처리방식 + 법인별 규칙 테이블). */
    @Component
    static class JdbcRules implements Rules {

        private final JdbcTemplate jdbc;

        JdbcRules(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Override
        public Map<String, Rule> of(String enterCd) {
            Map<String, Rule> m = new HashMap<>();
            jdbc.query("SELECT c.code, c.code_name, c.process_type, r.attendance_treatment, r.legal_basis"
                    + " FROM common_code c JOIN hr_leave_attendance_rule r"
                    + " ON r.enter_cd = c.enter_cd AND r.process_type = c.process_type"
                    + " WHERE c.enter_cd = ? AND c.group_code = ?",
                    rs -> {
                        m.put(rs.getString(1), new Rule(rs.getString(2), rs.getString(3),
                                Treatment.valueOf(rs.getString(4)), rs.getString(5)));
                    }, enterCd, CodeGroups.LEAVE_OF_ABSENCE_TYPE);
            return m;
        }
    }

    private final AppointmentService appointments;
    private final Rules rules;

    AppointmentLeavePeriodSource(AppointmentService appointments, Rules rules) {
        this.appointments = appointments;
        this.rules = rules;
    }

    @Override
    public List<Period> periods(String enterCd, long empId, LocalDate from, LocalDate to) {
        List<AppointmentDtos.LeavePeriodView> leaves = appointments.leavePeriods(enterCd, empId, from, to);
        if (leaves.isEmpty()) {
            return List.of();
        }
        Map<String, Rule> byCode = rules.of(enterCd);
        return leaves.stream().map(p -> {
            Rule r = byCode.get(p.leaveTypeCode());
            if (r == null) {
                // V078 CHECK 로 휴직 발령에는 유형이 있다. 규칙이 없으면 조용히 결근 처리하지 않고 드러낸다.
                throw new IllegalStateException("휴직 유형 규칙이 없어요: " + enterCd + "/" + p.leaveTypeCode()
                        + " (발령 " + p.leaveApptId() + ")");
            }
            return new Period(p.empId(), SOURCE, p.leaveApptId(), p.leaveTypeCode(), r.typeName(), r.processType(),
                    r.treatment(), r.legalBasis(), p.startDate(), p.endDate());
        }).toList();
    }
}
