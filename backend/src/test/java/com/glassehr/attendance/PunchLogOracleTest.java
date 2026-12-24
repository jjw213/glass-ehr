package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.attendance.PunchLogMapper.PunchLogRow;
import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeService;
import com.glassehr.employee.RequestActor;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 타각 기록 조회 SQL(#394)의 필터·정정 표시·법인 격리를 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 사원·기록은 가짜 값(2099년)이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class PunchLogOracleTest {

    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, "127.0.0.1", "C001");
    private static final LocalDate D = LocalDate.of(2099, 3, 2);

    @Autowired
    private EmployeeService employees;

    @Autowired
    private AttendancePunchRepository punches;

    @Autowired
    private PunchLogMapper mapper;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private jakarta.persistence.EntityManager em;
    private long employee(String name) {
        return employees.create("C001", new EmployeeCreateRequest("S01", name, "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, LocalDate.of(1903, 1, 1), null, null, null, "REGULAR", 2400,
                null, null, null, null, "STAFF", null, null), HR).empId();
    }

    private void punch(long emp, AttendancePunch.Type type, LocalDateTime at, AttendancePunch.Check check,
            AttendancePunch.Source source, AttendancePunch.GeoStatus geo, Integer dist, Integer acc, boolean mocked) {
        if (geo == null) {
            punches.save(new AttendancePunch("C001", emp, type, at, null, check, source, "it-emp"));
        } else {
            punches.save(new AttendancePunch("C001", emp, type, at, null, check, source, "it-emp",
                    new AttendancePunch.Geo("S01", geo, dist, acc, at, mocked)));
        }
    }

    @Test
    void 섞인_기록을_조건대로_찾고_정정_반영을_표시하며_다른_법인은_보이지_않는다() {
        long a = employee("예시타각가");
        long b = employee("예시타각나");
        punch(a, AttendancePunch.Type.IN, D.atTime(8, 50), null, AttendancePunch.Source.WEB, null, null, null, false);
        punch(a, AttendancePunch.Type.IN, D.atTime(9, 5), AttendancePunch.Check.DUPLICATE_IN,
                AttendancePunch.Source.MOBILE_WEB, AttendancePunch.GeoStatus.UNCERTAIN, 120, 300, false);
        punch(a, AttendancePunch.Type.OUT, D.atTime(18, 0), null, AttendancePunch.Source.MOBILE_WEB,
                AttendancePunch.GeoStatus.OUTSIDE, 850, 20, true);
        punch(b, AttendancePunch.Type.IN, D.atTime(9, 0), null, AttendancePunch.Source.MOBILE_WEB,
                AttendancePunch.GeoStatus.INSIDE, 15, 10, false);
        punch(b, AttendancePunch.Type.IN, D.plusDays(1).atTime(9, 0), null, AttendancePunch.Source.WEB, null, null,
                null, false);
        em.flush();
        jdbc.update("""
                INSERT INTO attendance_correction (enter_cd, emp_id, work_date, in_at, out_at, reason, origin, status,
                    requested_by, requested_at, decided_at)
                VALUES ('C001', ?, ?, ?, ?, '가짜 정정', 'HR_DIRECT', 'APPROVED', 'it-hr', SYSTIMESTAMP, SYSTIMESTAMP)""",
                a, java.sql.Date.valueOf(D), java.sql.Timestamp.valueOf(D.atTime(9, 0)),
                java.sql.Timestamp.valueOf(D.atTime(18, 0)));
        Set<Long> both = Set.of(a, b);

        // 하루 여러 번·웹/휴대폰 섞임: 그날 4건, 최근 시각 순
        List<PunchLogRow> day = mine(mapper.search("C001", null, null, null, null, D, D, null, null, null, 0, 50),
                both);
        assertThat(day).extracting(PunchLogRow::punchedAt).containsExactly(D.atTime(18, 0), D.atTime(9, 5),
                D.atTime(9, 0), D.atTime(8, 50));
        PunchLogRow out = day.get(0);
        assertThat(out.geoStatus()).isEqualTo("OUTSIDE");
        assertThat(out.distanceM()).isEqualTo(850);
        assertThat(out.accuracyM()).isEqualTo(20);
        assertThat(out.mockedYn()).isEqualTo("Y");
        assertThat(out.correctedYn()).isEqualTo("Y");
        assertThat(day.get(2).correctedYn()).isEqualTo("N");

        // 반경 밖·정확도 미달만
        assertThat(mine(mapper.search("C001", null, null, null, null, D, D.plusDays(1), null,
                List.of("OUTSIDE", "UNCERTAIN"), null, null, null), both)).hasSize(2);
        // 출처: 웹
        assertThat(mine(mapper.search("C001", null, null, null, null, D, D.plusDays(1), List.of("WEB"), null, null,
                null, null), both)).hasSize(2);
        // 점검 있는 것
        assertThat(mine(mapper.search("C001", null, null, null, null, D, D.plusDays(1), null, null, "ANY", null,
                null), both)).extracting(PunchLogRow::check).containsExactly("DUPLICATE_IN");
        // 본인만 범위
        assertThat(mapper.search("C001", null, null, b, null, D, D.plusDays(1), null, null, null, null, null))
                .extracting(PunchLogRow::empId).containsOnly(b).hasSize(2);
        assertThat(mapper.count("C001", null, null, b, null, D, D.plusDays(1), null, null, null)).isEqualTo(2);
        // 부서 범위: 사원의 현재 부서로 거르고 본인(or) 포함
        Long deptA = jdbc.queryForObject("SELECT current_dept_id FROM employee WHERE enter_cd = 'C001' AND emp_id = ?",
                Long.class, a);
        if (deptA != null) {
            assertThat(mine(mapper.search("C001", Set.of(deptA), null, null, a, D, D, null, null, null, null, null),
                    both)).hasSize(3);
        }
        assertThat(mapper.search("C001", Set.of(-1L), b, null, null, D, D.plusDays(1), null, null, null, null, null))
                .extracting(PunchLogRow::empId).containsOnly(b);
        // 쪽 나눔
        assertThat(mapper.search("C001", null, null, a, null, D, D, null, null, null, 2, 2)).hasSize(1);

        // 다른 법인 세션에서는 같은 사원·기간이어도 보이지 않는다(격리)
        assertThat(mapper.search("C002", null, null, null, a, D, D.plusDays(1), null, null, null, null, null))
                .isEmpty();
        assertThat(mapper.count("C002", null, null, a, null, D, D.plusDays(1), null, null, null)).isZero();
    }

    @Test
    void 자정을_넘긴_퇴근은_출근한_근무일의_정정으로_표시한다() {
        long a = employee("예시야간가");
        long b = employee("예시야간나");
        long c = employee("예시야간다");
        for (long e : List.of(a, b)) {
            punch(e, AttendancePunch.Type.IN, D.atTime(22, 0), null, AttendancePunch.Source.WEB, null, null, null,
                    false);
            punch(e, AttendancePunch.Type.OUT, D.plusDays(1).atTime(6, 0), null, AttendancePunch.Source.WEB, null,
                    null, null, false);
        }
        // 원시 출근 없이 정정만 있는 날의 자정 넘긴 퇴근
        punch(c, AttendancePunch.Type.OUT, D.plusDays(1).atTime(6, 0), null, AttendancePunch.Source.WEB, null, null,
                null, false);
        em.flush();
        correction(a, D, D.atTime(21, 0), D.plusDays(1).atTime(6, 0)); // 출근한 근무일(D)의 정정
        correction(b, D.plusDays(1), D.plusDays(1).atTime(22, 0), D.plusDays(2).atTime(6, 0)); // 다음 날 정정만
        correction(c, D, D.atTime(22, 0), D.plusDays(1).atTime(6, 0));

        List<PunchLogRow> rows = mapper.search("C001", null, null, null, null, D, D.plusDays(1), null, null, null,
                null, null);
        // 최근 시각 순: 퇴근(다음 날 06:00), 출근(D 22:00)
        assertThat(mine(rows, Set.of(a))).extracting(PunchLogRow::correctedYn).containsExactly("Y", "Y");
        assertThat(mine(rows, Set.of(b))).extracting(PunchLogRow::correctedYn).containsExactly("N", "N");
        assertThat(mine(rows, Set.of(c))).extracting(PunchLogRow::correctedYn).containsExactly("Y");
    }

    @Test
    void 좌표_원문을_한_건씩_읽고_지워졌으면_null_다른_법인은_찾지_않는다() {
        long a = employee("예시좌표가");
        punch(a, AttendancePunch.Type.IN, D.atTime(9, 0), null, AttendancePunch.Source.MOBILE_WEB,
                AttendancePunch.GeoStatus.OUTSIDE, 850, 20, false);
        punch(a, AttendancePunch.Type.OUT, D.atTime(18, 0), null, AttendancePunch.Source.MOBILE_WEB,
                AttendancePunch.GeoStatus.INSIDE, 15, 10, false);
        em.flush();
        List<PunchLogRow> rows = mapper.search("C001", null, null, a, null, D, D, null, null, null, null, null);
        long out = rows.get(0).punchId();
        long in = rows.get(1).punchId();
        // 가짜 좌표(바다 한가운데). 출근 좌표만 남아 있고 퇴근 좌표는 보관 기간이 지나 지워진 상태
        jdbc.update("INSERT INTO attendance_punch_location (enter_cd, punch_id, latitude, longitude, purge_after)"
                + " VALUES ('C001', ?, 1.234567, 2.345678, DATE '2099-04-01')", in);

        PunchLogMapper.PunchLocationRow kept = mapper.findLocation("C001", in);
        assertThat(kept.empId()).isEqualTo(a);
        assertThat(kept.latitude()).isEqualByComparingTo("1.234567");
        assertThat(kept.longitude()).isEqualByComparingTo("2.345678");
        assertThat(kept.accuracyM()).isEqualTo(20);
        assertThat(kept.distanceM()).isEqualTo(850);
        assertThat(kept.measuredAt()).isEqualTo(D.atTime(9, 0));
        PunchLogMapper.PunchLocationRow purged = mapper.findLocation("C001", out);
        assertThat(purged.latitude()).isNull();
        assertThat(purged.accuracyM()).isEqualTo(10);
        // 다른 법인 세션에서는 같은 타각 id 로도 찾지 않는다(격리)
        assertThat(mapper.findLocation("C002", in)).isNull();

        // 조회 기록 칸(V123): 사유·타각 id 와 항목 PUNCH_LOCATION 을 저장할 수 있다
        // (엔티티 매핑은 ddl-auto: validate 가 확인한다. 기록기는 REQUIRES_NEW 라 롤백되지 않아 여기선 SQL 로 넣는다)
        jdbc.update("""
                INSERT INTO privacy_access_log (enter_cd, accessor_enter_cd, accessor_id, target_emp_id, item_code,
                    action_code, result, client_ip, request_path, accessed_at, reason, target_punch_id)
                VALUES ('C001', 'C001', 'it-hr', ?, 'PUNCH_LOCATION', 'VIEW', 'SUCCESS', '127.0.0.1', '/it', SYSTIMESTAMP,
                    '반경 밖 이의 확인', ?)""", a, in);
        assertThat(jdbc.queryForObject("SELECT reason FROM privacy_access_log WHERE target_punch_id = ?",
                String.class, in)).isEqualTo("반경 밖 이의 확인");
    }

    private void correction(long emp, LocalDate workDate, LocalDateTime in, LocalDateTime out) {
        jdbc.update("""
                INSERT INTO attendance_correction (enter_cd, emp_id, work_date, in_at, out_at, reason, origin, status,
                    requested_by, requested_at, decided_at)
                VALUES ('C001', ?, ?, ?, ?, '가짜 정정', 'HR_DIRECT', 'APPROVED', 'it-hr', SYSTIMESTAMP, SYSTIMESTAMP)""",
                emp, java.sql.Date.valueOf(workDate), java.sql.Timestamp.valueOf(in), java.sql.Timestamp.valueOf(out));
    }

    private static List<PunchLogRow> mine(List<PunchLogRow> rows, Set<Long> emps) {
        return rows.stream().filter(r -> emps.contains(r.empId())).toList();
    }
}
