package com.glassehr.payroll;

import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 원천징수 비율 변경 신청(form_request + PAY_WITHHOLDING 버전). 모든 조회는 법인·사원으로 거른다. */
@Repository
class FormWithholdingStore {
    private final JdbcTemplate jdbc;
    FormWithholdingStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    record Row(long id, Long appliedId) {}

    private static final String WITHHOLDING = " AND r.version_id IN (SELECT v.version_id FROM form_def_version v"
            + " WHERE v.enter_cd = r.enter_cd AND v.link_type = 'PAY_WITHHOLDING')";

    Row lock(String enter, long emp, long id) {
        return jdbc.query("SELECT r.request_id, r.applied_tax_family_id FROM form_request r WHERE r.enter_cd = ?"
                + " AND r.emp_id = ? AND r.request_id = ? AND r.status = 'APPROVED'" + WITHHOLDING + " FOR UPDATE",
                (rs, n) -> new Row(rs.getLong(1), rs.getObject(2, Long.class)), enter, emp, id).stream().findFirst()
                .orElseThrow(() -> PayrollInputException.conflict("승인된 원천징수 비율 변경 신청을 찾을 수 없어요"));
    }

    /** 이 사원의 반영된 원천징수 비율 변경 적용일(self 신청 제외). */
    List<LocalDate> appliedFroms(String enter, long emp, Long self) {
        return jdbc.queryForList("SELECT r.applied_from FROM form_request r WHERE r.enter_cd = ? AND r.emp_id = ?"
                + " AND r.applied_tax_family_id IS NOT NULL AND r.request_id <> ?" + WITHHOLDING,
                LocalDate.class, enter, emp, self == null ? -1L : self);
    }

    void applied(String enter, long id, long taxFamilyId, LocalDate from, boolean shifted) {
        String notice = shifted ? " (급여 마감으로 " + from + "부터 적용)" : null;
        if (jdbc.update("UPDATE form_request SET applied_tax_family_id = ?, applied_from = ?, title = title || ?"
                + " WHERE enter_cd = ? AND request_id = ? AND applied_tax_family_id IS NULL",
                taxFamilyId, from, notice, enter, id) != 1) {
            throw PayrollInputException.conflict("이미 반영된 원천징수 비율 변경 신청이에요");
        }
    }
}
