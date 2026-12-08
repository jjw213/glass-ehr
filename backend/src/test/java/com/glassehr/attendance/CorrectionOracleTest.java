package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeService;
import com.glassehr.employee.RequestActor;
import java.time.LocalDate;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 V076·JPA 매핑·집계 매퍼의 정정 조회를 검증한다(#32). 실행 조건: {@code ORACLE_IT=true}.
 * 사원·날짜는 가짜 값이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class CorrectionOracleTest {

    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, "127.0.0.1", "C001");
    private static final LocalDate D = LocalDate.of(2099, 3, 2);

    @Autowired
    private AttendanceCorrectionRepository corrections;

    @Autowired
    private DailyWorkSummaryMapper mapper;

    @Autowired
    private EmployeeService employees;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private CorrectionApprovalHandler handler;

    private long employee() {
        return employees.create("C001", new EmployeeCreateRequest("S01", "예시사원IT", "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, LocalDate.of(1903, 1, 1), null, null, null, "REGULAR", 2400,
                null, null, null, null, "STAFF", null, null), HR).empId();
    }

    private AttendanceCorrection correction(long emp, LocalDateTime in, LocalDateTime out,
            AttendanceCorrection.Origin origin, LocalDateTime at) {
        return corrections.saveAndFlush(new AttendanceCorrection("C001", emp, in.toLocalDate(), null, null, in, out,
                "IT 사유", origin, "it-hr", at));
    }

    @Test
    void 집계는_근무일마다_가장_나중에_확정된_승인_정정만_본다() {
        long emp = employee();
        correction(emp, D.atTime(9, 0), D.atTime(18, 0), AttendanceCorrection.Origin.HR_DIRECT, D.atTime(19, 0));
        correction(emp, D.atTime(8, 30), D.atTime(17, 30), AttendanceCorrection.Origin.HR_DIRECT, D.atTime(20, 0));
        // 결재 중 요청(다음 날)은 아직 집계에 쓰지 않는다.
        AttendanceCorrection pending = correction(emp, D.plusDays(1).atTime(22, 0), D.plusDays(2).atTime(7, 0),
                AttendanceCorrection.Origin.REQUEST, D.plusDays(2).atTime(8, 0));

        assertThat(mapper.findCorrectedShifts("C001", emp, D, D.plusDays(6))).containsExactly(
                new DailyWorkSummaryMapper.CorrectedShift(D, D.atTime(8, 30), D.atTime(17, 30)));
        assertThat(mapper.findCorrectedShifts("C002", emp, D, D.plusDays(6))).isEmpty();

        // 반려는 집계에 쓰지 않고, 같은 근무일에 다시 요청할 수 있다.
        handler.onRejected("C001", pending.getCorrectionId());
        corrections.flush();
        correction(emp, D.plusDays(1).atTime(22, 0), D.plusDays(2).atTime(6, 0), AttendanceCorrection.Origin.REQUEST,
                D.plusDays(2).atTime(9, 0));
        assertThat(mapper.findCorrectedShifts("C001", emp, D.plusDays(1), D.plusDays(1))).isEmpty();
        assertThat(corrections.findByEnterCdAndEmpIdAndWorkDateBetweenOrderByWorkDateDescRequestedAtDescCorrectionIdDesc(
                "C001", emp, D, D.plusDays(1))).hasSize(4);
    }

    @Test
    void 한_근무일에_결재_중_요청은_하나만() {
        long emp = employee();
        correction(emp, D.atTime(9, 0), D.atTime(18, 0), AttendanceCorrection.Origin.REQUEST, D.atTime(19, 0));
        assertThatThrownBy(() -> correction(emp, D.atTime(9, 10), D.atTime(18, 0), AttendanceCorrection.Origin.REQUEST,
                D.atTime(19, 30))).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 사유_공백_출근이_근무일_밖_24시간_초과는_DB가_거부한다() {
        long emp = employee();
        String sql = "INSERT INTO attendance_correction (enter_cd, emp_id, work_date, in_at, out_at, reason, origin,"
                + " status, requested_by, requested_at, decided_at) VALUES ('C001', ?, ?, ?, ?, ?, 'HR_DIRECT',"
                + " 'APPROVED', 'it-hr', ?, ?)";
        LocalDateTime at = D.atTime(20, 0);
        assertThatThrownBy(() -> jdbc.update(sql, emp, D, D.atTime(9, 0), D.atTime(18, 0), " ", at, at))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(sql, emp, D, D.minusDays(1).atTime(23, 0), D.atTime(7, 0), "사유", at, at))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> jdbc.update(sql, emp, D, D.atTime(9, 0), D.plusDays(1).atTime(9, 1), "사유", at, at))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
