package com.glassehr.support;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 지원 전환 작업 기록의 "변경 전후 요약"을 만든다(#198, docs/support-login-design.md 4.2). 원문 개인정보는 남기지 않는다.
 * 개인정보 보호법 제24조(고유식별정보)·제29조(안전조치): 기록에도 고유식별정보·비밀번호·계좌번호 값은 남기지 않는다.
 * <ul>
 *   <li>주민등록번호·외국인등록번호·여권·운전면허·비밀번호·계좌 항목: 값 없이 {@code (변경됨)}</li>
 *   <li>연락처·이메일·주소·급여·금액 항목: 형식만 남기는 가림({@code 010-****-****}, {@code a***@***}, {@code 서울시 ***}, {@code ***원})</li>
 *   <li>그 밖의 값도 주민번호 형태·10자리 이상 숫자열은 가리고 50자에서 자른다. 전체는 2000자(열 크기)에서 자른다.</li>
 * </ul>
 * 숫자 50·2000 은 화면·열 크기 값이다(법령 기준값 아님). 기존 마스킹 유틸은 사원 화면용 주소 가림(EmployeeDtos) 하나뿐이라
 * 항목 종류별 규칙을 여기 모았다.
 */
final class SupportSummaryMasker {

    static final int MAX_VALUE = 50;
    static final int MAX_TOTAL = 2000;
    static final String CHANGED = "(변경됨)";
    static final String NONE = "(없음)";
    static final String OMITTED = "…(생략)";
    static final String REQUEST_ONLY = "요청만 기록(변경 전후 요약 없음)";

    private static final List<String> SECRET = List.of("주민", "외국인등록", "여권", "운전면허", "비밀번호", "암호", "계좌",
            "rrn", "password", "passwd", "secret", "account", "passport", "license", "token");
    private static final List<String> PHONE = List.of("전화", "휴대", "연락처", "phone", "mobile", "tel");
    private static final List<String> EMAIL = List.of("이메일", "메일", "email", "mail");
    private static final List<String> ADDRESS = List.of("주소", "address");
    private static final List<String> MONEY = List.of("급여", "금액", "임금", "수당", "연봉", "월급", "기본급", "salary",
            "amount", "wage", "pay");
    /** 주민등록번호 형태 또는 10자리 이상 숫자열(계좌번호 등). 어느 항목이든 가린다. */
    private static final Pattern ID_LIKE = Pattern.compile("\\d{6}-?\\d{7}|\\d{10,}");

    private SupportSummaryMasker() {
    }

    /**
     * 요약 한 줄. 서비스가 남긴 변경이 있으면 {@code TYPE#id 항목: 전 → 후, ...}(바뀐 항목만, 대상끼리는 " / "),
     * 없으면 {@code 요청만 기록(...)}과 요청 본문 키 이름 목록(값 없음).
     */
    static String summarize(List<SupportActionContext.Change> changes, List<String> bodyKeys) {
        String s;
        if (changes != null && !changes.isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (SupportActionContext.Change c : changes) {
                parts.add(one(c));
            }
            s = String.join(" / ", parts);
        } else if (bodyKeys != null && !bodyKeys.isEmpty()) {
            s = REQUEST_ONLY + " 키: " + String.join(", ", bodyKeys.stream().map(k -> cut(maskIdLike(k))).toList());
        } else {
            s = REQUEST_ONLY;
        }
        return s.length() > MAX_TOTAL ? s.substring(0, MAX_TOTAL - OMITTED.length()) + OMITTED : s;
    }

    private static String one(SupportActionContext.Change c) {
        StringBuilder sb = new StringBuilder();
        if (c.targetType() != null) {
            sb.append(c.targetType());
            if (c.targetId() != null) {
                sb.append('#').append(cut(maskIdLike(c.targetId())));
            }
        }
        Set<String> names = new LinkedHashSet<>(c.before().keySet());
        names.addAll(c.after().keySet());
        List<String> items = new ArrayList<>();
        for (String name : names) {
            Object b = c.before().get(name);
            Object a = c.after().get(name);
            if (Objects.equals(b, a)) {
                continue; // 바뀐 항목만
            }
            items.add(name + ": " + mask(name, b) + " → " + mask(name, a));
        }
        if (items.isEmpty()) {
            items.add("바뀐 항목 없음");
        }
        return (sb.isEmpty() ? "" : sb + " ") + String.join(", ", items);
    }

    /** 항목 이름(화면 표시명)과 값으로 가린 값. */
    static String mask(String name, Object value) {
        if (value == null) {
            return NONE;
        }
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        String v = String.valueOf(value);
        if (has(n, SECRET)) {
            return CHANGED;
        }
        if (has(n, PHONE)) {
            return maskPhone(v);
        }
        if (has(n, EMAIL)) {
            return v.isEmpty() ? v : v.charAt(0) + "***@***";
        }
        if (has(n, ADDRESS)) {
            String stripped = v.strip();
            int separator = firstWhitespace(stripped);
            // 공백 등으로 광역 주소와 상세 부분을 안전하게 나눌 수 없으면 원문 일부도 기록하지 않는다.
            return separator < 0 ? "***" : cut(maskIdLike(stripped.substring(0, separator))) + " ***";
        }
        if (has(n, MONEY)) {
            return "***원";
        }
        return cut(maskIdLike(v));
    }

    private static int firstWhitespace(String value) {
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean has(String name, List<String> words) {
        for (String w : words) {
            if (name.contains(w)) {
                return true;
            }
        }
        return false;
    }

    /** 앞 3자리 숫자만 두고 나머지 숫자는 *. 구분 기호는 그대로(010-****-****). */
    private static String maskPhone(String v) {
        StringBuilder sb = new StringBuilder(v.length());
        int digits = 0;
        for (char ch : v.toCharArray()) {
            if (Character.isDigit(ch)) {
                sb.append(++digits <= 3 ? ch : '*');
            } else {
                sb.append(ch);
            }
        }
        return cut(sb.toString());
    }

    private static String maskIdLike(String v) {
        return ID_LIKE.matcher(v).replaceAll("******");
    }

    private static String cut(String v) {
        return v.length() > MAX_VALUE ? v.substring(0, MAX_VALUE) + "…" : v;
    }
}
