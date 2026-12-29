package com.glassehr.ops;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.List;
import net.lingala.zip4j.io.outputstream.ZipOutputStream;
import net.lingala.zip4j.model.ZipParameters;
import net.lingala.zip4j.model.enums.AesKeyStrength;
import net.lingala.zip4j.model.enums.EncryptionMethod;

/**
 * 해지 고객사 내보내기 파일(#181): 항목마다 AES-256 으로 암호화한 zip. 암호는 만들 때 운영자에게 한 번만 보여 주고
 * 저장하지 않는다(내려받기 링크와 다른 경로로 고객사에 전달 — 저장소 주인 결정 2026-12-03).
 * CSV 는 UTF-8(BOM 포함, 엑셀에서 바로 열림)·RFC 4180 따옴표 규칙이고 값은 바꾸지 않는다(돌려주는 원본 데이터라
 * 수식 방지 접두어도 붙이지 않는다. README 에 적는다).
 */
public final class TenantExportZip implements AutoCloseable {

    /** 헷갈리는 글자(0·O·1·l·I)를 뺀 암호 글자. */
    private static final String PASSWORD_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";
    static final int PASSWORD_LENGTH = 20;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ByteArrayOutputStream bytes;
    private final ZipOutputStream zip;
    private boolean closed;

    TenantExportZip(String password) {
        this(password, new ByteArrayOutputStream());
    }

    public TenantExportZip(String password, java.io.OutputStream out) {
        bytes = out instanceof ByteArrayOutputStream buffer ? buffer : null;
        try {
            this.zip = new ZipOutputStream(out, password.toCharArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String newPassword() {
        StringBuilder sb = new StringBuilder(PASSWORD_LENGTH);
        for (int i = 0; i < PASSWORD_LENGTH; i++) {
            sb.append(PASSWORD_CHARS.charAt(RANDOM.nextInt(PASSWORD_CHARS.length())));
        }
        return sb.toString();
    }

    /** 항목 하나를 암호화해 넣는다. */
    public void put(String name, byte[] content) {
        ZipParameters p = new ZipParameters();
        p.setFileNameInZip(name);
        p.setEncryptFiles(true);
        p.setEncryptionMethod(EncryptionMethod.AES);
        p.setAesKeyStrength(AesKeyStrength.KEY_STRENGTH_256);
        try {
            zip.putNextEntry(p);
            zip.write(content);
            zip.closeEntry();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    void putText(String name, String text) {
        put(name, text.getBytes(StandardCharsets.UTF_8));
    }

    /** zip 을 닫고 바이트를 돌려준다. */
    byte[] finish() {
        close();
        return bytes.toByteArray();
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        try {
            zip.close();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** CSV 한 줄(CRLF). */
    static String csvLine(List<String> cells) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(csvCell(cells.get(i)));
        }
        return sb.append("\r\n").toString();
    }

    static String csvCell(String v) {
        if (v == null) {
            return "";
        }
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }

    /** 첨부 파일 이름으로 쓸 수 있게 경로 구분자·제어 문자를 바꾼다. */
    static String safeFileName(String name) {
        if (name == null || name.isBlank()) {
            return "file";
        }
        String s = name.strip().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (s.startsWith(".")) {
            s = "_" + s;
        }
        return s.length() <= 120 ? s : s.substring(s.length() - 120);
    }
}
