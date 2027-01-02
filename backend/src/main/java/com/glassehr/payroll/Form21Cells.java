package com.glassehr.payroll;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 소득세법 시행규칙 별지 제21호서식(원천징수이행상황신고서, 2026.5.22. 개정본) 칸 값 만들기(#557).
 * 칸 코드·계산식은 승인된 정답 자료 tests/legal-fixtures/withholding-forms/form21_20260522_fields.csv 의 작성요령을 따른다
 * (근거: 소득세법 시행령 제185조 제1항, 같은 규칙 별지 제21호서식 1~3쪽 작성방법 2~4·수정 1~4, 4~6쪽 부표 작성방법 11,
 * 재정경제부령 제33호 부칙 제1조·제2조). 금액은 원 단위 정수, 환급(음수)은 △ 로 적는다(작성방법: "환급은 △ 표시").
 * 0 은 빈칸으로 둔다.
 */
final class Form21Cells {
    private Form21Cells() {
    }

    /** 소득별 행 값. 인원·총지급액·소득세 등·농어촌특별세·가산세. */
    record Row(int count, long gross, long incomeTax, long ruralTax, long penalty) {
        static final Row ZERO = new Row(0, 0, 0, 0, 0);
    }

    /**
     * @param halfYear   반기 신고(① 반기), 아니면 매월
     * @param yearEnd    계속근무자 연말정산 포함(① 연말)
     * @param correction 수정신고서(① 수정). 최초 신고의 오류를 고칠 때만.
     * @param payMonth   ② 귀속연월(yyyy-MM, 반기는 개시월)
     * @param paidMonth  ③ 지급연월(yyyy-MM, 반기는 종료월)
     * @param rows       A01 간이세액·A02 중도퇴사·A03 일용·A04 연말정산 합계·A05 분납신청·A06 납부금액·C59·C69 부표
     * @param a90        A90 수정신고(세액): 수정하는 달의 당월분 신고서에 적는 차액. 수정신고서 자체는 공란.
     */
    record Input(boolean halfYear, boolean yearEnd, boolean correction, String payMonth, String paidMonth,
            Map<String, Row> rows, Row a90) {
        Row row(String code) {
            return rows.getOrDefault(code, Row.ZERO);
        }
    }

    static Map<String, String> cells(Input in) {
        Map<String, String> c = new LinkedHashMap<>();
        // ① 신고구분: 수정신고서는 ① 수정에만 ○(작성방법 수정 1), 그 외 매월·반기, 연말정산 포함 시 연말도 ○.
        if (in.correction()) {
            c.put("01.3", "○");
        } else {
            c.put(in.halfYear() ? "01.2" : "01.1", "○");
        }
        if (in.yearEnd()) {
            c.put("01.4", "○");
        }
        c.put("02", in.payMonth());
        c.put("03", in.paidMonth());
        for (String code : new String[] {"A01", "A02", "A03", "A04"}) {
            put(c, code, in.row(code), true, true);
        }
        put(c, "A05", in.row("A05"), true, false); // 분납신청: ④ 및 ⑥~⑧만
        put(c, "A06", in.row("A06"), false, false); // 납부금액: ⑥~⑧만
        // A10 가감계: ④⑤ = A01+A02+A03+A04, ⑥~⑧ = A01+A02+A03+A06 (작성방법 2~4)
        Row a01 = in.row("A01");
        Row a02 = in.row("A02");
        Row a03 = in.row("A03");
        int count = a01.count() + a02.count() + a03.count() + in.row("A04").count();
        long gross = a01.gross() + a02.gross() + a03.gross() + in.row("A04").gross();
        Row a06 = in.row("A06");
        long tax = a01.incomeTax() + a02.incomeTax() + a03.incomeTax() + a06.incomeTax();
        long rural = a01.ruralTax() + a02.ruralTax() + a03.ruralTax() + a06.ruralTax();
        long penalty = a01.penalty() + a02.penalty() + a03.penalty() + a06.penalty();
        Row a10 = new Row(count, gross, tax, rural, penalty);
        put(c, "A10", a10, true, true);
        // ⑨ 당월조정환급세액: 전월 미환급 등 조정 대상(⑫~⑰) 자료가 없어 0. ⑩ = 가산세 포함 조정 후 잔액, ⑪ = 조정 후 농특세.
        long pay = Math.max(0, a10.incomeTax() + a10.penalty());
        long payRural = Math.max(0, a10.ruralTax());
        num(c, "A10.10", pay);
        num(c, "A10.11", payRural);
        // A90 수정신고(세액): 수정신고서 자체는 공란, 당월분 신고서에 차액을 옮겨 적는다(작성방법 수정).
        Row a90 = in.correction() || in.a90() == null ? Row.ZERO : in.a90();
        c.put("A90.06", signed(a90.incomeTax()));
        num(c, "A90.07", a90.ruralTax());
        num(c, "A90.08", a90.penalty());
        // A99 총합계: 소득별 합계, ⑥~⑪에는 △ 환급액을 빼고 적는다.
        num(c, "A99.04", a10.count());
        num(c, "A99.05", a10.gross());
        num(c, "A99.06", Math.max(0, a10.incomeTax()) + Math.max(0, a90.incomeTax()));
        num(c, "A99.07", Math.max(0, a10.ruralTax()) + Math.max(0, a90.ruralTax()));
        num(c, "A99.08", Math.max(0, a10.penalty()) + Math.max(0, a90.penalty()));
        num(c, "A99.10", pay + Math.max(0, a90.incomeTax() + a90.penalty()));
        num(c, "A99.11", payRural + Math.max(0, a90.ruralTax()));
        // ⑮ 일반환급: 가감계 기준 환급액 합계.
        if (a10.incomeTax() < 0) {
            num(c, "15", -a10.incomeTax());
        }
        // 부표: 파견근로 대가(C59 거주자·C69 비거주자). 작성하면 본표 부표 칸에 ○(유의사항 1·2).
        boolean annex = false;
        for (String code : new String[] {"C59", "C69"}) {
            Row r = in.row(code);
            if (!r.equals(Row.ZERO)) {
                annex = true;
                put(c, code, r, true, true);
            }
        }
        if (annex) {
            c.put("H9", "○");
        }
        c.values().removeIf(String::isEmpty);
        if (!c.containsKey("A90.06")) {
            c.put("A90.06", ""); // 빈칸도 칸으로 남긴다(수정신고서 자체는 공란 대조용)
        }
        return c;
    }

    private static final Map<String, String> ROW_NAMES = Map.of("A01", "간이세액", "A02", "중도퇴사", "A03", "일용근로",
            "A04", "연말정산 합계", "A05", "연말정산 분납신청", "A06", "연말정산 납부금액", "A10", "근로소득 가감계",
            "A90", "수정신고(세액)", "A99", "총합계");
    private static final Map<String, String> COL_NAMES = Map.of("04", "④ 인원", "05", "⑤ 총지급액", "06", "⑥ 소득세 등",
            "07", "⑦ 농어촌특별세", "08", "⑧ 가산세", "09", "⑨ 당월조정환급세액", "10", "⑩ 납부 소득세 등(가산세 포함)",
            "11", "⑪ 납부 농어촌특별세");
    private static final Map<String, String> NAMES = Map.of("01.1", "① 매월", "01.2", "① 반기", "01.3", "① 수정",
            "01.4", "① 연말", "02", "② 귀속연월", "03", "③ 지급연월", "15", "⑮ 일반환급", "H9", "부표",
            "C59", "거주자 파견근로 대가", "C69", "비거주자 파견근로 대가");

    /** 칸 이름(출력용). 정답 자료 fields.csv 의 칸이름과 같다(FormCellsFixtureTest 가 대조). */
    static String label(String code) {
        String n = NAMES.get(code);
        if (n != null) {
            return n;
        }
        int dot = code.indexOf('.');
        if (dot > 0) {
            String row = NAMES.getOrDefault(code.substring(0, dot), ROW_NAMES.get(code.substring(0, dot)));
            String col = COL_NAMES.get(code.substring(dot + 1));
            if (row != null && col != null) {
                // 부표 행(C..)은 칸 번호 없이 이름만 적는다(정답 자료 칸이름).
                return row + " " + (code.startsWith("C") ? col.substring(2) : col);
            }
        }
        return code;
    }

    private static void put(Map<String, String> c, String code, Row r, boolean withCount, boolean withGross) {
        if (withCount) {
            num(c, code + ".04", r.count());
        }
        if (withGross) {
            num(c, code + ".05", r.gross());
        }
        c.put(code + ".06", signed(r.incomeTax()));
        c.put(code + ".07", signed(r.ruralTax()));
        c.put(code + ".08", signed(r.penalty()));
    }

    private static void num(Map<String, String> c, String code, long v) {
        c.put(code, v == 0 ? "" : Long.toString(v));
    }

    /** 환급은 △ 표시. */
    static String signed(long v) {
        return v == 0 ? "" : v < 0 ? "△" + (-v) : Long.toString(v);
    }
}
