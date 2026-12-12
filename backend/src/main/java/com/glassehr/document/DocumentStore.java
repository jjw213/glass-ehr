package com.glassehr.document;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * 문서 양식·버전·발급 기록 DB 접근(#221, V087 doc_template·doc_template_version·doc_issue).
 * 모든 조회에 법인 조건을 건다. 법인은 부르는 쪽이 세션에서 꺼낸 값이다.
 * 버전·발급 행은 넣기만 하고 고치지 않는다(common-parts-design 6.3·7.2).
 */
@Repository
public class DocumentStore {

    private final JdbcTemplate jdbc;

    public DocumentStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Template(long templateId, String kind, String name, boolean use, LocalDateTime updatedAt) {
    }

    public record Version(long versionId, long templateId, int versionNo, String bodyHtml, LocalDate effectiveFrom,
            String createdBy, LocalDateTime createdAt) {
    }

    /** 발급 기록(PDF 본문 제외). */
    public record Issue(long issueId, String docNo, long templateId, long versionId, String kind, long empId,
            String empNo, String empName, String purpose, String sha256, String issuedBy, LocalDateTime issuedAt) {
    }

    /**
     * 재직·경력증명서 치환 값. deptName 은 기준일 소속 부서 이름(없으면 null),
     * position 은 직급·직책 이름을 ' / ' 로 이은 값(둘 다 없으면 null), jobType 은 근로자 명부의 업무 종류.
     */
    public record EmployeeFacts(long empId, String empNo, String name, String deptName, LocalDate hireDate,
            LocalDate retireDate, String enterName, String position, String jobType) {

        /** 직위·업무 종류 없이(재직증명서 기본 값만). */
        public EmployeeFacts(long empId, String empNo, String name, String deptName, LocalDate hireDate,
                LocalDate retireDate, String enterName) {
            this(empId, empNo, name, deptName, hireDate, retireDate, enterName, null, null);
        }
    }

    private static final String TPL_COLS = "template_id, doc_kind, template_name, use_yn, updated_at";
    private static final String VER_COLS = "version_id, template_id, version_no, body_html, effective_from,"
            + " created_by, created_at";
    private static final String ISSUE_COLS = "i.issue_id, i.doc_no, i.template_id, i.version_id, i.doc_kind,"
            + " i.emp_id, e.emp_no, e.emp_name, i.purpose, i.pdf_sha256, i.issued_by, i.issued_at";
    private static final String ISSUE_FROM = " FROM doc_issue i JOIN employee e"
            + " ON e.enter_cd = i.enter_cd AND e.emp_id = i.emp_id";

    private static Template template(ResultSet rs, int i) throws SQLException {
        return new Template(rs.getLong(1), rs.getString(2), rs.getString(3), "Y".equals(rs.getString(4)),
                rs.getTimestamp(5).toLocalDateTime());
    }

    private static Version version(ResultSet rs, int i) throws SQLException {
        return new Version(rs.getLong(1), rs.getLong(2), rs.getInt(3), rs.getString(4),
                rs.getDate(5).toLocalDate(), rs.getString(6), rs.getTimestamp(7).toLocalDateTime());
    }

    private static Issue issue(ResultSet rs, int i) throws SQLException {
        return new Issue(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getLong(4), rs.getString(5),
                rs.getLong(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getTimestamp(12).toLocalDateTime());
    }

    // ---------------------------------------------------------------- 양식

    public List<Template> templates(String enterCd) {
        return jdbc.query("SELECT " + TPL_COLS + " FROM doc_template WHERE enter_cd = ?"
                + " ORDER BY doc_kind, template_name, template_id", DocumentStore::template, enterCd);
    }

    public Optional<Template> template(String enterCd, long templateId) {
        return jdbc.query("SELECT " + TPL_COLS + " FROM doc_template WHERE enter_cd = ? AND template_id = ?",
                DocumentStore::template, enterCd, templateId).stream().findFirst();
    }

    public long insertTemplate(String enterCd, String kind, String name, String by, LocalDateTime at) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO doc_template (enter_cd, doc_kind, template_name,"
                    + " use_yn, created_by, created_at, updated_by, updated_at) VALUES (?, ?, ?, 'Y', ?, ?, ?, ?)",
                    new String[] {"template_id"});
            ps.setString(1, enterCd);
            ps.setString(2, kind);
            ps.setString(3, name);
            ps.setString(4, by);
            ps.setTimestamp(5, Timestamp.valueOf(at));
            ps.setString(6, by);
            ps.setTimestamp(7, Timestamp.valueOf(at));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public void updateTemplate(String enterCd, long templateId, String name, boolean use, String by,
            LocalDateTime at) {
        jdbc.update("UPDATE doc_template SET template_name = ?, use_yn = ?, updated_by = ?, updated_at = ?"
                + " WHERE enter_cd = ? AND template_id = ?", name, use ? "Y" : "N", by, Timestamp.valueOf(at),
                enterCd, templateId);
    }

    // ---------------------------------------------------------------- 버전

    public List<Version> versions(String enterCd, long templateId) {
        return jdbc.query("SELECT " + VER_COLS + " FROM doc_template_version WHERE enter_cd = ? AND template_id = ?"
                + " ORDER BY version_no DESC", DocumentStore::version, enterCd, templateId);
    }

    /** 날짜 d 에 적용되는 버전: effective_from <= d 중 가장 늦은 행(7.2). */
    public Optional<Version> versionAt(String enterCd, long templateId, LocalDate d) {
        return jdbc.query("SELECT " + VER_COLS + " FROM doc_template_version WHERE enter_cd = ? AND template_id = ?"
                + " AND effective_from <= ? ORDER BY effective_from DESC FETCH FIRST 1 ROWS ONLY",
                DocumentStore::version, enterCd, templateId, Date.valueOf(d)).stream().findFirst();
    }

    public boolean versionFromExists(String enterCd, long templateId, LocalDate from) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM doc_template_version WHERE enter_cd = ?"
                + " AND template_id = ? AND effective_from = ?", Integer.class, enterCd, templateId, Date.valueOf(from));
        return n != null && n > 0;
    }

    /** 양식 행을 잠그고 다음 버전 번호를 넣는다(동시 저장 시 번호 겹침 방지). */
    public long insertVersion(String enterCd, long templateId, String bodyHtml, LocalDate from, String by,
            LocalDateTime at) {
        jdbc.queryForObject("SELECT template_id FROM doc_template WHERE enter_cd = ? AND template_id = ? FOR UPDATE",
                Long.class, enterCd, templateId);
        Integer max = jdbc.queryForObject("SELECT NVL(MAX(version_no), 0) FROM doc_template_version"
                + " WHERE enter_cd = ? AND template_id = ?", Integer.class, enterCd, templateId);
        int next = (max == null ? 0 : max) + 1;
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO doc_template_version (enter_cd, template_id,"
                    + " version_no, body_html, effective_from, created_by, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"version_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, templateId);
            ps.setInt(3, next);
            ps.setString(4, bodyHtml);
            ps.setDate(5, Date.valueOf(from));
            ps.setString(6, by);
            ps.setTimestamp(7, Timestamp.valueOf(at));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    // ---------------------------------------------------------------- 치환 값

    public Optional<EmployeeFacts> employeeFacts(String enterCd, long empId, LocalDate asOf) {
        return jdbc.query("SELECT e.emp_id, e.emp_no, e.emp_name,"
                + " (SELECT h.dept_name FROM org_dept_hist h WHERE h.enter_cd = e.enter_cd AND h.dept_id = e.current_dept_id"
                + "   AND h.valid_from <= ? AND (h.valid_to IS NULL OR ? < h.valid_to)"
                + "   ORDER BY h.valid_from DESC FETCH FIRST 1 ROWS ONLY),"
                + " e.hire_date, e.retire_date, c.enter_name,"
                + " (SELECT g.code_name FROM common_code g WHERE g.enter_cd = e.enter_cd AND g.group_code = 'JOB_GRADE'"
                + "   AND g.code = e.job_grade_code),"
                + " (SELECT t.code_name FROM common_code t WHERE t.enter_cd = e.enter_cd AND t.group_code = 'JOB_TITLE'"
                + "   AND t.code = e.job_title_code),"
                + " e.job_description"
                + " FROM employee e JOIN enter_company c ON c.enter_cd = e.enter_cd"
                + " WHERE e.enter_cd = ? AND e.emp_id = ?",
                (rs, i) -> {
                    Date retire = rs.getDate(6);
                    String position = Stream.of(rs.getString(8), rs.getString(9))
                            .filter(v -> v != null && !v.isBlank()).collect(Collectors.joining(" / "));
                    return new EmployeeFacts(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getDate(5).toLocalDate(), retire == null ? null : retire.toLocalDate(), rs.getString(7),
                            position.isEmpty() ? null : position, rs.getString(10));
                }, Date.valueOf(asOf), Date.valueOf(asOf), enterCd, empId).stream().findFirst();
    }

    /** 기본 양식 자동 생성 전 법인 행을 잠근다. 같은 법인의 첫 발급이 동시에 일어나도 기본 양식이 둘 생기지 않게 한다. */
    public void lockEnter(String enterCd) {
        jdbc.queryForObject("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    /** 그 종류의 사용 중 양식 중 가장 먼저 만든 것(발급에 쓰는 양식, #222). */
    public Optional<Long> activeTemplateId(String enterCd, String kind) {
        return jdbc.queryForList("SELECT template_id FROM doc_template WHERE enter_cd = ? AND doc_kind = ?"
                + " AND use_yn = 'Y' ORDER BY template_id FETCH FIRST 1 ROWS ONLY", Long.class, enterCd, kind)
                .stream().findFirst();
    }

    /** 그 종류의 양식이 하나라도 있는지(사용 안 함 포함). 모두 사용 안 함이면 기본 양식을 다시 만들지 않는다. */
    public boolean templateOfKindExists(String enterCd, String kind) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM doc_template WHERE enter_cd = ? AND doc_kind = ?",
                Integer.class, enterCd, kind);
        return n != null && n > 0;
    }

    // ---------------------------------------------------------------- 발급

    public long insertIssue(String enterCd, String docNo, long templateId, long versionId, String kind, long empId,
            String purpose, byte[] pdf, String sha256, String by, LocalDateTime at) {
        KeyHolder kh = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO doc_issue (enter_cd, doc_no, template_id,"
                    + " version_id, doc_kind, emp_id, purpose, pdf_content, pdf_sha256, issued_by, issued_at)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"issue_id"});
            ps.setString(1, enterCd);
            ps.setString(2, docNo);
            ps.setLong(3, templateId);
            ps.setLong(4, versionId);
            ps.setString(5, kind);
            ps.setLong(6, empId);
            ps.setString(7, purpose);
            ps.setBytes(8, pdf);
            ps.setString(9, sha256);
            ps.setString(10, by);
            ps.setTimestamp(11, Timestamp.valueOf(at));
            return ps;
        }, kh);
        return kh.getKey().longValue();
    }

    public List<Issue> issues(String enterCd, Long empId) {
        if (empId == null) {
            return jdbc.query("SELECT " + ISSUE_COLS + ISSUE_FROM + " WHERE i.enter_cd = ?"
                    + " ORDER BY i.issued_at DESC, i.issue_id DESC FETCH FIRST 500 ROWS ONLY", DocumentStore::issue, enterCd);
        }
        return jdbc.query("SELECT " + ISSUE_COLS + ISSUE_FROM + " WHERE i.enter_cd = ? AND i.emp_id = ?"
                + " ORDER BY i.issued_at DESC, i.issue_id DESC", DocumentStore::issue, enterCd, empId);
    }

    public Optional<Issue> issue(String enterCd, long issueId) {
        return jdbc.query("SELECT " + ISSUE_COLS + ISSUE_FROM + " WHERE i.enter_cd = ? AND i.issue_id = ?",
                DocumentStore::issue, enterCd, issueId).stream().findFirst();
    }

    public Optional<Issue> issueBySha(String enterCd, String sha256) {
        return jdbc.query("SELECT " + ISSUE_COLS + ISSUE_FROM + " WHERE i.enter_cd = ? AND i.pdf_sha256 = ?"
                + " ORDER BY i.issue_id FETCH FIRST 1 ROWS ONLY", DocumentStore::issue, enterCd, sha256)
                .stream().findFirst();
    }

    public Optional<byte[]> issuePdf(String enterCd, long issueId) {
        return jdbc.query("SELECT pdf_content FROM doc_issue WHERE enter_cd = ? AND issue_id = ?",
                (rs, i) -> rs.getBytes(1), enterCd, issueId).stream().findFirst();
    }
}
