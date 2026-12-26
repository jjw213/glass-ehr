package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.attendance.AnnualLeaveLedgerMapper.LedgerRow;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * Oracle 실DB에서 V079·AnnualLeaveLedgerMapper·DB 제약을 검증한다. 실행 조건: {@code ORACLE_IT=true}.
 * 사원·날짜는 가짜 값이며 각 테스트는 롤백한다. 일수는 저장 경로 확인용(법령 정답 아님).
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class AnnualLeaveLedgerOracleTest {

    private static final RequestActor HR = new RequestActor("it-hr", RequestActor.Role.HR, "127.0.0.1", "C001");
    private static final LocalDate G = LocalDate.of(2099, 2, 1);

    @Autowired
    private AnnualLeaveLedgerMapper mapper;

    @Autowired
    private EmployeeService employees;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private AnnualLeaveCutoverService cutover;

    private long employee() {
        return employees.create("C001", new EmployeeCreateRequest("S01", "예시사원IT", "F", LocalDate.of(1880, 1, 1),
                "가상시 예시구 샘플로 0", null, "시험", null, LocalDate.of(2099, 1, 1), null, null, null, "REGULAR", 2400,
                null, null, null, null, "STAFF", null, null), HR).empId();
    }

    private static LedgerRow row(long emp, String type, long num, long den) {
        return new LedgerRow(null, emp, type, "FISCAL_YEAR", "PRORATED", G, G, num, den, LocalDate.of(2099, 1, 1),
                G.minusDays(1), G.plusYears(1).minusDays(1), "근거", "USAGE_INPUT_UNLINKED", "it-hr",
                LocalDateTime.of(2099, 2, 1, 0, 30));
    }

    @Test
    void 저장한_행을_분수_그대로_읽는다() {
        long emp = employee();
        mapper.insert("C001", row(emp, "ACCRUAL", 15, 262));
        assertThat(mapper.findEntries("C001", emp)).singleElement().satisfies(r -> {
            assertThat(r.entryId()).isNotNull();
            assertThat(r.daysNum()).isEqualTo(15);
            assertThat(r.daysDen()).isEqualTo(262);
            assertThat(r.accrualKind()).isEqualTo("PRORATED");
            assertThat(r.lastUsableDate()).isEqualTo(LocalDate.of(2100, 1, 31));
        });
        assertThat(mapper.findEntries("C002", emp)).isEmpty();
    }

    @Test
    void 반영_결과는_사원별_한_행으로_덮어쓰고_상태로_거른다() {
        long emp = employee();
        LocalDateTime at = LocalDateTime.of(2099, 2, 1, 0, 30);
        mapper.upsertSyncResult("C001", new AnnualLeaveLedgerMapper.SyncResultRow(emp, null, null, G, "UNRESOLVED",
                "보류1\n보류2", 0, null, null, "annual-leave-batch", at));
        assertThat(mapper.findSyncResult("C001", emp).unresolvedReason()).isEqualTo("보류1\n보류2");
        assertThat(mapper.findSyncResults("C001", "ISSUES", 0, 1000)).anyMatch(r -> r.empId() == emp);
        mapper.upsertSyncResult("C001", new AnnualLeaveLedgerMapper.SyncResultRow(emp, null, null, G.plusDays(1),
                "DONE", null, 1, "불일치", null, "it-hr", at.plusDays(1)));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM annual_leave_sync_result WHERE emp_id = ?",
                Integer.class, emp)).isEqualTo(1);
        assertThat(mapper.findSyncResult("C001", emp)).satisfies(r -> {
            assertThat(r.status()).isEqualTo("DONE");
            assertThat(r.unresolvedReason()).isNull();
            assertThat(r.conflictCount()).isEqualTo(1);
            assertThat(r.empNo()).isNotBlank();
            assertThat(r.updatedBy()).isEqualTo("it-hr");
        });
        assertThat(mapper.findSyncResults("C001", "CONFLICT", 0, 1000)).anyMatch(r -> r.empId() == emp);
        assertThat(mapper.findSyncResults("C001", "UNRESOLVED", 0, 1000)).noneMatch(r -> r.empId() == emp);
        assertThat(mapper.countSyncResults("C001", "ALL")).isGreaterThanOrEqualTo(1);
        assertThat(mapper.findSyncResult("C002", emp)).isNull();
    }

    @Test
    void 같은_발생은_한_번만_들어가고_사용은_여러_번_들어간다() {
        long emp = employee();
        mapper.insert("C001", row(emp, "ACCRUAL", 1, 1));
        assertThatThrownBy(() -> mapper.insert("C001", row(emp, "ACCRUAL", 1, 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
        mapper.insert("C001", row(emp, "USE", 1, 2));
        mapper.insert("C001", row(emp, "USE", 1, 2));
        assertThat(mapper.findEntries("C001", emp)).hasSize(3);
    }

    @Test
    void 분모_0과_정산의_발생_종류는_거부한다() {
        long emp = employee();
        assertThatThrownBy(() -> mapper.insert("C001", row(emp, "ACCRUAL", 1, 0)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> mapper.insert("C001", row(emp, "SETTLEMENT", 0, 1)))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 기준일에_유효한_산정_방식_설정을_읽는다() {
        assertThat(mapper.findSetting("C001", LocalDate.of(2099, 1, 1))).isNull();
        jdbc.update("INSERT INTO annual_leave_basis_setting (enter_cd, leave_basis, fiscal_year_start_mmdd, valid_from,"
                + " valid_to, created_by) VALUES ('C001', 'FISCAL_YEAR', '0401', DATE '2099-01-01', DATE '2099-07-01', 'it')");
        assertThat(mapper.findSetting("C001", LocalDate.of(2099, 6, 30)))
                .isEqualTo(new AnnualLeaveLedgerMapper.BasisSetting("FISCAL_YEAR", "0401"));
        assertThat(mapper.findSetting("C001", LocalDate.of(2099, 7, 1))).isNull();
        assertThatThrownBy(() -> jdbc.update("INSERT INTO annual_leave_basis_setting (enter_cd, leave_basis,"
                + " fiscal_year_start_mmdd, valid_from, created_by) VALUES ('C001', 'FISCAL_YEAR', '0229', DATE '2099-01-01', 'it')"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void 시작일을_정하고_도입_시점_잔여_연차를_OPENING_으로_넣고_지운다() {
        long emp = employee();   // 입사 2099-01-01
        AuthUser hr = new AuthUser("T001", "C001", "C001", "it-hr", null, Set.of("HR"),
                Set.of(Permission.LEAVE_GRANT_MANAGE), Set.of(), "127.0.0.1");
        String empNo = jdbc.queryForObject("SELECT emp_no FROM employee WHERE enter_cd = 'C001' AND emp_id = ?",
                String.class, emp);
        LocalDate cut = LocalDate.of(2099, 6, 1);

        AnnualLeaveCutoverService.CutoverView v = cutover.save(hr, new AnnualLeaveCutoverService.CutoverRequest(cut));
        assertThat(v.cutoverDate()).isEqualTo(cut);
        assertThat(v.source()).isEqualTo("SETTING");
        assertThat(cutover.resolve("C001")).isEqualTo(cut);

        List<AnnualLeaveCutoverService.OpeningResult> r = cutover.addOpenings(hr, List.of(
                new AnnualLeaveCutoverService.OpeningRequest(null, empNo, "7.5", null, "IT")));
        assertThat(r).singleElement().satisfies(x -> assertThat(x.ok()).as(x.message()).isTrue());
        assertThat(mapper.findEntries("C001", emp)).singleElement().satisfies(x -> {
            assertThat(x.accrualKind()).isEqualTo("OPENING");
            assertThat(x.grantDate()).isEqualTo(LocalDate.of(2099, 5, 31));
            assertThat(x.daysNum()).isEqualTo(15);
            assertThat(x.daysDen()).isEqualTo(2);
            assertThat(x.lastUsableDate()).isEqualTo(LocalDate.of(2100, 5, 31));
        });
        assertThat(cutover.openings(hr)).anyMatch(o -> o.empId() == emp && o.deletable() && o.days().equals("15/2"));
        // 같은 사원 두 번은 안 되고, 잔여 연차가 있으면 시작일을 바꿀 수 없다
        assertThat(cutover.addOpenings(hr, List.of(new AnnualLeaveCutoverService.OpeningRequest(emp, null, "1", null, null))))
                .singleElement().satisfies(x -> assertThat(x.message()).contains("이미 잔여 연차"));
        assertThatThrownBy(() -> cutover.save(hr, new AnnualLeaveCutoverService.CutoverRequest(cut.plusDays(1))))
                .isInstanceOf(AttendanceException.class);

        cutover.deleteOpening(hr, emp);
        assertThat(mapper.findEntries("C001", emp)).isEmpty();
        assertThat(cutover.save(hr, new AnnualLeaveCutoverService.CutoverRequest(null)).settingDate()).isNull();
    }
}
