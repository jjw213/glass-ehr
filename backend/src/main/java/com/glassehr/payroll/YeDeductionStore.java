package com.glassehr.payroll;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantKeyedData;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.employee.TenantRrnKeys.DataKey;
import java.sql.Date;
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
import org.springframework.stereotype.Repository;

/**
 * 연말정산 직원 공제 자료·증빙·수정 이력 저장소(#564, V182). 모든 SQL 은 세션 법인(enter_cd) 조건을 붙인다.
 * 정산 대상(ye_target) 행 잠금으로 같은 정산의 동시 변경을 한 줄로 세운다.
 */
@Repository
public class YeDeductionStore implements TenantKeyedData {

    public record Dependent(long depId, long targetId, String relation, String name, LocalDate birthDate,
            boolean basic, boolean disabled, boolean woman, boolean singleParent, String inputSource) {
    }

    /** 증빙 정보(파일 본문 제외). allocated = 연결된 공제 자료 금액 합계. */
    public record Evidence(long evidenceId, long targetId, String issuerName, String docNo, long totalAmount,
            String fileName, String contentType, String sha256, long allocated, String createdBy,
            LocalDateTime createdAt) {
    }

    public record EvidenceFile(String fileName, String contentType, byte[] content) {
    }

    public record Deduction(long dedId, long targetId, String category, String itemKind, Long depId,
            String payeeName, String payeeBizNo, LocalDate paidFrom, LocalDate paidTo, long amount,
            Integer donationYear, Long evidenceId, String inputSource, String distinctReason, String memo) {
    }

    public record Hist(long histId, String entity, long entityId, String action, String beforeText,
            String afterText, String reason, String actedBy, LocalDateTime actedAt) {
    }

    /** 같은 법인·귀속연도 다른 정산에 같은 이름·생년월일로 기본공제를 둔 수(부양가족 중복 공제 경고). */
    public record DependentClash(long depId, long otherTargetId, String otherEmpNo, String otherEmpName) {
    }

    public record EvidenceClash(long evidenceId, long otherTargetId, String otherEmpNo, String otherEmpName) {
    }

    private final JdbcTemplate jdbc;

    private final TenantRrnKeys tenantKeys;
    private final RrnCrypto crypto;

    public YeDeductionStore(JdbcTemplate jdbc, TenantRrnKeys tenantKeys, RrnCrypto crypto) {
        this.tenantKeys = tenantKeys;
        this.crypto = crypto;
        this.jdbc = jdbc;
    }

    /** 정산 대상 행을 잠근다. 없으면 false. */
    public boolean lockTarget(String enterCd, long targetId) {
        return !jdbc.queryForList("SELECT target_id FROM ye_target WHERE enter_cd = ? AND target_id = ? FOR UPDATE",
                Long.class, enterCd, targetId).isEmpty();
    }

    // ---- 인적공제 ----

    private static final String DEP_COLS = "dep_id, target_id, relation, name, birth_date, basic_yn, disabled_yn,"
            + " woman_yn, single_parent_yn, input_source";

    public List<Dependent> dependents(String enterCd, long targetId) {
        return jdbc.query("SELECT " + DEP_COLS + " FROM ye_dependent WHERE enter_cd = ? AND target_id = ?"
                + " ORDER BY dep_id", YeDeductionStore::dependent, enterCd, targetId);
    }

    public Optional<Dependent> dependent(String enterCd, long depId) {
        return jdbc.query("SELECT " + DEP_COLS + " FROM ye_dependent WHERE enter_cd = ? AND dep_id = ?",
                YeDeductionStore::dependent, enterCd, depId).stream().findFirst();
    }

