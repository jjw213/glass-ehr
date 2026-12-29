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
        var rates = seedRates();
        rates.addAll(seedRates("backend/src/main/resources/db/oracle/seed/legal_rate_insurance_leave_settlement.sql"));
        var last = new HashMap<String, List<Prior>>();
        var lines = Files.readAllLines(repoFile("tests/legal-fixtures/payroll/insurance_leave_settlement.csv"));
        for (String line : lines.subList(1, lines.size())) {
            String[] f = line.replace("\"", "").split(",", 18);
            String id = f[0];
            String code = switch (f[7]) {
                case "건강보험" -> "HEALTH";
                case "장기요양보험" -> "LONG_TERM_CARE";
                case "국민연금" -> "NATIONAL_PENSION";
                default -> "EMPLOYMENT";
            };
            YearMonth month = YearMonth.parse(f[6]);
            LocalDate start = LocalDate.parse(f[2]), end = LocalDate.parse(f[3]);
            long base = Long.parseLong(f[8]), pay = Long.parseLong(f[9]);
            long included = Long.parseLong(f[16]);
            LocalDate request = switch (id) {
                case "OLD" -> LocalDate.parse("2026-09-27");
                case "NEW" -> LocalDate.parse("2026-09-28");
                case "SPLIT_EXIT", "BELOW" -> LocalDate.parse("2026-10-01");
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
            var prior = last.getOrDefault(key, List.of());
            // NPS_* 중 승인된 납부예외만 입력한다. 고용보험 fixture는 월별 부과액이며 급여 공제액이 아니다.
            if (code.equals("EMPLOYMENT")) {
                assertThat(leave.covers(month)).isTrue();
                continue;
            }
            boolean approved = !id.equals("NPS_2000000") && !id.equals("NPS_2000001");
            long regular = 0;
            if (!id.equals("LEAP")) {
                regular = SocialInsuranceCalculator.calculate(SocialInsuranceCalculator.Kind.valueOf(code), month,
                        new SocialInsuranceCalculator.Person(base, hire, null, null, null, null),
                        lookup(rates, month.atEndOfMonth()), null).employee();
            }
            var row = new InsuranceRow(1, code, base, regular, 0, regular, regular, false, "정기");
            Map<String, long[]> notice = included == 0 ? Map.of() : Map.of(code, new long[]{regular + included, regular, included});
            var result = LeaveSettlement.calculate(target, month, pay, approved ? List.of(leave) : List.of(),
                    prior, history, List.of(row), notice, request == null ? 1 : 12,
                    (k, d) -> lookup(rates, d).apply(k), new ArrayList<>());
            if (included > 0) {
                var withLedger = new InsuranceRow(1, code, base, regular, included, regular + included, regular, false, "기존 원장");
                for (var source : List.of(notice, Map.<String, long[]>of())) {
                    var repeated = LeaveSettlement.calculate(target, month, pay, List.of(leave), prior, history,
                            List.of(withLedger), source, 1, (k, d) -> lookup(rates, d).apply(k), new ArrayList<>());
                    assertThat(repeated.rows().getFirst().employeeAmount()).isEqualTo(regular + included);
                    assertThat(repeated.movements().stream().filter(m -> m.payer().equals("EMPLOYEE"))
                            .mapToLong(m -> m.input() + m.notice()).sum()).isEqualTo(included);
                }
            }
            var movements = result.movements().stream().filter(m -> m.insurance().equals(code)).toList();
            var workers = movements.stream().filter(m -> m.payer().equals("EMPLOYEE")).toList();
            var actual = result.rows().stream().filter(r -> r.insurance().equals(code)).findFirst().orElseThrow();
            String label = key + month;
            assertThat(workers.stream().mapToLong(LeaveSettlement.Movement::principal).sum()).as(label).isEqualTo(Long.parseLong(f[13]));
            assertThat(workers.stream().mapToLong(LeaveSettlement.Movement::applied).sum()).as(label).isEqualTo(Long.parseLong(f[14]));
            assertThat(workers.stream().mapToLong(LeaveSettlement.Movement::balance).sum()).as(label).isEqualTo(Long.parseLong(f[15]));
            assertThat(actual.employeeAmount()).as(label).isEqualTo(Long.parseLong(f[10]) - Long.parseLong(f[13]) + Long.parseLong(f[14]));
            if (Long.parseLong(f[13]) > 0) {
                assertThat(movements.stream().filter(m -> m.payer().equals("EMPLOYER")).mapToLong(LeaveSettlement.Movement::principal).sum())
                        .as(label).isEqualTo(Long.parseLong(f[11]));
            }
            last.put(key, movements.stream().filter(m -> m.balance() > 0)
                    .map(m -> new Prior(1, 2, code, m.payer(), m.balance(), m.number(), m.count(), m.scheduled())).toList());
        }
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
