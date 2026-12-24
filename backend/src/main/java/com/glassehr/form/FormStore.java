package com.glassehr.form;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 신청서 양식·버전·신청서 DB 접근(#217, V075 form_def·form_def_version·form_request).
 * 모든 조회에 법인 조건을 건다. 법인은 부르는 쪽이 세션(또는 결재 문서)에서 꺼낸 값이다.
 * 버전 행은 넣기만 하고 고치지 않는다(common-parts-design 4.5).
 */
@Repository
public class FormStore {

    private final JdbcTemplate jdbc;

    public FormStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** limitRule = 신청 한도 JSON(#294, V105). 없으면 null. */
    public record FormDef(long formId, String formKey, String name, String targetRule, boolean use,
            LocalDateTime updatedAt, String limitRule) {

        public FormDef(long formId, String formKey, String name, String targetRule, boolean use,
                LocalDateTime updatedAt) {
            this(formId, formKey, name, targetRule, use, updatedAt, null);
        }
    }

    /** linkRule = 급여 연계 설정 JSON(#298, V125). 연계 없음이면 null. */
    public record Version(long versionId, long formId, int versionNo, String fieldsJson, String linkType,
            LocalDate effectiveFrom, String createdBy, LocalDateTime createdAt, String linkRule) {

        public Version(long versionId, long formId, int versionNo, String fieldsJson, String linkType,
                LocalDate effectiveFrom, String createdBy, LocalDateTime createdAt) {
            this(versionId, formId, versionNo, fieldsJson, linkType, effectiveFrom, createdBy, createdAt, null);
        }
    }

    /** checksJson = 결재자 확인 칸 기록(#294, V105). 칸 키 → 체크 여부·결재자·시각. */
    public record Request(long requestId, long formId, long versionId, long empId, String title, String valuesJson,
            String status, LocalDateTime submittedAt, LocalDateTime decidedAt, String checksJson,
            String cancelledBy, LocalDateTime cancelledAt, String cancelReason) {

        public Request(long requestId, long formId, long versionId, long empId, String title, String valuesJson,
                String status, LocalDateTime submittedAt, LocalDateTime decidedAt, String checksJson) {
            this(requestId, formId, versionId, empId, title, valuesJson, status, submittedAt, decidedAt, checksJson,
                    null, null, null);
        }

        public Request(long requestId, long formId, long versionId, long empId, String title, String valuesJson,
                String status, LocalDateTime submittedAt, LocalDateTime decidedAt) {
            this(requestId, formId, versionId, empId, title, valuesJson, status, submittedAt, decidedAt, null);
        }
    }

    private static final String FORM_COLS = "form_id, form_key, form_name, target_rule, use_yn, updated_at,"
            + " limit_rule";
    private static final String VER_COLS = "version_id, form_id, version_no, fields_json, link_type, effective_from,"
            + " created_by, created_at, link_rule";
    private static final String REQ_COLS = "request_id, form_id, version_id, emp_id, title, values_json, status,"
            + " submitted_at, decided_at, checks_json, cancelled_by, cancelled_at, cancel_reason";

    private static FormDef form(ResultSet rs, int i) throws SQLException {
        return new FormDef(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                "Y".equals(rs.getString(5)), rs.getTimestamp(6).toLocalDateTime(), rs.getString(7));
    }

    private static Version version(ResultSet rs, int i) throws SQLException {
        return new Version(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4), rs.getString(5),
                rs.getDate(6).toLocalDate(), rs.getString(7), rs.getTimestamp(8).toLocalDateTime(), rs.getString(9));
    }

    private static Request request(ResultSet rs, int i) throws SQLException {
        Timestamp decided = rs.getTimestamp(9);
        Timestamp cancelled = rs.getTimestamp(12);
        return new Request(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getTimestamp(8).toLocalDateTime(),
                decided == null ? null : decided.toLocalDateTime(), rs.getString(10), rs.getString(11),
                cancelled == null ? null : cancelled.toLocalDateTime(), rs.getString(13));
    }

    // ---------------------------------------------------------------- 양식

    public List<FormDef> forms(String enterCd) {
        return jdbc.query("SELECT " + FORM_COLS + " FROM form_def WHERE enter_cd = ? ORDER BY form_name, form_id",
                FormStore::form, enterCd);
    }

    public Optional<FormDef> form(String enterCd, long formId) {
        return jdbc.query("SELECT " + FORM_COLS + " FROM form_def WHERE enter_cd = ? AND form_id = ?",
                FormStore::form, enterCd, formId).stream().findFirst();
    }

    public Optional<FormDef> formByKey(String enterCd, String formKey) {
        return jdbc.query("SELECT " + FORM_COLS + " FROM form_def WHERE enter_cd = ? AND form_key = ?",
                FormStore::form, enterCd, formKey).stream().findFirst();
    }

    /** 양식 행을 잠근다(버전 번호를 매길 때 직렬화). */
    public Optional<FormDef> lockForm(String enterCd, long formId) {
        return jdbc.query("SELECT " + FORM_COLS + " FROM form_def WHERE enter_cd = ? AND form_id = ? FOR UPDATE",
                FormStore::form, enterCd, formId).stream().findFirst();
    }

    public long insertForm(String enterCd, String formKey, String name, String targetRule, String limitRule,
            String by, LocalDateTime now) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO form_def (enter_cd, form_key, form_name,"
                    + " target_rule, limit_rule, use_yn, created_by, created_at, updated_by, updated_at)"
                    + " VALUES (?, ?, ?, ?, ?, 'Y', ?, ?, ?, ?)", new String[] {"form_id"});
            ps.setString(1, enterCd);
            ps.setString(2, formKey);
            ps.setString(3, name);
            ps.setString(4, targetRule);
            ps.setString(5, limitRule);
            ps.setString(6, by);
            ps.setTimestamp(7, Timestamp.valueOf(now));
            ps.setString(8, by);
            ps.setTimestamp(9, Timestamp.valueOf(now));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public void updateForm(String enterCd, long formId, String name, String targetRule, String limitRule,
            boolean use, String by, LocalDateTime now) {
        jdbc.update("UPDATE form_def SET form_name = ?, target_rule = ?, limit_rule = ?, use_yn = ?, updated_by = ?,"
                + " updated_at = ? WHERE enter_cd = ? AND form_id = ?", name, targetRule, limitRule, use ? "Y" : "N",
                by, Timestamp.valueOf(now), enterCd, formId);
    }

    /** 양식과 그 버전을 지운다(#223). 신청서가 참조하는지는 서비스가 먼저 본다(FK 도 막는다). */
    public void deleteForm(String enterCd, long formId) {
        jdbc.update("DELETE FROM form_def_version WHERE enter_cd = ? AND form_id = ?", enterCd, formId);
        jdbc.update("DELETE FROM form_def WHERE enter_cd = ? AND form_id = ?", enterCd, formId);
    }

    // ---------------------------------------------------------------- 버전

    public List<Version> versions(String enterCd, long formId) {
        return jdbc.query("SELECT " + VER_COLS + " FROM form_def_version WHERE enter_cd = ? AND form_id = ?"
                + " ORDER BY version_no DESC", FormStore::version, enterCd, formId);
    }

    public Optional<Version> version(String enterCd, long versionId) {
        return jdbc.query("SELECT " + VER_COLS + " FROM form_def_version WHERE enter_cd = ? AND version_id = ?",
                FormStore::version, enterCd, versionId).stream().findFirst();
    }

    /** 날짜 d 에 쓰는 버전 = effective_from ≤ d 중 가장 늦은 행(common-parts-design 7.2). */
    public Optional<Version> versionOn(String enterCd, long formId, LocalDate date) {
        return jdbc.query("SELECT " + VER_COLS + " FROM form_def_version WHERE enter_cd = ? AND form_id = ?"
                + " AND effective_from <= ? ORDER BY effective_from DESC FETCH FIRST 1 ROWS ONLY",
                FormStore::version, enterCd, formId, java.sql.Date.valueOf(date)).stream().findFirst();
    }

    /** linkRule = 연계 종류 PAYROLL 의 설정 JSON(#298), 연계 없음이면 null. */
    public long insertVersion(String enterCd, long formId, int versionNo, String fieldsJson, String linkType,
            String linkRule, LocalDate effectiveFrom, String by, LocalDateTime now) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO form_def_version (enter_cd, form_id,"
                    + " version_no, fields_json, link_type, link_rule, effective_from, created_by, created_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"version_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, formId);
            ps.setInt(3, versionNo);
            ps.setString(4, fieldsJson);
            ps.setString(5, linkType);
            ps.setString(6, linkRule);
            ps.setDate(7, java.sql.Date.valueOf(effectiveFrom));
            ps.setString(8, by);
            ps.setTimestamp(9, Timestamp.valueOf(now));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    // ---------------------------------------------------------------- 신청서

    public long insertRequest(String enterCd, long formId, long versionId, long empId, String title,
            String valuesJson, LocalDateTime now) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO form_request (enter_cd, form_id, version_id,"
                    + " emp_id, title, values_json, status, submitted_at) VALUES (?, ?, ?, ?, ?, ?, 'IN_PROGRESS', ?)",
                    new String[] {"request_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, formId);
            ps.setLong(3, versionId);
            ps.setLong(4, empId);
            ps.setString(5, title);
            ps.setString(6, valuesJson);
            ps.setTimestamp(7, Timestamp.valueOf(now));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public Optional<Request> request(String enterCd, long requestId) {
        return jdbc.query("SELECT " + REQ_COLS + " FROM form_request WHERE enter_cd = ? AND request_id = ?",
                FormStore::request, enterCd, requestId).stream().findFirst();
    }

    public Optional<Request> lockRequest(String enterCd, long requestId) {
        return jdbc.query("SELECT " + REQ_COLS + " FROM form_request WHERE enter_cd = ? AND request_id = ?"
                + " FOR UPDATE", FormStore::request, enterCd, requestId).stream().findFirst();
    }

    public List<Request> requestsOf(String enterCd, long empId) {
        return jdbc.query("SELECT " + REQ_COLS + " FROM form_request WHERE enter_cd = ? AND emp_id = ?"
                + " ORDER BY request_id DESC FETCH FIRST 200 ROWS ONLY", FormStore::request, enterCd, empId);
    }

    /**
     * 한도에 세는 신청서 입력값(#294). 같은 양식(모든 버전)·같은 사원의 진행 중·승인 건만, 반려·회수 제외.
     * from·to 가 null 이면 기간 제한 없음(재직 중 전체). 기간은 제출 시각 [from, to).
     */
    public List<String> countedValues(String enterCd, long formId, long empId, LocalDateTime from,
            LocalDateTime to) {
        String sql = "SELECT values_json FROM form_request WHERE enter_cd = ? AND form_id = ? AND emp_id = ?"
                + " AND status IN ('IN_PROGRESS', 'APPROVED')";
        if (from == null) {
            return jdbc.queryForList(sql + " ORDER BY request_id", String.class, enterCd, formId, empId);
        }
        return jdbc.queryForList(sql + " AND submitted_at >= ? AND submitted_at < ? ORDER BY request_id",
                String.class, enterCd, formId, empId, Timestamp.valueOf(from), Timestamp.valueOf(to));
    }

    /** 양식 하나의 신청서(관리 화면, #298 승인 후 취소). 최근 200건. */
    public List<Request> requestsOfForm(String enterCd, long formId) {
        return jdbc.query("SELECT " + REQ_COLS + " FROM form_request WHERE enter_cd = ? AND form_id = ?"
                + " ORDER BY request_id DESC FETCH FIRST 200 ROWS ONLY", FormStore::request, enterCd, formId);
    }

    /** 승인된 신청서만 승인 후 취소로 바꾼다(#298). 바뀐 행 수. */
    public int cancel(String enterCd, long requestId, String by, String reason, LocalDateTime now) {
        return jdbc.update("UPDATE form_request SET status = 'CANCELLED', cancelled_by = ?, cancelled_at = ?,"
                + " cancel_reason = ? WHERE enter_cd = ? AND request_id = ? AND status = 'APPROVED'", by,
                Timestamp.valueOf(now), reason, enterCd, requestId);
    }

    /** 결재자 확인 칸 기록을 바꾼다(진행 중일 때만). 바뀐 행 수. */
    public int updateChecks(String enterCd, long requestId, String checksJson) {
        return jdbc.update("UPDATE form_request SET checks_json = ? WHERE enter_cd = ? AND request_id = ?"
                + " AND status = 'IN_PROGRESS'", checksJson, enterCd, requestId);
    }

    /** 진행 중인 신청서만 결재 결과로 바꾼다. 바뀐 행 수. */
    public int decide(String enterCd, long requestId, String status, LocalDateTime now) {
        return jdbc.update("UPDATE form_request SET status = ?, decided_at = ? WHERE enter_cd = ? AND request_id = ?"
                + " AND status = 'IN_PROGRESS'", status, Timestamp.valueOf(now), enterCd, requestId);
    }
}
