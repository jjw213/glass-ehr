package com.glassehr.payroll;

import java.sql.Date;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/** 서식 출력 작성본·출력 이력·접수 근거(V179, #557). 모든 조회·변경은 법인 조건을 붙인다. */
@Repository
public class FormPrintStore {
    private final JdbcTemplate jdbc;

    public FormPrintStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record PrintLog(long logId, Long printId, int versionNo, String purpose, String editionCode,
            boolean reprint, boolean success, String failReason, String printedBy, LocalDateTime printedAt) {
    }

    public record Receipt(long receiptId, String receiptNo, LocalDate receiptDate, String note, String createdBy,
            LocalDateTime createdAt, String updatedBy, LocalDateTime updatedAt) {
    }

    /** 별지 제21호서식 H1~H8. 사업장별로 확인된 기본사항 한 벌만 사용한다. */
    public record Withholder(String company, String representative, boolean collective, boolean businessUnit,
            String businessNo, String address, String phone, String email) {
    }

    public Optional<Withholder> withholder(String enterCd, String siteCode) {
        // V031 enter_company의 법인명·사업자번호만으로는 사업장 대표자, 납부·과세 구분, 소재지와 연락처를 알 수 없다.
        return Optional.empty();
    }

    /** 같은 입력으로 만든 작성본 번호(없으면 빈 값). */
    public Optional<Long> findPrint(String enterCd, String docKind, long docId, String purpose, String edition,
            String inputHash) {
        return jdbc.queryForList("SELECT print_id FROM pay_form_print WHERE enter_cd = ? AND doc_kind = ? AND doc_id = ?"
                + " AND purpose = ? AND edition_code = ? AND input_hash = ?", Long.class,
                enterCd, docKind, docId, purpose, edition, inputHash).stream().findFirst();
    }

    public long insertPrint(String enterCd, String docKind, long docId, int versionNo, String purpose, String edition,
            String inputHash, String by) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(c -> {
            var ps = c.prepareStatement("INSERT INTO pay_form_print (enter_cd, doc_kind, doc_id, version_no, purpose,"
                    + " edition_code, input_hash, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"print_id"});
            ps.setString(1, enterCd);
            ps.setString(2, docKind);
            ps.setLong(3, docId);
            ps.setInt(4, versionNo);
            ps.setString(5, purpose);
            ps.setString(6, edition);
            ps.setString(7, inputHash);
            ps.setString(8, by);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    public void insertLog(String enterCd, Long printId, String docKind, long docId, Integer versionNo, String purpose,
            String edition, boolean reprint, boolean success, String failReason, String by) {
        jdbc.update("INSERT INTO pay_form_print_log (enter_cd, print_id, doc_kind, doc_id, version_no, purpose,"
                + " edition_code, reprint_yn, success_yn, fail_reason, printed_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                enterCd, printId, docKind, docId, versionNo, purpose, edition, reprint ? "Y" : "N", success ? "Y" : "N",
                failReason, by);
    }

    public List<PrintLog> logs(String enterCd, String docKind, long docId) {
        return jdbc.query("SELECT log_id, print_id, version_no, purpose, edition_code, reprint_yn, success_yn, fail_reason,"
                + " printed_by, printed_at FROM pay_form_print_log WHERE enter_cd = ? AND doc_kind = ? AND doc_id = ?"
                + " ORDER BY log_id DESC", (rs, i) -> new PrintLog(rs.getLong(1), (Long) rs.getObject(2, Long.class),
                        rs.getInt(3), rs.getString(4), rs.getString(5), "Y".equals(rs.getString(6)),
                        "Y".equals(rs.getString(7)), rs.getString(8), rs.getString(9),
                        rs.getTimestamp(10).toLocalDateTime()), enterCd, docKind, docId);
    }

    public Optional<Receipt> receipt(String enterCd, String docKind, long docId) {
        return jdbc.query("SELECT receipt_id, receipt_no, receipt_date, note, created_by, created_at, updated_by, updated_at"
                + " FROM pay_form_receipt WHERE enter_cd = ? AND doc_kind = ? AND doc_id = ?", (rs, i) -> new Receipt(
                        rs.getLong(1), rs.getString(2), rs.getDate(3).toLocalDate(), rs.getString(4), rs.getString(5),
                        rs.getTimestamp(6).toLocalDateTime(), rs.getString(7),
                        rs.getTimestamp(8) == null ? null : rs.getTimestamp(8).toLocalDateTime()),
                enterCd, docKind, docId).stream().findFirst();
    }

    /** 접수 근거 저장(있으면 고친다). */
    public void saveReceipt(String enterCd, String docKind, long docId, String receiptNo, LocalDate receiptDate,
            String note, String by) {
        int n = jdbc.update("UPDATE pay_form_receipt SET receipt_no = ?, receipt_date = ?, note = ?, updated_by = ?,"
                + " updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND doc_kind = ? AND doc_id = ?",
                receiptNo, Date.valueOf(receiptDate), note, by, enterCd, docKind, docId);
        if (n == 0) {
            jdbc.update("INSERT INTO pay_form_receipt (enter_cd, doc_kind, doc_id, receipt_no, receipt_date, note,"
                    + " created_by) VALUES (?, ?, ?, ?, ?, ?, ?)", enterCd, docKind, docId, receiptNo,
                    Date.valueOf(receiptDate), note, by);
        }
    }

    public int deleteReceipt(String enterCd, String docKind, long docId) {
        return jdbc.update("DELETE FROM pay_form_receipt WHERE enter_cd = ? AND doc_kind = ? AND doc_id = ?",
                enterCd, docKind, docId);
    }
}