    public long insertDependent(String enterCd, Dependent d, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO ye_dependent (enter_cd, target_id, relation, name,"
                    + " birth_date, basic_yn, disabled_yn, woman_yn, single_parent_yn, input_source, created_by)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"dep_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, d.targetId());
            ps.setString(3, d.relation());
            ps.setString(4, d.name());
            ps.setDate(5, Date.valueOf(d.birthDate()));
            ps.setString(6, yn(d.basic()));
            ps.setString(7, yn(d.disabled()));
            ps.setString(8, yn(d.woman()));
            ps.setString(9, yn(d.singleParent()));
            ps.setString(10, d.inputSource());
            ps.setString(11, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    public int updateDependent(String enterCd, Dependent d, String actor) {
        return jdbc.update("UPDATE ye_dependent SET relation = ?, name = ?, birth_date = ?, basic_yn = ?,"
                + " disabled_yn = ?, woman_yn = ?, single_parent_yn = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND dep_id = ?", d.relation(), d.name(), Date.valueOf(d.birthDate()),
                yn(d.basic()), yn(d.disabled()), yn(d.woman()), yn(d.singleParent()), actor, enterCd, d.depId());
    }

    public int deleteDependent(String enterCd, long depId) {
        return jdbc.update("DELETE FROM ye_dependent WHERE enter_cd = ? AND dep_id = ?", enterCd, depId);
    }

    public int deductionCountOf(String enterCd, long depId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM ye_deduction WHERE enter_cd = ? AND dep_id = ?",
                Integer.class, enterCd, depId);
        return n == null ? 0 : n;
    }

    /** 같은 법인·귀속연도의 다른 정산(제외 건 빼고)에서 같은 사람을 기본공제로 둔 행. */
    public List<DependentClash> dependentClashes(String enterCd, long targetId) {
        return jdbc.query("SELECT d.dep_id, o.target_id, e.emp_no, e.emp_name"
                + " FROM ye_dependent d JOIN ye_target t ON t.enter_cd = d.enter_cd AND t.target_id = d.target_id"
                + " JOIN ye_target ot ON ot.enter_cd = t.enter_cd AND ot.attr_year = t.attr_year"
                + "  AND ot.target_id <> t.target_id AND ot.excluded_yn = 'N'"
                + " JOIN ye_dependent o ON o.enter_cd = ot.enter_cd AND o.target_id = ot.target_id"
                + "  AND o.name = d.name AND o.birth_date = d.birth_date AND o.basic_yn = 'Y'"
                + " JOIN employee e ON e.enter_cd = ot.enter_cd AND e.emp_id = ot.emp_id"
                + " WHERE d.enter_cd = ? AND d.target_id = ? AND d.basic_yn = 'Y' ORDER BY d.dep_id, o.target_id",
                (rs, i) -> new DependentClash(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)),
                enterCd, targetId);
    }

    // ---- 증빙 ----

    private static final String EV_COLS = "v.evidence_id, v.target_id, v.issuer_name, v.doc_no, v.total_amount,"
            + " v.file_name, v.content_type, v.sha256,"
            + " NVL((SELECT SUM(d.amount) FROM ye_deduction d WHERE d.enter_cd = v.enter_cd"
            + " AND d.evidence_id = v.evidence_id), 0), v.created_by, v.created_at";

    public List<Evidence> evidences(String enterCd, long targetId) {
        return jdbc.query("SELECT " + EV_COLS + " FROM ye_evidence v WHERE v.enter_cd = ? AND v.target_id = ?"
                + " ORDER BY v.evidence_id", YeDeductionStore::evidence, enterCd, targetId);
    }

    public Optional<Evidence> evidence(String enterCd, long evidenceId) {
        return jdbc.query("SELECT " + EV_COLS + " FROM ye_evidence v WHERE v.enter_cd = ? AND v.evidence_id = ?",
                YeDeductionStore::evidence, enterCd, evidenceId).stream().findFirst();
    }

    // 같은 정산에서 원본 SHA-256은 유일하다. INSERT 전에도 증빙별로 암호문을 묶을 수 있다.
    private static String context(String enterCd, long targetId, String sha256) {
        return "ye_evidence:" + enterCd + ":" + targetId + ":" + sha256;
    }

