package com.glassehr.payroll;

import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/** 직급·호봉별 급여표(V170, #513) 읽기·쓰기. 모든 조회에 법인 조건을 붙인다. */
@Repository
public class PaySalaryTableStore {

    /** 급여표 버전. 법인 단위 이력이라 empId 는 0(기간 겹침 검사를 사원 급여 정보와 같이 쓰려고 Period 를 따른다). */
    public record Version(long id, LocalDate effectiveFrom, LocalDate effectiveTo, String note, int cellCount)
            implements PayEmpInfoStore.Period {
        @Override
        public long empId() {
            return 0L;
        }

        Version withTo(LocalDate to) {
            return new Version(id, effectiveFrom, to, note, cellCount);
        }
    }

    /** 직급×호봉 금액(원). */
    public record Cell(String jobGradeCode, int step, long amount) {
    }

    /** 직급 공통코드(JOB_GRADE, 인사 모듈 코드를 읽기만). */
    public record Grade(String code, String name) {
    }

    /** '급여표 따름' 임금 이력 한 건과 사원(비교용). */
    public record Follower(long wageId, long empId, String empNo, String empName, String wageType,
            String jobGradeCode, int step, LocalDate effectiveFrom, LocalDate effectiveTo)
            implements PayEmpInfoStore.Period {
        @Override
        public long id() {
            return wageId;
        }
    }

    private static final String VERSION = "SELECT t.table_id, t.effective_from, t.effective_to, t.note,"
            + " (SELECT COUNT(*) FROM pay_salary_table_amount a WHERE a.enter_cd = t.enter_cd AND a.table_id = t.table_id)"
            + " FROM pay_salary_table t WHERE t.enter_cd = ?";

    private final JdbcTemplate jdbc;

    public PaySalaryTableStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Version> versions(String enterCd) {
        return jdbc.query(VERSION + " ORDER BY t.effective_from", PaySalaryTableStore::version, enterCd);
    }

    public Optional<Version> version(String enterCd, long id) {
        return jdbc.query(VERSION + " AND t.table_id = ?", PaySalaryTableStore::version, enterCd, id)
                .stream().findFirst();
    }

    public List<Cell> cells(String enterCd, long tableId) {
        return jdbc.query("SELECT job_grade_code, step, amount FROM pay_salary_table_amount WHERE enter_cd = ?"
                + " AND table_id = ? ORDER BY job_grade_code, step",
                (rs, n) -> new Cell(rs.getString(1), rs.getInt(2), rs.getLong(3)), enterCd, tableId);
    }

    /** 그 날 유효한 버전의 직급·호봉 금액. 버전이나 칸이 없으면 비어 있다. */
    public Optional<Long> amountOn(String enterCd, String jobGradeCode, int step, LocalDate day) {
        return jdbc.queryForList("SELECT a.amount FROM pay_salary_table t JOIN pay_salary_table_amount a"
                + " ON a.enter_cd = t.enter_cd AND a.table_id = t.table_id WHERE t.enter_cd = ?"
                + " AND t.effective_from <= ? AND (t.effective_to IS NULL OR t.effective_to >= ?)"
                + " AND a.job_grade_code = ? AND a.step = ?", Long.class,
                enterCd, Date.valueOf(day), Date.valueOf(day), jobGradeCode, step).stream().findFirst();
    }

    public List<Grade> grades(String enterCd) {
        return jdbc.query("SELECT code, code_name FROM common_code WHERE enter_cd = ? AND group_code = 'JOB_GRADE'"
                + " ORDER BY sort_order, code", (rs, n) -> new Grade(rs.getString(1), rs.getString(2)), enterCd);
    }

    /** '급여표 따름' 임금 이력 전부(사원 포함). */
    public List<Follower> followers(String enterCd) {
        return jdbc.query("SELECT w.wage_id, w.emp_id, e.emp_no, e.emp_name, w.wage_type, w.job_grade_code, w.step,"
                + " w.effective_from, w.effective_to FROM pay_emp_wage w JOIN employee e ON e.enter_cd = w.enter_cd"
                + " AND e.emp_id = w.emp_id WHERE w.enter_cd = ? AND w.follow_table_yn = 'Y' ORDER BY e.emp_no",
                (rs, n) -> new Follower(rs.getLong(1), rs.getLong(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getInt(7), day(rs, 8), day(rs, 9)), enterCd);
    }

    /** 같은 법인의 급여표 변경을 줄 세운다(기간 겹침 검사가 동시에 통과하지 않게). */
    public void lock(String enterCd) {
        jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE enter_cd = ? FOR UPDATE", String.class, enterCd);
    }

    public long insertVersion(String enterCd, LocalDate from, String note, String actor) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("INSERT INTO pay_salary_table (enter_cd, effective_from,"
                    + " effective_to, note, created_by) VALUES (?, ?, NULL, ?, ?)", new String[] {"table_id"});
            ps.setString(1, enterCd);
            ps.setDate(2, Date.valueOf(from));
            ps.setString(3, note);
            ps.setString(4, actor);
            return ps;
        }, keys);
        Number key = keys.getKey();
        if (key == null) {
            throw new IllegalStateException("급여표 버전 번호를 받지 못했어요");
        }
        return key.longValue();
    }

    public void insertCells(String enterCd, long tableId, LocalDate from, List<Cell> cells) {
        jdbc.batchUpdate("INSERT INTO pay_salary_table_amount (enter_cd, table_id, effective_from, job_grade_code,"
                + " step, amount) VALUES (?, ?, ?, ?, ?, ?)", cells, cells.size(), (ps, c) -> {
                    ps.setString(1, enterCd);
                    ps.setLong(2, tableId);
                    ps.setDate(3, Date.valueOf(from));
                    ps.setString(4, c.jobGradeCode());
                    ps.setInt(5, c.step());
                    ps.setLong(6, c.amount());
                });
    }

    public int updateTo(String enterCd, long tableId, LocalDate to, String actor) {
        return jdbc.update("UPDATE pay_salary_table SET effective_to = ?, updated_by = ?, updated_at = SYSTIMESTAMP"
                + " WHERE enter_cd = ? AND table_id = ?", ps -> {
                    if (to == null) {
                        ps.setNull(1, Types.DATE);
                    } else {
                        ps.setDate(1, Date.valueOf(to));
                    }
                    ps.setString(2, actor);
                    ps.setString(3, enterCd);
                    ps.setLong(4, tableId);
                });
    }

    public int delete(String enterCd, long tableId) {
        return jdbc.update("DELETE FROM pay_salary_table WHERE enter_cd = ? AND table_id = ?", enterCd, tableId);
    }

    private static Version version(ResultSet rs, int n) throws SQLException {
        return new Version(rs.getLong(1), day(rs, 2), day(rs, 3), rs.getString(4), rs.getInt(5));
    }

    private static LocalDate day(ResultSet rs, int i) throws SQLException {
        Date d = rs.getDate(i);
        return d == null ? null : d.toLocalDate();
    }
}
