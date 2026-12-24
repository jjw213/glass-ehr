package com.glassehr.dataimport;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 파일의 한 행. 칸을 형식에 맞게 읽고, 형식 오류는 열 이름과 함께 {@link #errors()}에 넣는다(값은 넣지 않는다 —
 * 고유식별정보가 섞일 수 있으므로).
 */
public final class ImportRow {

    private static final Pattern DATE = Pattern.compile("^(\\d{4})[-./](\\d{1,2})[-./](\\d{1,2})\\.?$");

    private final int rowNo;
    private final List<String> cells;
    private final Map<ImportColumn, Integer> index;
    private final List<String> errors = new ArrayList<>();
    private final List<String> warnings = new ArrayList<>();

    ImportRow(int rowNo, List<String> cells, Map<ImportColumn, Integer> index) {
        this.rowNo = rowNo;
        this.cells = cells;
        this.index = index;
    }

    /** 파일의 줄 번호(머리글이 1행). */
    public int rowNo() {
        return rowNo;
    }

    public List<String> errors() {
        return errors;
    }

    public void error(String message) {
        errors.add(message);
    }

    /** 확정을 막지 않는 경고(#357 휴가 잔여 부족 '경고 후 확정 허용' 등). */
    public List<String> warnings() {
        return warnings;
    }

    public void warn(String message) {
        warnings.add(message);
    }

    /** 빈 칸은 null. 앞뒤 공백은 뗀다. */
    public String text(ImportColumn c) {
        Integer i = index.get(c);
        if (i == null || i >= cells.size()) {
            return null;
        }
        String s = cells.get(i).strip();
        return s.isEmpty() ? null : s;
    }

    /** YYYY-MM-DD(엑셀이 바꿔 저장하는 YYYY/M/D·YYYY.M.D 도 허용). */
    public LocalDate date(ImportColumn c) {
        String s = text(c);
        if (s == null) {
            return null;
        }
        Matcher m = DATE.matcher(s);
        if (m.matches()) {
            try {
                return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                        Integer.parseInt(m.group(3)));
            } catch (DateTimeException e) {
                // 아래에서 오류로 남긴다(예: 2월 30일)
            }
        }
        errors.add(c.label() + " 날짜가 올바르지 않아요(YYYY-MM-DD)");
        return null;
    }

    public Integer integer(ImportColumn c) {
        String s = text(c);
        if (s == null) {
            return null;
        }
        try {
            return Integer.valueOf(s.replace(",", ""));
        } catch (NumberFormatException e) {
            errors.add(c.label() + "은(는) 정수로 써 주세요");
            return null;
        }
    }

    public Long longValue(ImportColumn c) {
        String s = text(c);
        if (s == null) {
            return null;
        }
        try {
            return Long.valueOf(s);
        } catch (NumberFormatException e) {
            errors.add(c.label() + "은(는) 숫자로 써 주세요");
            return null;
        }
    }
}