    public Optional<EvidenceFile> evidenceFile(String enterCd, long evidenceId) {
        return jdbc.query("SELECT file_name, content_type, content, key_version, target_id, sha256"
                + " FROM ye_evidence WHERE enter_cd = ? AND evidence_id = ?", (rs, i) -> {
                    DataKey key = tenantKeys.find(tenantKeys.tenantOf(enterCd), rs.getInt(4)).orElseThrow(
                            () -> PayrollInputException.conflict("증빙의 암호화 키를 찾을 수 없어요"));
                    String ctx = context(enterCd, rs.getLong(5), rs.getString(6));
                    return new EvidenceFile(rs.getString(1), rs.getString(2),
                            crypto.openData(key.dek(), ctx, rs.getBytes(3)));
                }, enterCd, evidenceId).stream().findFirst();
    }

    /** 같은 정산에 같은 파일 또는 같은 발급처+문서번호 증빙이 있으면 그 ID. */
    public Optional<Long> sameEvidence(String enterCd, long targetId, String sha256, String issuer, String docNo) {
        return jdbc.queryForList("SELECT evidence_id FROM ye_evidence WHERE enter_cd = ? AND target_id = ?"
                + " AND (sha256 = ? OR (doc_no IS NOT NULL AND issuer_name = ? AND doc_no = ?))"
                + " ORDER BY evidence_id", Long.class, enterCd, targetId, sha256, issuer, docNo)
                .stream().findFirst();
    }

