package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.payroll.Form21Cells.Row;
import com.glassehr.payroll.Form24_4Cells.Line;
import com.glassehr.payroll.Form24_4Cells.Sheet;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

/**
 * #557 판본별 출력 대조: 승인된 정답 자료(tests/legal-fixtures/withholding-forms/)의 사례별 기대 칸 값과
 * 렌더러 출력을 비교한다. 입력은 fixture 의 '#557 가상 입력' 사례를 그대로 옮긴 가상 집계값이다.
 */
class FormCellsFixtureTest {
    private static final Path DIR = Path.of("..", "tests", "legal-fixtures", "withholding-forms");

    // ---- 별지 제21호서식 ----

    private static Form21Cells.Input monthly(String month, Map<String, Row> rows) {
        return new Form21Cells.Input(false, false, false, month, month, rows, null);
    }

    private static final Map<String, Function<Void, Form21Cells.Input>> WHT_CASES = Map.of(
            "FILE_20260522", v -> monthly("2026-04", Map.of("A01", new Row(32, 96_000_000, 960_000, 0, 0))),
            "EARN_20260521", v -> monthly("2026-05", Map.of("A01", new Row(30, 90_000_000, 900_000, 0, 0))),
            "EARN_20260522", v -> monthly("2026-05", Map.of("A01", new Row(30, 90_000_000, 900_000, 0, 0))),
            "EARN_20260523", v -> monthly("2026-05", Map.of("A01", new Row(30, 90_000_000, 900_000, 0, 0))),
            "CORRECT_BEFORE", v -> new Form21Cells.Input(false, false, true, "2026-04", "2026-04",
                    Map.of("A01", new Row(32, 96_000_000, 960_000, 0, 0)), null),
            "CORRECT_AFTER", v -> new Form21Cells.Input(false, false, true, "2026-04", "2026-04",
                    Map.of("A01", new Row(32, 96_000_000, 965_000, 0, 0)), null),
            "CURRENT_JUNE", v -> new Form21Cells.Input(false, false, false, "2026-06", "2026-06", Map.of(),
                    new Row(0, 0, 5_000, 0, 0)),
            "HALF_H1", v -> new Form21Cells.Input(true, false, false, "2026-01", "2026-06",
                    Map.of("A01", new Row(30, 552_000_000, 5_520_000, 0, 0),
                            "A02", new Row(2, 21_000_000, -20_000, 0, 0)), null),
            "YEAR_END", v -> new Form21Cells.Input(false, true, false, "2027-02", "2027-02",
                    Map.of("A01", new Row(30, 90_000_000, 900_000, 0, 0),
                            "A04", new Row(30, 1_080_000_000, 600_000, 0, 0),
                            "A05", new Row(1, 0, 200_000, 0, 0), "A06", new Row(0, 0, 400_000, 0, 0)), null),
            "DISPATCH", v -> monthly("2026-06", Map.of("C59", new Row(1, 3_000_000, 570_000, 0, 0),
                    "C69", new Row(1, 4_000_000, 760_000, 0, 0))));

    @Test void 별지_제21호서식_2026_5_22_개정본_대조() throws IOException {
        Map<String, Map<String, String>> expected = expected("form21_20260522_expected.csv");
        assertThat(expected.keySet()).containsExactlyInAnyOrderElementsOf(WHT_CASES.keySet());
        expected.forEach((id, cells) -> {
            Map<String, String> out = Form21Cells.cells(WHT_CASES.get(id).apply(null));
            cells.forEach((code, value) -> assertThat(out.getOrDefault(code, "")).as(id + " " + code).isEqualTo(value));
        });
    }

    @Test void 별지_제21호서식_칸은_정답_자료의_칸_정의에_있다() throws IOException {
        var defined = fields("form21_20260522_fields.csv");
        for (var f : WHT_CASES.values()) {
            assertThat(defined).containsAll(Form21Cells.cells(f.apply(null)).keySet());
        }
    }

