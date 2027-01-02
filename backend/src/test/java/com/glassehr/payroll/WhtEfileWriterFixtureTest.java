package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * #559 원천세 전자신고 파일: 승인된 정답 자료 tests/legal-fixtures/withholding-efile/ 와 바이트 단위로 대조한다.
 * 사례 입력은 cases.csv 의 '입력값'(별지 제21호서식 칸코드=값) 그대로, 기대 결과는 같은 행의 16진 바이트·SHA-256·파일명이다.
 * 레코드 항목 위치·길이·형식과 소득코드표도 records.csv 와 대조한다. 적용 기간은 applicability.csv 의 경계를 쓴다.
 */
class WhtEfileWriterFixtureTest {
    private static final Path DIR = Path.of("..", "tests", "legal-fixtures", "withholding-efile");

    private static List<Map<String, String>> rows(String file) throws IOException {
        List<String> lines = Files.readAllLines(DIR.resolve(file), StandardCharsets.UTF_8);
        List<String> head = FormCellsFixtureTest.split(lines.get(0));
        return lines.stream().skip(1).filter(l -> !l.isBlank()).map(l -> {
            List<String> v = FormCellsFixtureTest.split(l);
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < head.size(); i++) {
                m.put(head.get(i), i < v.size() ? v.get(i) : "");
            }
            return m;
        }).toList();
    }

    private static Map<String, String> cells(String input) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String kv : input.split(";")) {
            int eq = kv.indexOf('=');
            m.put(kv.substring(0, eq), kv.substring(eq + 1));
        }
        return m;
    }

    private static WhtEfileWriter.Input input(Map<String, String> r) {
        return new WhtEfileWriter.Input(r.get("신고구분상세코드"), r.get("원천신고구분"),
                LocalDate.parse(r.get("작성일자"), java.time.format.DateTimeFormatter.BASIC_ISO_DATE), cells(r.get("입력값")));
    }

    @Test void 정답_사례와_바이트_단위로_같다() throws IOException {
        List<Map<String, String>> cases = rows("c103900_20260516_cases.csv");
        assertThat(cases).extracting(r -> r.get("사례ID")).contains("MONTHLY", "HALF_H1", "CORRECT", "LATE", "ZERO_TAX",
                "REFUND_OFFSET", "ANNEX", "YEAR_END", "KSC_28", "KSC_30");
        for (Map<String, String> r : cases) {
            WhtEfileWriter.Efile f = WhtEfileWriter.write(input(r));
            assertThat(HexFormat.of().formatHex(f.content())).as(r.get("사례ID")).isEqualTo(r.get("기대바이트hex"));
            assertThat(FormPrintService.sha256(f.content())).as(r.get("사례ID")).isEqualTo(r.get("sha256"));
            assertThat(f.fileName()).as(r.get("사례ID")).isEqualTo(r.get("기대파일명"));
        }
    }

    @Test void 레코드_항목_위치_길이_형식이_정답_자료와_같다() throws IOException {
        Map<String, List<WhtEfileWriter.Field>> layouts = Map.of("C103900/21 Header", WhtEfileWriter.HEADER,
                "C103900/22 환급세액 조정", WhtEfileWriter.REFUND,
                "C103900/23 원천징수 명세 및 납부세액", WhtEfileWriter.DETAIL,
                "C103901/24 신고서 부표", WhtEfileWriter.ANNEX);
        List<Map<String, String>> defs = rows("c103900_20260516_records.csv");
        for (var e : layouts.entrySet()) {
            List<Map<String, String>> expected = defs.stream().filter(d -> d.get("레코드구분").equals(e.getKey())).toList();
            assertThat(e.getValue()).as(e.getKey()).hasSize(expected.size());
            for (int i = 0; i < expected.size(); i++) {
                var d = expected.get(i);
                var f = e.getValue().get(i);
                assertThat(f.name()).as(e.getKey()).isEqualTo(d.get("항목명"));
                assertThat(f.start()).as(f.name()).isEqualTo(Integer.parseInt(d.get("시작위치")));
                assertThat(f.length()).as(f.name()).isEqualTo(Integer.parseInt(d.get("길이")));
                assertThat(f.numeric()).as(f.name()).isEqualTo("9".equals(d.get("형식")));
            }
            var last = e.getValue().get(e.getValue().size() - 1);
            int length = last.start() + last.length() - 1;
            assertThat(length).as(e.getKey()).isEqualTo(e.getKey().endsWith("Header") ? 400
                    : e.getKey().contains("/22") ? 200 : 150);
        }
        String prefix = "지급연월로 시작월 포함·종료월 제외 비교 ";
        String a = defs.stream().filter(d -> d.get("레코드구분").startsWith("C103900/23") && "3".equals(d.get("항목순번")))
                .findFirst().orElseThrow().get("코드값");
        String c = defs.stream().filter(d -> d.get("레코드구분").startsWith("C103901/24") && "3".equals(d.get("항목순번")))
                .findFirst().orElseThrow().get("코드값");
        assertThat(prefix + WhtEfileWriter.A_CODES).isEqualTo(a);
        assertThat(prefix + WhtEfileWriter.C_CODES).isEqualTo(c);
    }

    @Test void 적용일_2026_5_16_전_작성분은_막는다() throws IOException {
        var app = rows("c103900_applicability.csv").get(0);
        LocalDate from = LocalDate.parse(app.get("적용시작일"));
        assertThat(from).isEqualTo(WhtEfileWriter.APPLIES_FROM);
        assertThat(app.get("적용종료일")).isEmpty();
        var monthly = rows("c103900_20260516_cases.csv").get(0);
        var in = input(monthly);
        assertThat(WhtEfileWriter.appliesOn(from)).isTrue();
        assertThat(WhtEfileWriter.appliesOn(from.minusDays(1))).isFalse();
        assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", from.minusDays(1), in.cells())))
                .isInstanceOf(WhtEfileWriter.Rejected.class).hasMessageContaining("미확인");
        assertThat(WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", from, in.cells())).fileName())
                .isEqualTo("20260516C103900.01");
    }

    @Test void 부표_CA6_CA8은_지급연월_2026년_5월부터_쓴다() {
        assertThat(WhtEfileWriter.cCodeValid("CA6", "202604")).isFalse();
        assertThat(WhtEfileWriter.cCodeValid("CA6", "202605")).isTrue();
        assertThat(WhtEfileWriter.cCodeValid("CA8", "202605")).isTrue();
        // 같은 코드가 두 기간에 나오면 어느 한쪽에 들면 된다(C27: 2014.3. 종료, 2019.3. 재시작).
        assertThat(WhtEfileWriter.cCodeValid("C27", "201403")).isFalse();
        assertThat(WhtEfileWriter.cCodeValid("C27", "201402")).isTrue();
        assertThat(WhtEfileWriter.cCodeValid("C27", "201903")).isTrue();
        assertThat(WhtEfileWriter.aCodeValid("A71", "202411")).isTrue();
        assertThat(WhtEfileWriter.aCodeValid("A71", "202412")).isFalse();
    }

    @Test void 칸보다_긴_한글_상호는_자르지_않고_막는다() throws IOException {
        var in = input(rows("c103900_20260516_cases.csv").get(0));
        Map<String, String> c = new LinkedHashMap<>(in.cells());
        c.put("H1", "가".repeat(15) + "A"); // 31바이트
        assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", in.writeDate(), c)))
                .isInstanceOf(WhtEfileWriter.Rejected.class).hasMessageContaining("30바이트");
        c.put("H1", "가상😀"); // KSC-5601 에 없는 글자
        assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", in.writeDate(), c)))
                .hasMessageContaining("KSC-5601");
    }

    @Test void 원문이_허용하지_않는_음수와_만들지_않는_레코드가_필요한_신고는_막는다() throws IOException {
        var in = input(rows("c103900_20260516_cases.csv").get(0));
        Map<String, String> c = new LinkedHashMap<>(in.cells());
        c.put("A01.06", "-1");
        assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", in.writeDate(), c)))
                .hasMessageContaining("음수");
        c.put("A01.06", "900000");
        c.put("A10.09", "-1"); // 당월조정환급세액 음수는 수정신고만
        assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", in.writeDate(), c)))
                .hasMessageContaining("음수");
        c.remove("A10.09");
        for (String[] kv : new String[][] {{"H11", "Y"}, {"01.6", "○"}, {"21", "10"}}) {
            Map<String, String> m = new LinkedHashMap<>(c);
            m.put(kv[0], kv[1]);
            assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", in.writeDate(), m)))
                    .as(kv[0]).isInstanceOf(WhtEfileWriter.Rejected.class);
        }
        Map<String, String> annexWithoutFlag = new LinkedHashMap<>(c);
        annexWithoutFlag.put("C24.04", "1");
        assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", in.writeDate(),
                annexWithoutFlag))).hasMessageContaining("부표");
        Map<String, String> noUser = new LinkedHashMap<>(c);
        noUser.remove("사용자ID");
        assertThatThrownBy(() -> WhtEfileWriter.write(new WhtEfileWriter.Input("01", "01", in.writeDate(), noUser)))
                .hasMessageContaining("사용자ID");
    }
}
