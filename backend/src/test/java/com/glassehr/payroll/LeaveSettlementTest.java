package com.glassehr.payroll;

import static com.glassehr.payroll.SocialInsuranceFixtureTest.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.glassehr.payroll.LeaveSettlement.Leave;
import com.glassehr.payroll.LeaveSettlement.Prior;
import com.glassehr.payroll.PayCalcStore.InsuranceRow;
import com.glassehr.payroll.PayEmpInfoStore.Insurance;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LeaveSettlementTest {
    @Test
    void 휴직_경계와_복직_정산_회차를_귀속월_순서대로_검증한다() throws Exception {
        var seeded = seedRates();
        seeded.addAll(seedRates("backend/src/main/resources/db/oracle/seed/legal_rate_social_insurance_employment.sql"));
        seeded.addAll(seedRates("backend/src/main/resources/db/oracle/seed/legal_rate_insurance_leave_settlement.sql"));
        // #521 검증일의 구판만 종전 비율로 검증한다. #534 승인본은 개정 시드를 모두 사용한다.
        var legacy = seeded.stream().filter(r -> !r.key().equals("LONG_TERM_CARE_RATIO_SCALE")).toList();
        var last = new HashMap<String, List<Prior>>();
        var lines = Files.readAllLines(repoFile("tests/legal-fixtures/payroll/insurance_leave_settlement.csv"));
        for (String line : lines.subList(1, lines.size())) {
            String[] f = line.replace("\"", "").split(",", 18);
            String id = f[0];
            var rates = id.equals("CARE") && line.endsWith("\"2026-12-29\"") ? legacy : seeded;
            String code = switch (f[7]) {
                case "건강보험" -> "HEALTH";
                case "장기요양보험" -> "LONG_TERM_CARE";
                case "국민연금" -> "NATIONAL_PENSION";
                default -> "EMPLOYMENT";
            };
            YearMonth month = YearMonth.parse(f[6]);
            LocalDate start = LocalDate.parse(f[2]), end = LocalDate.parse(f[3]);
            long base = Long.parseLong(f[8]), pay = Long.parseLong(f[9]);
            long included = f[16].isEmpty() ? 0 : Long.parseLong(f[16]);
            LocalDate request = switch (id) {
                case "OLD" -> LocalDate.parse("2026-09-27");
                case "NEW" -> LocalDate.parse("2026-09-28");
                case "REMAINDER", "SPLIT_EXIT", "BELOW" -> LocalDate.parse("2026-10-01");
                default -> null;
            };
            var leave = new Leave(1, 2, code.equals("LONG_TERM_CARE") ? "HEALTH" : code, start, end,
                    f[1].equals("육아휴직"), request);
            LocalDate hire = start.minusYears(1);
            List<Insurance> history = new ArrayList<>();
            history.add(new Insurance(1, 1, "HEALTH", "ACQUIRED", base, hire, hire, null, null));
            if (id.equals("OLD") || id.equals("NEW")) {
                history.add(new Insurance(2, 1, "HEALTH", "ACQUIRED", 3_000_000L, end.plusDays(1), end.plusDays(1), null, null));
            }
            var target = new PayRunStore.Target(1, hire, f[5].isEmpty() ? null : LocalDate.parse(f[5]), false, false, true);
            String key = id + code;
            var prior = new ArrayList<>(last.getOrDefault(key, List.of()));
            // 장기요양 회차는 같은 휴직의 건강보험 분납 신청을 따른다. 복직 직전 두 잔액을 함께 전달한다.
            if (code.equals("LONG_TERM_CARE") && month.equals(YearMonth.from(end.plusDays(1)))) {
                prior.addAll(last.getOrDefault(id + "HEALTH_BEFORE_RETURN", List.of()));
            }
            if (code.equals("HEALTH") && month.equals(YearMonth.from(end.plusDays(1)))) {
                last.put(id + "HEALTH_BEFORE_RETURN", prior);
            }
            // NPS_* 중 승인된 납부예외만 입력한다. 고용보험 fixture는 월별 부과액이며 급여 공제액이 아니다.
            if (code.equals("EMPLOYMENT")) {
                assertThat(leave.covers(month)).isTrue();
                history.add(new Insurance(2, 1, code, "ACQUIRED", base, hire, hire, null, null));
                var calculated = PayCalcService.insurances(target, month, history, null, Map.of(),
                        lookup(rates, month.atEndOfMonth()), null, pay, k -> k, new ArrayList<>(), true);
                long withholding = Long.parseLong(f[17].split("급여원천공제액=")[1].split(",")[0]);
                var billed = Map.of(code, new long[]{Long.parseLong(f[10]), Long.parseLong(f[11])});
                for (var source : List.of(billed, Map.<String, long[]>of())) {
                    var actual = LeaveSettlement.calculate(target, month, pay, List.of(leave), prior, history,
                            calculated, source, 1, (k, d) -> lookup(rates, d).apply(k), new ArrayList<>());
                    var employment = actual.rows().stream().filter(r -> code.equals(r.insurance())).findFirst().orElseThrow();
                    assertThat(actual.appliedNotices()).as(id).doesNotContain(code);
                    assertThat(employment.employeeAmount()).as(id).isEqualTo(withholding);
                    assertThat(employment.employerAmount()).as(id).isEqualTo(Long.parseLong(f[11]));
                    assertThat(actual.movements()).isEmpty();
                }
                continue;
            }
            boolean approved = !id.equals("NPS_2000000") && !id.equals("NPS_2000001");
            long regular = 0, employer = 0;
            if (!id.equals("LEAP")) {
                var premium = SocialInsuranceCalculator.calculate(SocialInsuranceCalculator.Kind.valueOf(code), month,
                        new SocialInsuranceCalculator.Person(base, hire, null, null, null, null),
                        lookup(rates, month.atEndOfMonth()), null);
                regular = premium.employee();
                employer = premium.employer();
            }
            var row = new InsuranceRow(1, code, base, regular, 0, regular, employer, false, "정기");
            Map<String, long[]> notice = included == 0 ? Map.of() : Map.of(code, new long[]{regular + included, regular, included});
            long requested = request == null ? 1 : id.equals("REMAINDER") ? 3 : 12;
            var warnings = new ArrayList<PayCalcEngine.Warning>();
            var result = LeaveSettlement.calculate(target, month, pay, approved ? List.of(leave) : List.of(),
                    prior, history, List.of(row), notice, requested,
                    (k, d) -> lookup(rates, d).apply(k), warnings);
            if (included > 0) {
                var withLedger = new InsuranceRow(1, code, base, regular, included, regular + included, regular, false, "기존 원장");
                for (var source : List.of(notice, Map.<String, long[]>of())) {
                    var repeated = LeaveSettlement.calculate(target, month, pay, List.of(leave), prior, history,
                            List.of(withLedger), source, requested, (k, d) -> lookup(rates, d).apply(k), new ArrayList<>());
                    assertThat(repeated.rows().stream().filter(r -> code.equals(r.insurance())).findFirst().orElseThrow().employeeAmount()).isEqualTo(regular + included);
                    assertThat(repeated.movements().stream().filter(m -> code.equals(m.insurance()) && m.payer().equals("EMPLOYEE"))
                            .mapToLong(m -> m.input() + m.notice()).sum()).isEqualTo(included);
                }
            }
            var movements = result.movements().stream().filter(m -> m.insurance().equals(code)).toList();
            var workers = movements.stream().filter(m -> m.payer().equals("EMPLOYEE")).toList();
            var actual = result.rows().stream().filter(r -> r.insurance().equals(code)).findFirst().orElseThrow();
            String label = key + month;
            assertThat(workers.stream().mapToLong(LeaveSettlement.Movement::principal).sum()).as(label).isEqualTo(Long.parseLong(f[13]));
            // #529의 빈칸은 미확인이다. 퇴직월에도 확인된 양측 발생액은 검증한다.
            if (!f[14].isEmpty()) {
                assertThat(workers.stream().mapToLong(LeaveSettlement.Movement::applied).sum()).as(label).isEqualTo(Long.parseLong(f[14]));
                assertThat(workers.stream().mapToLong(LeaveSettlement.Movement::balance).sum()).as(label).isEqualTo(Long.parseLong(f[15]));
                assertThat(actual.employeeAmount()).as(label).isEqualTo(Long.parseLong(f[10]) - Long.parseLong(f[13]) + Long.parseLong(f[14]));
                if (id.equals("REMAINDER") || id.equals("CARE")) {
                    var company = movements.stream().filter(m -> m.payer().equals("EMPLOYER")).findFirst().orElseThrow();
                    if (id.equals("CARE")) assertThat(actual.employerAmount()).as(label)
                            .isEqualTo(Long.parseLong(f[11]) - Long.parseLong(f[13]) + Long.parseLong(f[14]));
                    assertThat(company.applied()).as(label).isEqualTo(Long.parseLong(f[14]));
                    assertThat(company.balance()).as(label).isEqualTo(Long.parseLong(f[15]));
                }
            } else {
                // #539 미확인 칸은 법정 잔액으로 단정하지 않고 양측 원장의 보존 관계를 검산한다.
                assertThat(f[15]).as(label).isEmpty();
                assertThat(f[16]).as(label).isEmpty();
                assertThat(movements).extracting(LeaveSettlement.Movement::payer)
                        .containsExactlyInAnyOrder("EMPLOYEE", "EMPLOYER");
                for (var movement : movements) {
                    long opening = prior.stream().filter(p -> code.equals(p.insurance()) && p.payer().equals(movement.payer()))
                            .mapToLong(Prior::balance).sum();
                    assertThat(movement.applied() + movement.balance()).as(label).isEqualTo(opening + movement.principal());
                    assertThat(movement.number()).as(label).isEqualTo(prior.stream()
                            .filter(p -> code.equals(p.insurance()) && p.payer().equals(movement.payer()))
                            .mapToInt(Prior::number).findFirst().orElse(0));
                }
                if (id.equals("EXIT")) assertThat(actual.employeeAmount()).as(label).isEqualTo(pay);
                String check = month.equals(YearMonth.from(target.retireDate())) ? "LEAVE_BALANCE" : "LEAVE_SPLIT_CHECK";
                var messages = warnings.stream().filter(w -> check.equals(w.code()))
                        .map(PayCalcEngine.Warning::message).filter(m -> m.startsWith(SocialInsuranceCalculator.Kind.valueOf(code).label())).toList();
                assertThat(messages).as(label).anyMatch(m -> m.contains("근로자")).anyMatch(m -> m.contains("사업주"));
            }
            if (f[14].isEmpty() && Long.parseLong(f[13]) == 0) {
                assertThat(actual.premium()).as(label).isEqualTo(Long.parseLong(f[10]));
                assertThat(employer).as(label).isEqualTo(Long.parseLong(f[11]));
            }
            if (Long.parseLong(f[13]) > 0) {
                assertThat(movements.stream().filter(m -> m.payer().equals("EMPLOYER")).mapToLong(LeaveSettlement.Movement::principal).sum())
                        .as(label).isEqualTo(Long.parseLong(f[11]));
            }
            last.put(key, movements.stream().filter(m -> m.balance() > 0)
                    .map(m -> new Prior(1, 2, code, m.payer(), m.balance(), m.number(), m.count(), m.scheduled())).toList());
        }
    }

    @Test
    void 과세급여가_있는_복직자의_분납_예정액을_넘는_고지분도_잔액까지_대사한다() {
        var month = YearMonth.of(2026, 11);
        var target = new PayRunStore.Target(1, month.minusYears(1).atDay(1), null, false, false, true);
        var leave = new Leave(1, 2, "HEALTH", month.minusMonths(3).atDay(1), month.minusMonths(2).atEndOfMonth(), false, null);
        var prior = new Prior(1, 2, "HEALTH", "EMPLOYEE", 200, 1, 3, 100);
        long billed = 150;
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var result = LeaveSettlement.calculate(target, month, 1000, List.of(leave), List.of(prior), List.of(),
                List.of(), Map.of("HEALTH", new long[]{billed, 0, billed}), 3, (k, d) -> java.util.Optional.empty(), warnings);
        var movement = result.movements().getFirst();
        assertThat(result.rows().getFirst().employeeAmount()).isEqualTo(billed);
        assertThat(movement.applied()).isEqualTo(billed);
        assertThat(movement.notice()).isEqualTo(billed);
        assertThat(movement.balance()).isEqualTo(prior.balance() - billed);
        assertThat(movement.number()).isEqualTo(2);
        assertThat(warnings).extracting(PayCalcEngine.Warning::code).doesNotContain("LEAVE_NOTICE_DIFF");

        var carry = new Prior(1, 2, "HEALTH", "EMPLOYEE", movement.balance(), movement.number(), movement.count(), movement.scheduled());
        var next = LeaveSettlement.calculate(target, month.plusMonths(1), 1000, List.of(leave), List.of(carry),
                List.of(), List.of(), Map.of(), 3, (k, d) -> java.util.Optional.empty(), new ArrayList<>());
        assertThat(next.rows().getFirst().employeeAmount()).isEqualTo(prior.balance() - billed);
        assertThat(next.movements().getFirst().balance()).isZero();
    }

    @Test
    void 복직후_과세급여가_없는_달의_고지_정산분은_다음달에_다시_공제하지_않는다() {
        var month = YearMonth.of(2026, 11);
        var target = new PayRunStore.Target(1, month.minusYears(1).atDay(1), null, false, false, true);
        var leave = new Leave(1, 2, "HEALTH", month.minusMonths(2).atDay(1), month.minusMonths(1).atEndOfMonth(), false, null);
        var prior = new Prior(1, 2, "HEALTH", "EMPLOYEE", 100, 0, 0, 0);
        long billed = 50;
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var result = LeaveSettlement.calculate(target, month, 0, List.of(leave), List.of(prior), List.of(),
                List.of(), Map.of("HEALTH", new long[]{billed, 0, billed}), 1, (k, d) -> java.util.Optional.empty(), warnings);
        assertThat(result.rows().getFirst().employeeAmount()).isEqualTo(billed);
        var movement = result.movements().getFirst();
        assertThat(movement.applied()).isEqualTo(billed);
        assertThat(movement.notice()).isEqualTo(billed);
        assertThat(movement.balance()).isEqualTo(prior.balance() - billed);
        assertThat(warnings).extracting(PayCalcEngine.Warning::code).doesNotContain("LEAVE_NOTICE_DIFF");

        var carry = new Prior(1, 2, "HEALTH", "EMPLOYEE", movement.balance(), movement.number(), movement.count(), movement.scheduled());
        var next = LeaveSettlement.calculate(target, month.plusMonths(1), 1000, List.of(leave), List.of(carry),
                List.of(), List.of(), Map.of(), 1, (k, d) -> java.util.Optional.empty(), new ArrayList<>());
        assertThat(next.rows().getFirst().employeeAmount()).isEqualTo(prior.balance() - billed);
        assertThat(next.movements().getFirst().balance()).isZero();
    }

    @Test
    void 퇴직시_명시된_휴직_고지분만_한번_대사하고_사업주분은_추정하지_않는다() {
        var month = YearMonth.of(2026, 11);
        var hire = month.minusYears(1).atDay(1);
        var target = new PayRunStore.Target(1, hire, month.atEndOfMonth(), false, false, true);
        var leave = new Leave(1, 2, "HEALTH", month.minusMonths(3).atDay(1), month.minusMonths(2).atEndOfMonth(), false, null);
        // 고지와 원장에 같은 입력이 있는 경우의 회계 대사만 확인한다.
        long billed = 100, opening = billed * 2;
        var prior = List.of(new Prior(1, 2, "HEALTH", "EMPLOYEE", opening, 1, 3, billed),
                new Prior(1, 2, "HEALTH", "EMPLOYER", opening, 1, 3, billed));
        var row = new InsuranceRow(1, "HEALTH", 0, 0, billed, billed, 0, false, "원장");
        var result = LeaveSettlement.calculate(target, month, 0, List.of(leave), prior, List.of(),
                List.of(row), Map.of("HEALTH", new long[]{billed, 0, billed}), 3,
                (k, d) -> java.util.Optional.empty(), new ArrayList<>());
        assertThat(result.rows().getFirst().employeeAmount()).isEqualTo(billed);
        assertThat(result.movements()).hasSize(2).allSatisfy(m -> {
            long matched = m.payer().equals("EMPLOYEE") ? billed : 0;
            assertThat(m.applied()).isEqualTo(matched);
            assertThat(m.notice()).isEqualTo(matched);
            if (matched > 0) assertThat(m.number()).isZero();
            assertThat(m.input()).isZero();
            assertThat(m.balance()).isEqualTo(opening - matched);
        });
    }

    @Test
    void 퇴직_고지액이_원장보다_크면_고지를_한번만_적용하고_차이를_알린다() {
        var month = YearMonth.of(2026, 11);
        var target = new PayRunStore.Target(1, month.minusYears(1).atDay(1), month.atEndOfMonth(), false, false, true);
        var leave = new Leave(1, 2, "HEALTH", month.minusMonths(2).atDay(1), month.minusMonths(1).atEndOfMonth(), false, null);
        var prior = new Prior(1, 2, "HEALTH", "EMPLOYEE", 100, 0, 0, 0);
        var warnings = new ArrayList<PayCalcEngine.Warning>();
        var result = LeaveSettlement.calculate(target, month, 0, List.of(leave), List.of(prior), List.of(),
                List.of(), Map.of("HEALTH", new long[]{150, 0, 150}), 1, (k, d) -> java.util.Optional.empty(), warnings);
        assertThat(result.rows().getFirst().employeeAmount()).isEqualTo(150);
        assertThat(result.movements().getFirst().notice()).isEqualTo(prior.balance());
        assertThat(warnings).extracting(PayCalcEngine.Warning::code).contains("LEAVE_NOTICE_DIFF");
    }

    @Test
    void 확정본에서_무급휴직_무지급으로_표시한_사원만_명세서에서_뺀다() {
        var ledger = mock(PayLedgerStore.class);
        var store = mock(PaySlipStore.class);
        var emp = mock(PayLedgerStore.Emp.class);
        when(emp.empId()).thenReturn(1L);
        when(ledger.emps("T1", 3, 1)).thenReturn(List.of(emp));
        var service = new PaySlipService(null, ledger, store, null, null, null);
        assertThat(service.recipients("T1", 3, 1)).containsExactly(emp);
        when(store.excluded("T1", 3, 1)).thenReturn(java.util.Set.of(1L));
        assertThat(service.recipients("T1", 3, 1)).isEmpty();
    }
}