    @Test void 별지_제21호서식_출력_칸_이름은_정답_자료와_같다() throws IOException {
        Map<String, String> names = new HashMap<>();
        rows("form21_20260522_fields.csv").forEach(r -> names.put(r.get(2), r.get(3)));
        for (var f : WHT_CASES.values()) {
            for (String code : Form21Cells.cells(f.apply(null)).keySet()) {
                if (!code.equals("H9")) {
                    assertThat(Form21Cells.label(code)).as(code).isEqualTo(names.get(code));
                }
            }
        }
    }

    @Test void 별지_제21호서식_적용_시기는_신고일_2026_5_22_부터() throws IOException {
        for (List<String> r : rows("form21_20260522_applicability.csv")) {
            LocalDate filed = LocalDate.parse(r.get(2));
            assertThat(FormEdition.WHT_21_20260522.appliesOn(filed)).as(r.get(0)).isEqualTo("Y".equals(r.get(3)));
        }
    }

    // ---- 별지 제24호의4서식(1) ----

    private static Line line(String key, boolean foreign, boolean nonres, LocalDate retire, LocalDate from,
            LocalDate to, int paidMonth, long salary, long bonus) {
        return new Line(key, foreign, nonres, retire, from, to, paidMonth, salary, bonus);
    }

    private static Line local(String key, LocalDate from, LocalDate to, int paidMonth, long salary) {
        return line(key, false, false, null, from, to, paidMonth, salary, 0);
    }

    /** 사례의 칸: 머리 칸 + 사례가 가리키는 행(행 번호, 1부터). */
    private record SheetCase(Sheet sheet, int lineNo) {
        Map<String, String> cells() {
            Map<String, String> m = new HashMap<>(sheet.header());
            m.putAll(sheet.lines().get(lineNo - 1));
            return m;
        }
    }

