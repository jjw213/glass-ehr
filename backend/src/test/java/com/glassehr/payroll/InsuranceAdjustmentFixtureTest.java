package com.glassehr.payroll;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 건강보험·장기요양 연말정산 정답(#504): tests/legal-fixtures/payroll/insurance_annual_settlement.csv
 * (Codex 법령 데이터 PR #547, 사람 승인 머지). 국민건강보험법 시행령 제39조제4항의 분납 회차·끝수 자동 계산은
 * 2026-12-31 사람 결정에 따라 보류하고, 공단이 확정한 고지 일정(반영월·회차별금액)만 전기해 잔액을 대사한다.
 */
class InsuranceAdjustmentFixtureTest {
    private static final Path FIXTURE = Path.of("..", "tests", "legal-fixtures", "payroll",
            "insurance_annual_settlement.csv");

    @Test void confirmedSchedulesMatchFixtureBalances() throws IOException {
        Map<String, List<Map<String, String>>> cases = new LinkedHashMap<>();
        for (var row : rows()) {
            cases.computeIfAbsent(row.get("사례ID") + "/" + row.get("보험") + "/" + row.get("부담주체"),
                    k -> new ArrayList<>()).add(row);
        }
        int checked = 0;
        for (var entry : cases.entrySet()) {
            var list = entry.getValue();
            var head = list.get(0);
            long total = Long.parseLong(head.get("정산액"));
            YearMonth origin = YearMonth.parse(head.get("발생월"));
            if (head.get("반영월").isEmpty()) {
                // 공단 확정 일정이 없는 사례는 자동으로 회차를 만들지 않는다.
                assertThrows(IllegalArgumentException.class, () -> InsuranceAdjustment.parse("", total, origin),
                        entry.getKey());
                continue;
            }
            for (boolean noticeMode : new boolean[]{true, false}) {
                StringBuilder plan = new StringBuilder();
                for (var r : list) {
                    if (!plan.isEmpty()) plan.append('|');
                    boolean included = noticeMode && r.get("고지포함액").equals(r.get("회차별금액"));
                    plan.append(r.get("반영월")).append(':').append(included ? "N" : "").append(r.get("회차별금액"));
                }
                String code = head.get("보험").equals("건강보험") ? "HEALTH" : "LONG_TERM_CARE";
                String payer = head.get("부담주체").equals("근로자") ? "EMPLOYEE" : "EMPLOYER";
                var schedule = InsuranceAdjustment.parse(plan.toString(), total, origin);
                long applied = 0;
                int paid = 0;
                for (var r : list) {
                    YearMonth month = YearMonth.parse(r.get("반영월"));
                    String retire = r.get("퇴직일");
                    boolean retiring = !retire.isEmpty() && !LocalDate.parse(retire).isAfter(month.atEndOfMonth());
                    var source = new InsuranceAdjustment(1, 2, "ANNUAL", code, payer, total, schedule, applied, paid);
                    List<PayCalcStore.InsuranceRow> ins = new ArrayList<>();
                    List<PayCalcEngine.Warning> warnings = new ArrayList<>();
                    var postings = InsuranceAdjustment.apply(List.of(source), month, retiring, noticeMode,
                            noticeMode ? Map.of(code, new long[]{0, 0}) : Map.of(), ins, warnings);
                    long amount = Long.parseLong(r.get("회차별금액"));
                    String where = entry.getKey() + " " + month + (noticeMode ? " 고지" : " 계산");
                    assertEquals(1, postings.size(), where);
                    assertEquals(amount, postings.get(0).payment().amount(), where);
                    // 고지에 포함된 정산액은 급여에서 다시 공제하지 않는다(이중 공제 방지).
                    long posted = payer.equals("EMPLOYEE") ? ins.get(0).employeeAmount() : ins.get(0).employerAmount();
                    assertEquals(noticeMode ? 0 : amount, posted, where);
                    applied += amount;
                    paid++;
                    long balance = Long.parseLong(r.get("잔액"));
                    assertEquals(balance, total - applied, where);
                    if (retiring && balance != 0) {
                        assertTrue(warnings.stream().anyMatch(w -> w.message().contains(
                                String.format(java.util.Locale.KOREA, "%,d원", balance))), where);
                    }
                    checked++;
                }
            }
        }
        assertTrue(checked > 0);
    }

    private static List<Map<String, String>> rows() throws IOException {
        var lines = Files.readAllLines(FIXTURE, StandardCharsets.UTF_8);
        var header = split(lines.get(0));
        List<Map<String, String>> result = new ArrayList<>();
        for (String line : lines.subList(1, lines.size())) {
            if (line.isBlank()) continue;
            var values = split(line);
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) row.put(header.get(i), i < values.size() ? values.get(i) : "");
            result.add(row);
        }
        return result;
    }

    private static List<String> split(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (quoted && i + 1 < line.length() && line.charAt(i + 1) == '"') { cur.append('"'); i++; }
                else quoted = !quoted;
            } else if (c == ',' && !quoted) { out.add(cur.toString()); cur.setLength(0); }
            else cur.append(c);
        }
        out.add(cur.toString());
        return out;
    }
}
