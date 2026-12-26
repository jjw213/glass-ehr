package com.glassehr.employee;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 법인별 사번 형식(V143 emp_no_rule). 토큰 {YYYY}(입사연도)·{YY}(입사연도 뒤 2자리)·{SITE}(사업장코드)·{SEQ}(순번)과
 * 영문·숫자·. _ - 글자를 섞어 쓴다. 예: {SITE}-{YYYY}-{SEQ} → S01-2026-001, {YYYY}{SEQ} → 2026001, HR{YY}{SEQ} → HR26001.
 * 순번은 형식에 들어 있는 범위(사업장·연도)마다 1부터 센다. 만든 사번은 DB CHECK ck_employee_emp_no(영문·숫자로 시작,
 * 영문·숫자·. _ -, 2~20자)를 만족해야 한다. 형식 문자열에 개인정보를 넣지 않는다(입사연도·순번·사업장만).
 */
public record EmpNoRule(String pattern, int seqDigits) {

    /** 행이 없을 때 쓰는 형식(#9 결정, 예전부터 쓰던 형식). */
    public static final EmpNoRule DEFAULT = new EmpNoRule("{SITE}-{YYYY}-{SEQ}", 3);
    /** DB CHECK ck_employee_emp_no(V143)와 같은 규칙(DB 쪽은 중괄호를 못 써 별표 없이 길이를 따로 검사). */
    public static final String EMP_NO_PATTERN = "^[A-Za-z0-9][A-Za-z0-9._-]{1,19}$";
    static final int MAX_LENGTH = 20;
    static final int MAX_DIGITS = 6;
    /** 사업장코드 최대 길이(biz_site.site_code VARCHAR2(3)). */
    static final int SITE_LENGTH = 3;
    private static final Pattern PART = Pattern.compile("\\{(YYYY|YY|SITE|SEQ)\\}|[A-Za-z0-9._-]");

    public boolean bySite() {
        return pattern.contains("{SITE}");
    }

    public boolean byYear() {
        return pattern.contains("{YYYY}") || pattern.contains("{YY}");
    }

    public int maxSeq() {
        return (int) Math.pow(10, seqDigits) - 1;
    }

    /** 사번 하나를 만든다. */
    public String format(String siteCode, int year, int seq) {
        return pattern.replace("{YYYY}", String.format("%04d", year))
                .replace("{YY}", String.format("%02d", year % 100))
                .replace("{SITE}", siteCode)
                .replace("{SEQ}", String.format("%0" + seqDigits + "d", seq));
    }

    /** 형식 검사. 문제가 없으면 빈 목록. */
    public static List<String> problems(String pattern, int seqDigits) {
        List<String> out = new ArrayList<>();
        if (pattern == null || pattern.isBlank()) {
            out.add("형식을 넣어 주세요");
            return out;
        }
        if (seqDigits < 1 || seqDigits > MAX_DIGITS) {
            out.add("순번 자릿수는 1~" + MAX_DIGITS + "자리예요");
        }
        Matcher m = PART.matcher(pattern);
        int pos = 0;
        int seqCount = 0;
        int length = 0;
        boolean first = true;
        while (pos < pattern.length()) {
            if (!m.find(pos) || m.start() != pos) {
                out.add("쓸 수 없는 글자가 있어요: '" + pattern.charAt(pos) + "' (영문·숫자·. _ - 와 {YYYY}·{YY}·{SITE}·{SEQ}만)");
                return out;
            }
            String part = m.group();
            if (part.startsWith("{")) {
                switch (m.group(1)) {
                    case "YYYY" -> length += 4;
                    case "YY" -> length += 2;
                    case "SITE" -> length += SITE_LENGTH;
                    default -> {
                        seqCount++;
                        length += Math.max(seqDigits, 1);
                    }
                }
            } else {
                if (first && !Character.isLetterOrDigit(part.charAt(0))) {
                    out.add("사번은 영문이나 숫자로 시작해야 해요");
                }
                length++;
            }
            first = false;
            pos = m.end();
        }
        if (seqCount != 1) {
            out.add("{SEQ}(순번)를 한 번 넣어 주세요");
        }
        if (length > MAX_LENGTH) {
            out.add("만들어지는 사번이 " + MAX_LENGTH + "자를 넘어요(" + length + "자)");
        }
        if (length < 2) {
            out.add("사번은 2자 이상이어야 해요");
        }
        return out;
    }
}
