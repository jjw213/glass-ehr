package com.glassehr.payroll;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 소득세법 시행규칙 별지 제24호의4서식(1) 근로소득 간이지급명세서 칸 값 만들기(#557).
 * 칸 코드·작성요령은 승인된 정답 자료 tests/legal-fixtures/withholding-forms/form24_4_1_{half,monthly}_20230320_fields.csv 를
 * 따른다(근거: 소득세법 제164조의3 제1항 제1호, 같은 서식 1~2쪽 작성방법, 기획재정부령 제966호 부칙 제1조제4호·제3조).
 * <ul>
 *   <li>반기(2026년 지급분): 본표 소득자 1~2번, 3번부터 부표. ⑨ 지급시기 상반기(1~6월)·하반기(7~12월) √.</li>
 *   <li>월별(2027.1.1. 이후 지급분): 본표 1~15번, 16번부터 부표. ⑦ 지급월 ○. 여러 달분 동시 지급은 근무월별 행.</li>
 * </ul>
 * 연말까지 미지급한 해당 귀속연도 근로소득은 12월 지급으로 적는다(작성요령 ⑰·⑦) — 입력의 paidMonth 에 의제월을 넣는다.
 */
final class Form24_4Cells {
    private Form24_4Cells() {
    }

    /** 소득자 한 행(근무월별). salary = ⑱/⑭ 급여등(비과세·인정상여 제외), deemedBonus = ⑲/⑮ 인정상여. */
    record Line(String earnerKey, boolean foreigner, boolean nonresident, LocalDate retireDate, LocalDate workFrom,
            LocalDate workTo, int paidMonth, long salary, long deemedBonus) {
    }

    /** 출력 결과: 본표 머리 칸과 소득자 행(일련번호 순). 부표 행은 칸 코드 앞에 "B." 가 붙는다. */
    record Sheet(Map<String, String> header, List<Map<String, String>> lines) {
    }

    /** 반기 서식. year = ⑧ 귀속연도, firstHalf = 상반기. */
    static Sheet half(int year, boolean firstHalf, List<Line> lines) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("08", Integer.toString(year));
        h.put("09", firstHalf ? "상반기 √" : "하반기 √");
        h.put("10", Integer.toString(earners(lines)));
        h.put("11", Long.toString(total(lines)));
        List<Map<String, String>> out = new ArrayList<>();
        int seq = 0;
        for (Line l : lines) {
            seq++;
            String p = seq <= 2 ? "" : "B.";
            Map<String, String> m = new LinkedHashMap<>();
            m.put(p + "SEQ", Integer.toString(seq));
            if (!p.isEmpty()) {
                m.put("B.08", h.get("08"));
                m.put("B.09", h.get("09"));
            }
            m.put(p + "14", l.foreigner() ? "9" : "1"); // 내국인 1, 외국인 9
            m.put(p + "15", l.nonresident() ? "2" : "1"); // 거주자 1, 비거주자 2
            m.put(p + "16", md(l.workFrom()) + " - " + md(l.workTo()));
            m.put(p + "17", l.paidMonth() + "월");
            m.put(p + "18", amount(l.salary()));
            m.put(p + "19", amount(l.deemedBonus()));
            out.add(m);
        }
        return new Sheet(h, out);
    }

    /** 월별 서식. year = ⑥ 귀속연도, month = ⑦ 지급월. */
    static Sheet monthly(int year, int month, List<Line> lines) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("04", Integer.toString(earners(lines)));
        h.put("05", Long.toString(total(lines)));
        h.put("06", Integer.toString(year));
        h.put("07", month + "월 ○");
        List<Map<String, String>> out = new ArrayList<>();
        int seq = 0;
        for (Line l : lines) {
            seq++;
            String p = seq <= 15 ? "" : "B.";
            Map<String, String> m = new LinkedHashMap<>();
            m.put(p + "SEQ", Integer.toString(seq));
            if (!p.isEmpty()) {
                m.put("B.06", h.get("06"));
                m.put("B.07", h.get("07"));
            }
            m.put(p + "10", l.foreigner() ? "○" : ""); // 외국인 ○, 내국인 공란
            m.put(p + "11", l.nonresident() ? "○" : ""); // 비거주자 ○, 거주자 공란
            m.put(p + "12", l.retireDate() == null ? "" : md(l.retireDate()));
            m.put(p + "13", md(l.workFrom()) + " ∼ " + md(l.workTo()));
            m.put(p + "14", amount(l.salary()));
            m.put(p + "15", amount(l.deemedBonus()));
            out.add(m);
        }
        return new Sheet(h, out);
    }

    private static int earners(List<Line> lines) {
        Set<String> keys = new LinkedHashSet<>();
        lines.forEach(l -> keys.add(l.earnerKey()));
        return keys.size();
    }

    /** ⑪ 과세소득(반기) = ⑱ 합계 + ⑲ 합계, ⑤ 총지급액(월별) = 소득자별 ⑭+⑮ 총합. */
    private static long total(List<Line> lines) {
        return lines.stream().mapToLong(l -> l.salary() + l.deemedBonus()).sum();
    }

    private static String md(LocalDate d) {
        return String.format("%02d.%02d.", d.getMonthValue(), d.getDayOfMonth());
    }

    private static String amount(long v) {
        return v == 0 ? "" : Long.toString(v);
    }
}