    @Test void 별지_제24호의4서식1_반기_대조() throws IOException {
        LocalDate d = LocalDate.of(2026, 1, 1);
        List<Line> overflow = new ArrayList<>(List.of(
                local("E1", d.withMonth(7), d.withMonth(7).withDayOfMonth(31), 7, 1_000_000),
                local("E2", d.withMonth(7), d.withMonth(7).withDayOfMonth(31), 7, 1_000_000),
                line("E3", true, true, null, d.withMonth(7), d.withMonth(7).withDayOfMonth(31), 7, 2_000_000, 0)));
        Map<String, SheetCase> cases = Map.of(
                "JUNE30", new SheetCase(Form24_4Cells.half(2026, true, List.of(line("E1", false, false, null,
                        LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30), 6, 3_000_000, 200_000))), 1),
                "JULY01", new SheetCase(Form24_4Cells.half(2026, false, List.of(local("E1",
                        LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 1), 7, 3_000_000))), 1),
                "DEC_DEEMED", new SheetCase(Form24_4Cells.half(2026, false, List.of(local("E1",
                        LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31), 12, 3_100_000))), 1),
                // 11월 근무분을 연말까지 지급하지 않음 → 12월 지급으로 적는다.
                "NOV_UNPAID", new SheetCase(Form24_4Cells.half(2026, false, List.of(local("E1",
                        LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), 12, 2_800_000))), 1),
                "OVERFLOW", new SheetCase(Form24_4Cells.half(2026, false, overflow), 3));
        compare("form24_4_1_half_20230320_expected.csv", cases);
    }

    @Test void 별지_제24호의4서식1_월별_대조() throws IOException {
        List<Line> overflow = new ArrayList<>();
        for (int i = 1; i <= 16; i++) {
            overflow.add(local("E" + i, LocalDate.of(2027, 7, 1), LocalDate.of(2027, 7, 31), 7, 2_000_000));
        }
        Sheet may = Form24_4Cells.monthly(2027, 5, List.of(
                local("E1", LocalDate.of(2027, 3, 1), LocalDate.of(2027, 3, 31), 5, 2_000_000),
                local("E1", LocalDate.of(2027, 4, 1), LocalDate.of(2027, 4, 30), 5, 2_000_000)));
        Map<String, SheetCase> cases = Map.of(
                "JAN01", new SheetCase(Form24_4Cells.monthly(2027, 1, List.of(local("E1",
                        LocalDate.of(2027, 1, 1), LocalDate.of(2027, 1, 1), 1, 300_000))), 1),
                // 윤년 2월 29일 퇴사한 외국인 비거주자
                "LEAP_DAY", new SheetCase(Form24_4Cells.monthly(2028, 2, List.of(line("E1", true, true,
                        LocalDate.of(2028, 2, 29), LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 29), 2,
                        3_000_000, 200_000))), 1),
                "MAY_ROW1", new SheetCase(may, 1),
                "MAY_ROW2", new SheetCase(may, 2),
                "DEC_DEEMED", new SheetCase(Form24_4Cells.monthly(2027, 12, List.of(local("E1",
                        LocalDate.of(2027, 12, 1), LocalDate.of(2027, 12, 31), 12, 3_100_000))), 1),
                "OVERFLOW", new SheetCase(Form24_4Cells.monthly(2027, 7, overflow), 16));
        compare("form24_4_1_monthly_20230320_expected.csv", cases);
    }

    @Test void 별지_제24호의4서식1_칸은_정답_자료의_칸_정의에_있다() throws IOException {
        var half = fields("form24_4_1_half_20230320_fields.csv");
        var monthly = fields("form24_4_1_monthly_20230320_fields.csv");
        List<Line> many = new ArrayList<>();
        for (int i = 1; i <= 16; i++) {
            many.add(line("E" + i, false, false, LocalDate.of(2027, 1, 31), LocalDate.of(2027, 1, 1),
                    LocalDate.of(2027, 1, 31), 1, 1_000, 1));
        }
        Sheet h = Form24_4Cells.half(2026, true, many);
        assertThat(half).containsAll(h.header().keySet());
        h.lines().forEach(l -> assertThat(half).containsAll(l.keySet()));
        Sheet m = Form24_4Cells.monthly(2027, 1, many);
        assertThat(monthly).containsAll(m.header().keySet());
        m.lines().forEach(l -> assertThat(monthly).containsAll(l.keySet()));
    }

    private static void compare(String file, Map<String, SheetCase> cases) throws IOException {
        Map<String, Map<String, String>> expected = expected(file);
        assertThat(expected.keySet()).containsExactlyInAnyOrderElementsOf(cases.keySet());
        expected.forEach((id, cells) -> {
            Map<String, String> out = cases.get(id).cells();
            cells.forEach((code, value) -> assertThat(out.getOrDefault(code, "")).as(id + " " + code).isEqualTo(value));
        });
    }

    // ---- CSV ----

    private static Map<String, Map<String, String>> expected(String file) throws IOException {
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (List<String> r : rows(file)) {
            out.computeIfAbsent(r.get(0), k -> new LinkedHashMap<>()).put(r.get(1), r.get(2));
        }
        return out;
    }

    private static List<String> fields(String file) throws IOException {
        return rows(file).stream().map(r -> r.get(2)).toList();
    }

    private static List<List<String>> rows(String file) throws IOException {
        List<String> lines = Files.readAllLines(DIR.resolve(file));
        List<List<String>> out = new ArrayList<>();
        for (String l : lines.subList(1, lines.size())) {
            if (!l.isBlank()) {
                out.add(split(l));
            }
        }
        return out;
    }

    /** CSV 한 줄(따옴표 안 쉼표 포함). WhtEfileWriterFixtureTest 도 쓴다. */
    static List<String> split(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        boolean q = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (q && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    b.append('"');
                    i++;
                } else {
                    q = !q;
                }
            } else if (ch == ',' && !q) {
                out.add(b.toString());
                b.setLength(0);
            } else {
                b.append(ch);
            }
        }
        out.add(b.toString());
        return out;
    }
}
