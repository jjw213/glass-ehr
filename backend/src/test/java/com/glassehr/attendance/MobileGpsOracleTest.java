package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.employee.EmployeeDtos.EmployeeCreateRequest;
import com.glassehr.employee.EmployeeService;
import com.glassehr.employee.RequestActor;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 V095(#73)·JPA 매핑·좌표 분리 보관과 파기를 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 사원·좌표는 가짜 값이며 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class MobileGpsOracleTest {

    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, "127.0.0.1", "C001");

    @Autowired
    private EmployeeService employees;

    @Autowired
    private AttendancePunchRepository punches;

    @Autowired
    private MobileGpsStore store;

    @Autowired
    private LocationPurgeBatch batch;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private EntityManager em;

    private long employee() {
        return employees.create("C001", new EmployeeCreateRequest("S01", "예시사원GPS", "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, LocalDate.of(1903, 1, 1), null, null, null, "REGULAR", 2400,
                null, null, null, null, "STAFF", null, null), HR).empId();
    }

    @Test
    void 판정은_기록에_좌표는_별도_테이블에_두고_기한이_지나면_지운다() {
        long emp = employee();
        LocalDateTime now = LocalDateTime.now(ZoneId.of("Asia/Seoul")).truncatedTo(ChronoUnit.MICROS);
        AttendancePunch saved = punches.save(new AttendancePunch("C001", emp, AttendancePunch.Type.IN, now, null, null,
                AttendancePunch.Source.MOBILE_WEB, "it-emp", new AttendancePunch.Geo("S01",
                        AttendancePunch.GeoStatus.INSIDE, 12, 30, now, false)));
        em.flush();
        em.clear();
        AttendancePunch read = em.find(AttendancePunch.class, saved.getPunchId());
        assertThat(read.getGeoStatus()).isEqualTo(AttendancePunch.GeoStatus.INSIDE);
        assertThat(read.getDistanceM()).isEqualTo(12);
        assertThat(read.isMocked()).isFalse();

        LocalDate today = now.toLocalDate();
        store.insertLocation("C001", saved.getPunchId(), 37.123456, 127.654321, today.plusDays(30));
        assertThat(jdbc.queryForObject("SELECT latitude FROM attendance_punch_location WHERE punch_id = ?",
                Double.class, saved.getPunchId())).isEqualTo(37.123456);
        // 기한 전날까지는 남고, 기한 당일에 지운다
        batch.purge(today.plusDays(29));
        assertThat(count(saved.getPunchId())).isEqualTo(1);
        batch.purge(today.plusDays(30));
        assertThat(count(saved.getPunchId())).isZero();
        // 기록 경로·판정 값은 DB 제약으로도 막는다
        assertThatThrownBy(() -> jdbc.update("UPDATE attendance_punch SET geo_status = 'NEAR' WHERE punch_id = ?",
                saved.getPunchId())).isInstanceOf(DataIntegrityViolationException.class);
    }

    private int count(long punchId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM attendance_punch_location WHERE punch_id = ?", Integer.class,
                punchId);
    }

    @Test
    void 사업장_기준점은_유효기간으로_고르고_새_기준점이_이전_것을_닫는다() {
        LocalDate d = LocalDate.of(2098, 1, 1);
        store.insertGeofence("C001", "S01", 37.5, 127.0, 200, d, "it", LocalDateTime.now());
        store.insertGeofence("C001", "S01", 37.6, 127.1, 300, d.plusDays(10), "it", LocalDateTime.now());
        assertThat(store.geofenceOn("C001", "S01", d.plusDays(9)).orElseThrow().radiusM()).isEqualTo(200);
        assertThat(store.geofenceOn("C001", "S01", d.plusDays(10)).orElseThrow().radiusM()).isEqualTo(300);
        assertThat(store.geofenceOn("C001", "S01", d.minusDays(1))).isEmpty();
        assertThat(store.geofenceOn("C002", "S01", d.plusDays(10))).isEmpty();
        assertThat(store.lastGeofenceFrom("C001", "S01")).contains(d.plusDays(10));
        assertThat(store.updateGeofence("C001", "S01", d.plusDays(10), 37.6, 127.1, 250, "it", LocalDateTime.now()))
                .isEqualTo(1);
        assertThat(store.geofenceOn("C001", "S01", d.plusDays(10)).orElseThrow().radiusM()).isEqualTo(250);
    }

    @Test
    void 동의_이력과_보관_설정() {
        long emp = employee();
        store.insertConsent("C001", emp, "v1", "AGREE", LocalDateTime.of(2099, 1, 1, 9, 0), "127.0.0.1");
        store.insertConsent("C001", emp, "v1", "WITHDRAW", LocalDateTime.of(2099, 1, 2, 9, 0), "127.0.0.1");
        assertThat(store.latestConsent("C001", emp).orElseThrow().action()).isEqualTo("WITHDRAW");
        assertThat(store.consentHistory("C001", emp)).hasSize(2);
        assertThat(store.latestConsent("C002", emp)).isEmpty();
        // 재직 중인 사원의 동의 이력은 지우지 않는다
        store.purgeConsents(LocalDate.of(2099, 1, 3), MobileGpsService.DEFAULT_CONSENT_RETENTION_YEARS);
        assertThat(store.consentHistory("C001", emp)).hasSize(2);

        store.saveRetention("C001", 7, 2, "it", LocalDateTime.now());
        store.saveRetention("C001", 14, 2, "it", LocalDateTime.now());
        assertThat(store.retention("C001").coordRetentionDays()).isEqualTo(14);
        assertThat(store.retention("C001").saved()).isTrue();
    }
}
