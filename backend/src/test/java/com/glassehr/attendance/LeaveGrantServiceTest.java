package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.attendance.AnnualLeaveFiscalYear.LeaveDays;
import com.glassehr.attendance.LeaveGrantMapper.EntryRow;
import com.glassehr.attendance.LeaveGrantMapper.RuleRow;
import com.glassehr.attendance.LeaveGrantMapper.StepRow;
import com.glassehr.attendance.LeaveGrantRules.Cycle;
import com.glassehr.attendance.LeaveGrantRules.Validity;
import com.glassehr.attendance.LeaveGrantService.GrantRequest;
import com.glassehr.attendance.LeaveGrantService.RuleRequest;
import com.glassehr.attendance.LeaveGrantService.StepView;
import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Permission;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CodeUsageRepository;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.employee.Employee;
import com.glassehr.employee.EmployeeRepository;
import com.glassehr.setting.SettingReferences;
import com.glassehr.setting.SettingUsageService;
import com.glassehr.target.TargetEvaluator;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 휴가 발생 규칙·회사 휴가 원장(#160). 원장은 메모리 가짜 mapper 로 본다. */
class LeaveGrantServiceTest {

    private static final String ENTER = "A01";
    private static final long EMP = 7L;

    private FakeMapper mapper;
    private EmployeeRepository employees;
    private CommonCodeRepository codes;
    private AnnualLeaveLedgerMapper annualLeave;
    private LeaveRequestRepository requests;
    private AnnualLeaveUsage usage;
    private LeaveGrantService service;
    private final CodeUsageRepository codeUsages = mock(CodeUsageRepository.class);
    private final AuthUser admin = new AuthUser("T001", ENTER, ENTER, "hr1", 1L, Set.of(),
            Set.of(Permission.LEAVE_GRANT_MANAGE), Set.of(), "127.0.0.1");

    @BeforeEach
    void setUp() {
        mapper = new FakeMapper();
        employees = mock(EmployeeRepository.class);
        codes = mock(CommonCodeRepository.class);
        Employee e = mock(Employee.class);
        when(e.getEmpId()).thenReturn(EMP);
        when(e.getHireDate()).thenReturn(LocalDate.of(2023, 3, 15));
        when(employees.findForUpdate(ENTER, EMP)).thenReturn(Optional.of(e));
        when(employees.findByEnterCdAndEmpId(ENTER, EMP)).thenReturn(Optional.of(e));
        when(employees.findByEnterCdAndEmpNo(ENTER, "E007")).thenReturn(Optional.of(e));
        when(employees.findByEnterCdAndEmpNo(eq(ENTER), eq("NONE"))).thenReturn(Optional.empty());
        when(codes.findByEnterCdAndGroupCodeAndCode(eq(ENTER), eq(CodeGroups.LEAVE_TYPE), anyString()))
                .thenReturn(Optional.empty());
        code("REFRESH", "COMPANY");
        code("SUMMER", "COMPANY");
        code("ANNUAL", "ANNUAL");
        annualLeave = mock(AnnualLeaveLedgerMapper.class);
        requests = mock(LeaveRequestRepository.class);
        usage = mock(AnnualLeaveUsage.class);
        service = new LeaveGrantService(mapper, annualLeave, employees, codes,
                mock(TargetEvaluator.class), requests, usage, new SettingUsageService(codeUsages),
                Clock.fixed(Instant.parse("2026-12-10T00:00:00Z"), ZoneOffset.UTC));
    }

    private void code(String c, String processType) {
        CommonCode cc = mock(CommonCode.class);
        when(cc.getCode()).thenReturn(c);
        when(cc.getCodeName()).thenReturn(c);
        when(cc.getProcessType()).thenReturn(processType);
        when(codes.findByEnterCdAndGroupCodeAndCode(ENTER, CodeGroups.LEAVE_TYPE, c)).thenReturn(Optional.of(cc));
    }

    private static RuleRequest refresh() {
        return new RuleRequest("REFRESH", "근속 3년 리프레시", Cycle.HIRE_ANNIVERSARY, null, null, Validity.MONTHS, 12,
                null, false, null, LocalDate.of(2020, 1, 1), null, true,
                List.of(new StepView(36, BigDecimal.valueOf(5))));
    }

    private static RuleRequest summer(boolean carry) {
        return new RuleRequest("SUMMER", "여름휴가", Cycle.PERIOD, "0701", "0831", Validity.PERIOD_END, null, null,
                carry, carry ? BigDecimal.ONE : null, LocalDate.of(2026, 1, 1), null, true,
                List.of(new StepView(0, BigDecimal.valueOf(3))));
    }

    private List<EntryRow> entries(String type) {
        return mapper.entries.stream().filter(r -> r.entryType.equals(type)).toList();
    }

    private static HttpStatus status(Throwable t) {
        return ((AttendanceException) t).status();
    }

    @Test
    void 근속_3년_리프레시_5일이_발생하고_같은_날_다시_돌려도_한_번만() {
        service.create(admin, refresh());
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 3, 14)).granted()).isZero();
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 3, 15)).granted()).isEqualTo(1);
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 3, 15)).granted()).isZero();

        EntryRow g = entries("GRANT").get(0);
        assertThat(g.source).isEqualTo("RULE");
        assertThat(g.leaveTypeCode).isEqualTo("REFRESH");
        assertThat(g.daysNum).isEqualTo(5);
        assertThat(g.daysDen).isEqualTo(1);
        assertThat(g.validFrom).isEqualTo(LocalDate.of(2026, 3, 15));
        assertThat(g.validTo).isEqualTo(LocalDate.of(2027, 3, 14));
    }

    @Test
    void 회계연도_발생은_각_발생연도_당시의_설정을_사용한다() {
        RuleRequest fiscal = new RuleRequest("REFRESH", "회계연도 휴가", Cycle.FISCAL_YEAR, null, null,
                Validity.YEAR_END, null, null, false, null, LocalDate.of(2025, 1, 1), null, true,
                List.of(new StepView(0, BigDecimal.ONE)));
        service.create(admin, fiscal);
        when(annualLeave.findSetting(ENTER, LocalDate.of(2025, 1, 1)))
                .thenReturn(new AnnualLeaveLedgerMapper.BasisSetting("FISCAL_YEAR", "0101"));
        when(annualLeave.findSetting(ENTER, LocalDate.of(2026, 1, 1)))
                .thenReturn(new AnnualLeaveLedgerMapper.BasisSetting("FISCAL_YEAR", "0401"));

        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 4, 1)).granted()).isEqualTo(2);
        assertThat(entries("GRANT")).extracting(r -> r.validFrom)
                .containsExactly(LocalDate.of(2025, 1, 1), LocalDate.of(2026, 4, 1));
    }

    @Test
    void 연중에_처음_적용된_회계연도_설정도_그해_발생일에_사용한다() {
        RuleRequest fiscal = new RuleRequest("REFRESH", "회계연도 휴가", Cycle.FISCAL_YEAR, null, null,
                Validity.YEAR_END, null, null, false, null, LocalDate.of(2026, 4, 1), null, true,
                List.of(new StepView(0, BigDecimal.ONE)));
        service.create(admin, fiscal);
        LocalDate effectiveFrom = LocalDate.of(2026, 4, 1);
        when(annualLeave.findFirstSetting(ENTER, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31)))
                .thenReturn(new AnnualLeaveLedgerMapper.EffectiveBasisSetting(effectiveFrom, "FISCAL_YEAR", "0401"));

        assertThat(service.sync(ENTER, EMP, effectiveFrom).granted()).isEqualTo(1);
        assertThat(entries("GRANT")).extracting(r -> r.validFrom).containsExactly(effectiveFrom);
        assertThat(service.sync(ENTER, EMP, effectiveFrom).granted()).isZero();
    }

    @Test
    void 리프레시는_유효기간_다음_날_남은_일수로_소멸한다() {
        service.create(admin, refresh());
        service.sync(ENTER, EMP, LocalDate.of(2026, 3, 15));
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2027, 3, 14)).expired()).isZero();
        LeaveGrantService.SyncResult r = service.sync(ENTER, EMP, LocalDate.of(2027, 3, 15));
        assertThat(r.expired()).isEqualTo(1);
        assertThat(r.granted()).isEqualTo(1); // 근속 4년 발생분(36개월 이상 구간 5일)
        EntryRow x = entries("EXPIRE").get(0);
        assertThat(x.entryDate).isEqualTo(LocalDate.of(2027, 3, 15));
        assertThat(x.daysNum).isEqualTo(5);
        assertThat(x.grantId).isEqualTo(entries("GRANT").get(0).entryId);
        // 다시 돌려도 소멸은 한 번만.
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2027, 3, 15)).expired()).isZero();
    }

    @Test
    void 여름휴가_3일은_7월_1일에_발생하고_9월_1일에_소멸한다() {
        service.create(admin, summer(false));
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 6, 30)).granted()).isZero();
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 7, 1)).granted()).isEqualTo(1);
        EntryRow g = entries("GRANT").get(0);
        assertThat(g.daysNum).isEqualTo(3);
        assertThat(g.validTo).isEqualTo(LocalDate.of(2026, 8, 31));

        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 8, 31)).expired()).isZero();
        LeaveGrantService.SyncResult r = service.sync(ENTER, EMP, LocalDate.of(2026, 9, 1));
        assertThat(r.expired()).isEqualTo(1);
        assertThat(r.carried()).isZero();
        assertThat(entries("EXPIRE").get(0).entryDate).isEqualTo(LocalDate.of(2026, 9, 1));
        assertThat(entries("EXPIRE").get(0).daysNum).isEqualTo(3);
        assertThat(service.ledger(admin, EMP).grants().get(0).expired()).isTrue();
        assertThat(service.ledger(admin, EMP).grants().get(0).remaining()).isEqualTo("0");
    }

    @Test
    void 이월을_허용하면_한도까지_이월분이_생긴다() {
        service.create(admin, summer(true));
        service.sync(ENTER, EMP, LocalDate.of(2026, 7, 1));
        LeaveGrantService.SyncResult r = service.sync(ENTER, EMP, LocalDate.of(2026, 9, 1));
        assertThat(r.carried()).isEqualTo(1);
        EntryRow c = entries("GRANT").stream().filter(x -> "CARRY".equals(x.source)).findFirst().orElseThrow();
        assertThat(c.daysNum).isEqualTo(1);
        assertThat(c.validFrom).isEqualTo(LocalDate.of(2026, 9, 1));
        assertThat(c.validTo).isEqualTo(LocalDate.of(2027, 8, 31));
    }

    /** 결재 중인 SUMMER 신청 하나(휴가일 days). */
    private LeaveRequest pendingSummer(long requestId, LocalDate... dates) {
        LeaveRequest r = mock(LeaveRequest.class);
        when(r.getRequestId()).thenReturn(requestId);
        when(r.getEnterCd()).thenReturn(ENTER);
        when(r.getEmpId()).thenReturn(EMP);
        when(r.getLeaveTypeCode()).thenReturn("SUMMER");
        when(usage.daysOf(ENTER, requestId)).thenReturn(java.util.Arrays.stream(dates)
                .map(d -> new AnnualLeaveAllocator.Day(d, new LeaveDays(1, 1))).toList());
        when(requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(ENTER, EMP,
                LeaveRequest.ProcessType.COMPANY, LeaveRequest.Status.IN_PROGRESS)).thenReturn(List.of(r));
        return r;
    }

    @Test
    void 유효기간_안의_날로_낸_신청은_소멸_뒤에_승인해도_원래_발생분에서_쓴다() {
        service.create(admin, summer(false));
        service.sync(ENTER, EMP, LocalDate.of(2026, 7, 1));
        LeaveRequest r = pendingSummer(1L, LocalDate.of(2026, 8, 31));

        service.sync(ENTER, EMP, LocalDate.of(2026, 9, 1));
        assertThat(entries("EXPIRE").get(0).daysNum).isEqualTo(2); // 결재 중 1일은 남겨 둔다.
        assertThat(service.ledger(admin, EMP).grants().get(0).remaining()).isEqualTo("1"); // 소멸 2일 제외

        assertThat(service.recordUse(r, java.time.LocalDateTime.of(2026, 9, 1, 10, 0)).ok()).isTrue();
        EntryRow use = entries("USE").get(0);
        assertThat(use.grantId).isEqualTo(entries("GRANT").get(0).entryId);
        assertThat(use.entryDate).isEqualTo(LocalDate.of(2026, 8, 31));

        when(requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(ENTER, EMP,
                LeaveRequest.ProcessType.COMPANY, LeaveRequest.Status.IN_PROGRESS)).thenReturn(List.of());
        service.sync(ENTER, EMP, LocalDate.of(2026, 9, 2));
        assertThat(entries("ADJUST")).isEmpty();
        assertThat(service.pools(ENTER, EMP, "SUMMER")).isEmpty();
    }

    @Test
    void 소멸_때_남겨_둔_몫이_반려로_풀리면_추가_소멸하고_이월_한도까지_이월한다() {
        service.create(admin, summer(true)); // 이월 한도 1일
        service.sync(ENTER, EMP, LocalDate.of(2026, 7, 1));
        pendingSummer(1L, LocalDate.of(2026, 8, 27), LocalDate.of(2026, 8, 28), LocalDate.of(2026, 8, 31));

        LeaveGrantService.SyncResult first = service.sync(ENTER, EMP, LocalDate.of(2026, 9, 1));
        assertThat(entries("EXPIRE").get(0).daysNum).isZero();
        assertThat(first.carried()).isZero();
        // 신청일이 유효기간 밖이면 남겨 둔 몫을 못 쓴다.
        assertThat(AnnualLeaveAllocator.allocate(service.pools(ENTER, EMP, "SUMMER"),
                List.of(new AnnualLeaveAllocator.Day(LocalDate.of(2026, 9, 2), new LeaveDays(1, 1)))).ok()).isFalse();

        when(requests.findByEnterCdAndEmpIdAndProcessTypeAndStatusOrderByRequestIdAsc(ENTER, EMP,
                LeaveRequest.ProcessType.COMPANY, LeaveRequest.Status.IN_PROGRESS)).thenReturn(List.of()); // 반려
        LeaveGrantService.SyncResult second = service.sync(ENTER, EMP, LocalDate.of(2026, 9, 3));
        assertThat(second.carried()).isEqualTo(1);
        EntryRow adj = entries("ADJUST").get(0);
        assertThat(adj.daysNum).isEqualTo(-3);
        assertThat(adj.entryDate).isEqualTo(LocalDate.of(2026, 9, 3));
        EntryRow c = entries("GRANT").stream().filter(x -> "CARRY".equals(x.source)).findFirst().orElseThrow();
        assertThat(c.daysNum).isEqualTo(1);
        assertThat(c.validFrom).isEqualTo(LocalDate.of(2026, 9, 1));
        // 다시 돌려도 그대로.
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 9, 3)).carried()).isZero();
        assertThat(entries("ADJUST")).hasSize(1);
    }

    @Test
    void 수동_부여는_원장에_MANUAL_발생으로_남고_조정은_사유와_잔여_검사() {
        LeaveGrantService.EntryView v = service.grant(admin, new GrantRequest(EMP, "REFRESH", new BigDecimal("2.5"),
                LocalDate.of(2026, 12, 10), LocalDate.of(2027, 12, 9), "포상 휴가"));
        assertThat(v.entryType()).isEqualTo("GRANT");
        assertThat(v.source()).isEqualTo("MANUAL");
        assertThat(v.days()).isEqualTo("5/2");
        assertThat(v.createdBy()).isEqualTo("hr1");
        assertThat(v.entryDate()).isEqualTo(LocalDate.of(2026, 12, 10));
        assertThat(mapper.entries).hasSize(1);

        assertThatThrownBy(() -> service.adjust(admin, v.entryId(), new LeaveGrantService.AdjustRequest(
                BigDecimal.valueOf(-3), "정정"))).satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT));
        assertThatThrownBy(() -> service.adjust(admin, v.entryId(), new LeaveGrantService.AdjustRequest(
                BigDecimal.ONE, " "))).satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.BAD_REQUEST));
        service.adjust(admin, v.entryId(), new LeaveGrantService.AdjustRequest(BigDecimal.valueOf(-1), "정정"));
        assertThat(service.ledger(admin, EMP).grants().get(0).remaining()).isEqualTo("3/2");
    }

    @Test
    void 법정_연차_종류에는_규칙도_수동_부여도_붙일_수_없다() {
        RuleRequest annual = new RuleRequest("ANNUAL", "가산", Cycle.HIRE_ANNIVERSARY, null, null, Validity.YEAR_END,
                null, null, false, null, null, null, true, List.of(new StepView(0, BigDecimal.ONE)));
        assertThatThrownBy(() -> service.create(admin, annual))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.grant(admin, new GrantRequest(EMP, "ANNUAL", BigDecimal.ONE,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), null)))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThat(mapper.rules).isEmpty();
        assertThat(mapper.entries).isEmpty();
    }

    @Test
    void 규칙_검증_기간끝_유효기간은_기간_한정만_0_5일_단위만() {
        RuleRequest bad = new RuleRequest("REFRESH", "x", Cycle.HIRE_ANNIVERSARY, null, null, Validity.PERIOD_END,
                null, null, false, null, null, null, true, List.of(new StepView(0, BigDecimal.ONE)));
        assertThatThrownBy(() -> service.create(admin, bad)).isInstanceOf(AttendanceException.class);
        RuleRequest half = new RuleRequest("REFRESH", "x", Cycle.HIRE_ANNIVERSARY, null, null, Validity.YEAR_END,
                null, null, false, null, null, null, true, List.of(new StepView(0, new BigDecimal("0.3"))));
        assertThatThrownBy(() -> service.create(admin, half)).isInstanceOf(AttendanceException.class);
    }

    @Test
    void CSV_일괄_부여는_한_행이라도_틀리면_하나도_넣지_않는다() {
        String ok = "사번,휴가코드,일수,시작일,종료일,메모\nE007,REFRESH,1,2026-12-10,2027-12-09,창립기념\n"
                + "E007,SUMMER,0.5,2026-12-10,2027-06-30,\n";
        assertThat(service.importGrants(admin, ok.getBytes(StandardCharsets.UTF_8)).granted()).isEqualTo(2);
        assertThat(entries("GRANT")).extracting(r -> r.source).containsOnly("IMPORT");

        String bad = "사번,휴가코드,일수,시작일,종료일,메모\nE007,REFRESH,1,2026-12-10,2027-12-09,\n"
                + "NONE,REFRESH,1,2026-12-10,2027-12-09,\n";
        assertThatThrownBy(() -> service.importGrants(admin, bad.getBytes(StandardCharsets.UTF_8)))
                .hasMessageContaining("3행");
        assertThat(entries("GRANT")).hasSize(2);
    }

    @Test
    void 남의_원장은_권한이_없으면_403() {
        AuthUser other = new AuthUser("T001", ENTER, ENTER, "u9", 9L, Set.of(), Set.of(), Set.of(), "127.0.0.1");
        assertThatThrownBy(() -> service.ledger(other, EMP))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.FORBIDDEN));
    }

    // ---- 설정 대상 공통 규칙(#223, docs/common-parts-design.md 7.1·7.3)

    @Test
    void 원장_행이_없는_규칙은_물리_삭제한다() {
        long id = service.create(admin, refresh()).ruleId();
        service.deleteRule(admin, id);
        assertThat(mapper.rules).isEmpty();
        assertThat(mapper.lockedRuleIds).containsExactly(id);
    }

    @Test
    void 원장이_참조하는_규칙_삭제는_409이고_건수를_알려준다() {
        long id = service.create(admin, refresh()).ruleId();
        var ref = SettingReferences.find(SettingReferences.LEAVE_GRANT_RULE, "leave_ledger").orElseThrow();
        when(codeUsages.count(ENTER, ref, Long.toString(id))).thenReturn(4L);

        assertThatThrownBy(() -> service.deleteRule(admin, id)).satisfies(t -> {
            assertThat(status(t)).isEqualTo(HttpStatus.CONFLICT);
            assertThat(t.getMessage()).isEqualTo("사용 중이라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요 (휴가 원장 4건)");
        });
        assertThat(mapper.rules).hasSize(1);
        assertThat(service.ruleUsages(admin, id).total()).isEqualTo(4);
        assertThatThrownBy(() -> service.ruleUsageRows(admin, id, "leave_ledger", 0))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void 없는_규칙_삭제와_사용처는_404() {
        assertThatThrownBy(() -> service.deleteRule(admin, 999))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.ruleUsages(admin, 999))
                .satisfies(t -> assertThat(status(t)).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 사용_안_함으로_숨긴_규칙은_새로_발생하지_않는다() {
        RuleRequest r = refresh();
        service.create(admin, new RuleRequest(r.leaveTypeCode(), r.ruleName(), r.grantCycle(), r.periodStart(),
                r.periodEnd(), r.validityType(), r.validityMonths(), r.target(), r.carryOver(),
                r.carryOverLimitDays(), r.validFrom(), r.validTo(), false, r.steps()));
        assertThat(service.sync(ENTER, EMP, LocalDate.of(2026, 3, 15)).granted()).isZero();
        assertThat(entries("GRANT")).isEmpty();
        assertThat(mapper.rulesForUpdateCalls).isEqualTo(1);
    }

    /** 메모리 원장. 법인 조건을 지킨다. */
    static final class FakeMapper implements LeaveGrantMapper {
        final List<RuleRow> rules = new ArrayList<>();
        final List<StepRow> steps = new ArrayList<>();
        final List<EntryRow> entries = new ArrayList<>();
        long seq = 100;
        final List<Long> lockedRuleIds = new ArrayList<>();
        int rulesForUpdateCalls;

        @Override
        public List<RuleRow> findRules(String enterCd) {
            return List.copyOf(rules);
        }

        @Override
        public RuleRow findRule(String enterCd, long ruleId) {
            return rules.stream().filter(r -> r.ruleId == ruleId).findFirst().orElse(null);
        }

        @Override
        public RuleRow findRuleForUpdate(String enterCd, long ruleId) {
            lockedRuleIds.add(ruleId);
            return findRule(enterCd, ruleId);
        }

        @Override
        public List<RuleRow> findRulesForUpdate(String enterCd) {
            rulesForUpdateCalls++;
            return findRules(enterCd);
        }

        @Override
        public List<StepRow> findSteps(String enterCd) {
            return steps.stream().sorted(Comparator.comparingLong((StepRow s) -> s.ruleId)
                    .thenComparingInt(s -> s.minServiceMonths)).toList();
        }

        @Override
        public int insertRule(String enterCd, RuleRow row) {
            row.ruleId = ++seq;
            rules.add(row);
            return 1;
        }

        @Override
        public int updateRule(String enterCd, RuleRow row) {
            rules.removeIf(r -> r.ruleId.equals(row.ruleId));
            rules.add(row);
            return 1;
        }

        @Override
        public int deleteRule(String enterCd, long ruleId) {
            steps.removeIf(s -> s.ruleId == ruleId);
            return rules.removeIf(r -> r.ruleId == ruleId) ? 1 : 0;
        }

        @Override
        public int deleteSteps(String enterCd, long ruleId) {
            steps.removeIf(s -> s.ruleId == ruleId);
            return 1;
        }

        @Override
        public int insertStep(String enterCd, long ruleId, StepRow step) {
            steps.add(step);
            return 1;
        }

        @Override
        public boolean isManaged(String enterCd, String leaveTypeCode) {
            return rules.stream().anyMatch(r -> r.leaveTypeCode.equals(leaveTypeCode))
                    || entries.stream().anyMatch(r -> r.leaveTypeCode.equals(leaveTypeCode));
        }

        @Override
        public List<EntryRow> findEntries(String enterCd, long empId, String leaveTypeCode) {
            return entries.stream().filter(r -> r.empId == empId)
                    .filter(r -> leaveTypeCode == null || leaveTypeCode.equals(r.leaveTypeCode))
                    .sorted(Comparator.comparing((EntryRow r) -> r.entryDate).thenComparingLong(r -> r.entryId))
                    .toList();
        }

        @Override
        public List<EntryRow> findEntriesByEmpIds(String enterCd, Set<Long> empIds, String leaveTypeCode) {
            return entries.stream().filter(r -> empIds.contains(r.empId))
                    .filter(r -> leaveTypeCode == null || leaveTypeCode.equals(r.leaveTypeCode))
                    .sorted(Comparator.comparingLong((EntryRow r) -> r.empId).thenComparing(r -> r.entryDate)
                            .thenComparingLong(r -> r.entryId))
                    .toList();
        }

        @Override
        public EntryRow findEntry(String enterCd, long entryId) {
            return entries.stream().filter(r -> r.entryId == entryId).findFirst().orElse(null);
        }

        @Override
        public int insertEntry(String enterCd, EntryRow row) {
            row.entryId = ++seq;
            entries.add(row);
            return 1;
        }
    }
}
