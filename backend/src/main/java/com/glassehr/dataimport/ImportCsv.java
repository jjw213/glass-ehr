package com.glassehr.dataimport;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 가져오기 양식(CSV, 엑셀에서 열고 저장)의 읽기·쓰기(#206, 처음 구현은 사원 일괄 등록 #20).
 * 열 머리글 이름으로 값을 찾으므로 열 순서는 바꿔도 된다. 필수 열은 머리글 끝에 '*'를 붙여 보여 주고,
 * 읽을 때는 '*'가 있든 없든 같은 열로 본다. 첫 칸이 '#'으로 시작하는 행은 설명·예시 행으로 보고 읽지 않는다.
 */
public final class ImportCsv {

    /** 설명·예시 행 표시. 이 글자로 시작하는 첫 칸의 행은 건너뛴다. */
    public static final String COMMENT = "#";

    private static final Charset MS949 = Charset.forName("MS949");

    private ImportCsv() {
    }

    /**
     * 양식 파일: UTF-8 BOM + 머리글 + 설명 행 + 예시 행. 설명·예시 행은 첫 칸이 '#'으로 시작해 올려도 등록되지 않는다
     * (예시를 지우지 않고 올려도 가짜 데이터가 들어가지 않게).
     */
    public static byte[] template(List<ImportColumn> columns) {
        String header = line(columns, ImportColumn::headerText, "");
        String desc = line(columns, ImportColumn::description, COMMENT + "설명) ");
        String example = line(columns, ImportColumn::example, COMMENT + "예시) ");
        return ("﻿" + header + "\r\n" + desc + "\r\n" + example + "\r\n").getBytes(StandardCharsets.UTF_8);
    }

    private static String line(List<ImportColumn> columns, Function<ImportColumn, String> f, String firstPrefix) {
        List<String> cells = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            String v = f.apply(columns.get(i));
            cells.add(quote((i == 0 ? firstPrefix : "") + (v == null ? "" : v)));
        }
        return cells.stream().collect(Collectors.joining(","));
    }

    /** 쉼표·따옴표·줄바꿈이 있으면 따옴표로 감싼다. */
    static String quote(String s) {
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0 && s.indexOf('\r') < 0) {
            return s;
        }
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    /**
     * 파일 바이트를 문자열로. BOM 이 있거나 UTF-8 로 읽히면 UTF-8, 아니면 MS949(한글 Windows 엑셀의 기본 CSV 저장 형식).
     */
    public static String decode(byte[] bytes) {
        if (bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF) {
            return new String(bytes, 3, bytes.length - 3, StandardCharsets.UTF_8);
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, MS949);
        }
    }

    /** RFC 4180 CSV 를 행·칸으로 나눈다(따옴표 안 쉼표·줄바꿈·"" 이스케이프 지원, CRLF·LF 모두 허용). */
    public static List<List<String>> parse(String text) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        boolean any = false; // 현재 행에 글자가 하나라도 있었는가(마지막 빈 줄 무시용)
        int i = 0;
        int n = text.length();
        if (n > 0 && text.charAt(0) == '﻿') {
            i = 1;
        }
        for (; i < n; i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < n && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
                continue;
            }
            switch (c) {
                case '"' -> {
                    quoted = true;
                    any = true;
                }
                case ',' -> {
                    row.add(cell.toString());
                    cell.setLength(0);
                    any = true;
                }
                case '\r' -> {
                    // CRLF 의 CR 은 무시하고 LF 에서 행을 끝낸다. 단독 CR 도 행 끝으로 본다.
                    if (i + 1 < n && text.charAt(i + 1) == '\n') {
                        continue;
                    }
                    any = endRow(rows, row, cell);
                    row = new ArrayList<>();
                }
                case '\n' -> {
                    any = endRow(rows, row, cell);
                    row = new ArrayList<>();
                }
                default -> {
                    cell.append(c);
                    any = true;
                }
            }
        }
        if (quoted) {
            // 닫는 따옴표가 없으면 뒤 행들이 한 칸에 빨려 들어가므로 일부 표를 돌려주지 않고 거부한다.
            throw new MalformedCsvException("따옴표(\")로 시작한 칸이 닫히지 않았어요. 파일 형식을 확인해 주세요");
        }
        if (any || cell.length() > 0) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    /** CSV 형식 자체가 깨져 행·칸으로 나눌 수 없을 때. 메시지는 사용자에게 그대로 보여 준다(칸 값은 넣지 않음). */
    public static final class MalformedCsvException extends RuntimeException {
        MalformedCsvException(String message) {
            super(message);
        }
    }

    private static boolean endRow(List<List<String>> rows, List<String> row, StringBuilder cell) {
        row.add(cell.toString());
        cell.setLength(0);
        rows.add(row);
        return false;
    }

    /** 머리글 칸을 열로. '*'와 앞뒤 공백을 떼고 비교한다. 모르는 머리글이면 null. */
    public static ImportColumn columnOf(List<ImportColumn> columns, String header) {
        String h = header.strip();
        if (h.endsWith("*")) {
            h = h.substring(0, h.length() - 1).strip();
        }
        for (ImportColumn c : columns) {
            if (c.label().equals(h)) {
                return c;
            }
        }
        return null;
    }

    /** 설명·예시 행인가(첫 칸이 '#'으로 시작). */
    static boolean isComment(List<String> row) {
        return !row.isEmpty() && row.get(0).strip().startsWith(COMMENT);
    }
}