    /** 같은 법인·귀속연도의 다른 정산에 같은 파일이 올라간 증빙. */
    public List<EvidenceClash> evidenceClashes(String enterCd, long targetId) {
        return jdbc.query("SELECT v.evidence_id, ot.target_id, e.emp_no, e.emp_name"
                + " FROM ye_evidence v JOIN ye_target t ON t.enter_cd = v.enter_cd AND t.target_id = v.target_id"
                + " JOIN ye_evidence o ON o.enter_cd = v.enter_cd AND o.sha256 = v.sha256 AND o.target_id <> v.target_id"
                + " JOIN ye_target ot ON ot.enter_cd = o.enter_cd AND ot.target_id = o.target_id"
                + "  AND ot.attr_year = t.attr_year AND ot.excluded_yn = 'N'"
                + " JOIN employee e ON e.enter_cd = ot.enter_cd AND e.emp_id = ot.emp_id"
                + " WHERE v.enter_cd = ? AND v.target_id = ? ORDER BY v.evidence_id, ot.target_id",
                (rs, i) -> new EvidenceClash(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4)),
                enterCd, targetId);
    }

    public long insertEvidence(String enterCd, long targetId, String issuer, String docNo, long totalAmount,
            String fileName, String contentType, byte[] content, String sha256, String actor) {
        String tenant = tenantKeys.tenantOf(enterCd);
        tenantKeys.lockTenant(tenant);
        DataKey key = tenantKeys.current(tenant);
        byte[] sealed = crypto.sealData(key.dek(), context(enterCd, targetId, sha256), content);
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO ye_evidence (enter_cd, target_id, issuer_name,"
                    + " doc_no, total_amount, file_name, content_type, content, sha256, created_by, key_version)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", new String[] {"evidence_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, targetId);
            ps.setString(3, issuer);
            ps.setString(4, docNo);
            ps.setLong(5, totalAmount);
            ps.setString(6, fileName);
            ps.setString(7, contentType);
            ps.setBytes(8, sealed);
            ps.setString(9, sha256);
            ps.setString(10, actor);
            ps.setInt(11, key.version());
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    private static final String TENANT_FILES = " FROM ye_evidence WHERE enter_cd IN"
            + " (SELECT enter_cd FROM enter_company WHERE tenant_id = ?)";

    @Override
    public long countForTenant(String tenantId) {
        return jdbc.queryForObject("SELECT COUNT(*)" + TENANT_FILES, Long.class, tenantId);
    }

    @Override
    public long countPendingForTenant(String tenantId, int activeVersion) {
        return jdbc.queryForObject("SELECT COUNT(*)" + TENANT_FILES + " AND key_version <> ?",
                Long.class, tenantId, activeVersion);
    }

    @Override
    public Batch reencrypt(String tenantId, TenantRrnKeys keys, DataKey current, long after, int limit) {
        // 묶음 전체의 BLOB을 메모리에 올리지 않고 한 파일씩 처리한다. 호출자가 고객사를 잠근다.
        record FileKey(String enter, long id, long target, String sha, int version) {}
        var files = jdbc.query("SELECT enter_cd, evidence_id, target_id, sha256, key_version" + TENANT_FILES
                + " AND key_version <> ? AND evidence_id > ? ORDER BY evidence_id FETCH FIRST ? ROWS ONLY",
                (rs, i) -> new FileKey(rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getInt(5)),
                tenantId, current.version(), after, limit);
        int failed = 0;
        for (var file : files) {
            after = file.id();
            try {
                DataKey old = keys.find(tenantId, file.version()).orElseThrow();
                String ctx = context(file.enter(), file.target(), file.sha());
                byte[] sealed = jdbc.queryForObject("SELECT content FROM ye_evidence WHERE enter_cd = ?"
                        + " AND evidence_id = ? FOR UPDATE", byte[].class, file.enter(), file.id());
                byte[] plain = crypto.openData(old.dek(), ctx, sealed);
                jdbc.update("UPDATE ye_evidence SET content = ?, key_version = ? WHERE enter_cd = ? AND evidence_id = ?",
                        crypto.sealData(current.dek(), ctx, plain), current.version(), file.enter(), file.id());
            } catch (RuntimeException e) {
                failed++;
            }
        }
        return new Batch(after, files.size(), failed);
    }

    public int deleteEvidence(String enterCd, long evidenceId) {
        return jdbc.update("DELETE FROM ye_evidence WHERE enter_cd = ? AND evidence_id = ?", enterCd, evidenceId);
    }

    /** 증빙에 연결된 공제 자료 금액 합계(exceptDedId 행은 빼고). */
    public long allocated(String enterCd, long evidenceId, long exceptDedId) {
        Long n = jdbc.queryForObject("SELECT NVL(SUM(amount), 0) FROM ye_deduction WHERE enter_cd = ?"
                + " AND evidence_id = ? AND ded_id <> ?", Long.class, enterCd, evidenceId, exceptDedId);
        return n == null ? 0 : n;
    }

    // ---- 공제 자료 ----

    private static final String DED_COLS = "ded_id, target_id, category, item_kind, dep_id, payee_name, payee_biz_no,"
            + " paid_from, paid_to, amount, donation_year, evidence_id, input_source, distinct_reason, memo";

    public List<Deduction> deductions(String enterCd, long targetId) {
        return jdbc.query("SELECT " + DED_COLS + " FROM ye_deduction WHERE enter_cd = ? AND target_id = ?"
                + " ORDER BY category, paid_from, ded_id", YeDeductionStore::deduction, enterCd, targetId);
    }

    public Optional<Deduction> deduction(String enterCd, long dedId) {
        return jdbc.query("SELECT " + DED_COLS + " FROM ye_deduction WHERE enter_cd = ? AND ded_id = ?",
                YeDeductionStore::deduction, enterCd, dedId).stream().findFirst();
    }

    public long insertDeduction(String enterCd, Deduction d, String actor) {
        GeneratedKeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO ye_deduction (enter_cd, target_id, category,"
                    + " item_kind, dep_id, payee_name, payee_biz_no, paid_from, paid_to, amount, donation_year,"
                    + " evidence_id, input_source, memo, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    new String[] {"ded_id"});
            ps.setString(1, enterCd);
            ps.setLong(2, d.targetId());
            ps.setString(3, d.category());
            ps.setString(4, d.itemKind());
            ps.setObject(5, d.depId());
            ps.setString(6, d.payeeName());
            ps.setString(7, d.payeeBizNo());
            ps.setDate(8, Date.valueOf(d.paidFrom()));
            ps.setDate(9, Date.valueOf(d.paidTo()));
            ps.setLong(10, d.amount());
            ps.setObject(11, d.donationYear());
            ps.setObject(12, d.evidenceId());
            ps.setString(13, d.inputSource());
            ps.setString(14, d.memo());
            ps.setString(15, actor);
            return ps;
        }, keys);
        return keys.getKey().longValue();
    }

    /** 내용을 바꾸면 별개 거래 확인은 풀린다(다시 확인해야 함). */
    public int updateDeduction(String enterCd, Deduction d, String actor) {
        return jdbc.update("UPDATE ye_deduction SET item_kind = ?, dep_id = ?, payee_name = ?, payee_biz_no = ?,"
                + " paid_from = ?, paid_to = ?, amount = ?, donation_year = ?, evidence_id = ?, memo = ?,"
                + " distinct_reason = NULL, updated_by = ?, updated_at = SYSTIMESTAMP WHERE enter_cd = ? AND ded_id = ?",
                d.itemKind(), d.depId(), d.payeeName(), d.payeeBizNo(), Date.valueOf(d.paidFrom()),
                Date.valueOf(d.paidTo()), d.amount(), d.donationYear(), d.evidenceId(), d.memo(), actor, enterCd,
                d.dedId());
    }

    public int setDistinct(String enterCd, long dedId, String reason, String actor) {
        return jdbc.update("UPDATE ye_deduction SET distinct_reason = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND ded_id = ?", reason, actor, enterCd, dedId);
    }

    public int deleteDeduction(String enterCd, long dedId) {
        return jdbc.update("DELETE FROM ye_deduction WHERE enter_cd = ? AND ded_id = ?", enterCd, dedId);
    }

    // ---- 수정 이력(추가만) ----

    public void hist(String enterCd, long targetId, String entity, long entityId, String action, String before,
            String after, String reason, String actor) {
        jdbc.update("INSERT INTO ye_data_hist (enter_cd, target_id, entity, entity_id, action, before_text,"
                + " after_text, reason, acted_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)", enterCd, targetId, entity,
                entityId, action, cut(before), cut(after), reason, actor);
    }

    public List<Hist> hists(String enterCd, long targetId) {
        return jdbc.query("SELECT hist_id, entity, entity_id, action, before_text, after_text, reason, acted_by,"
                + " acted_at FROM ye_data_hist WHERE enter_cd = ? AND target_id = ? ORDER BY hist_id DESC",
                (rs, i) -> new Hist(rs.getLong(1), rs.getString(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), ts(rs.getTimestamp(9))),
                enterCd, targetId);
    }

    private static String cut(String s) {
        return s == null || s.length() <= 4000 ? s : s.substring(0, 4000);
    }

    private static Dependent dependent(ResultSet rs, int i) throws SQLException {
        return new Dependent(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                rs.getDate(5).toLocalDate(), "Y".equals(rs.getString(6)), "Y".equals(rs.getString(7)),
                "Y".equals(rs.getString(8)), "Y".equals(rs.getString(9)), rs.getString(10));
    }

    private static Evidence evidence(ResultSet rs, int i) throws SQLException {
        return new Evidence(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getLong(9), rs.getString(10),
                ts(rs.getTimestamp(11)));
    }

    private static Deduction deduction(ResultSet rs, int i) throws SQLException {
        long dep = rs.getLong(5);
        Long depId = rs.wasNull() ? null : dep;
        int dy = rs.getInt(11);
        Integer donationYear = rs.wasNull() ? null : dy;
        long ev = rs.getLong(12);
        Long evidenceId = rs.wasNull() ? null : ev;
        return new Deduction(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4), depId, rs.getString(6),
                rs.getString(7), rs.getDate(8).toLocalDate(), rs.getDate(9).toLocalDate(), rs.getLong(10),
                donationYear, evidenceId, rs.getString(13), rs.getString(14), rs.getString(15));
    }

    private static LocalDateTime ts(Timestamp t) {
        return t == null ? null : t.toLocalDateTime();
    }

    private static String yn(boolean b) {
        return b ? "Y" : "N";
    }
}
