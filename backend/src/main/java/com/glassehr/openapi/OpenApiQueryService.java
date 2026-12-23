package com.glassehr.openapi;

import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Open API 읽기 조회(#203). 법인 조건은 키의 법인({@link ApiKeyPrincipal#enterCd()})만 쓴다.
 * 변경분(updatedSince)은 행의 변경 시각이 그 시각보다 뒤인 것만, 정렬은 변경 시각·ID 순(이어 받기에 안정적).
 * 시각은 서울 시간(DB 의 TIMESTAMP 는 서울 기준 LocalDateTime 으로 저장된다).
 *
 * <p>사원은 개인정보를 최소로만 내준다: 주민등록번호·연락처·주소·생년월일·성별·이력·메모는 어떤 범위로도 내주지 않는다
 * (개인정보 보호법 제3조 최소 처리 원칙, 제24조 고유식별정보).
 */
@Service
public class OpenApiQueryService {

    static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    public static final int DEFAULT_SIZE = 100;
    public static final int MAX_SIZE = 500;

    private final JdbcTemplate jdbc;

    public OpenApiQueryService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 한 쪽. hasNext 면 page + 1 로 다음 쪽을 부른다. */
    public record Page<T>(List<T> items, int page, int size, boolean hasNext) {
    }

    public record EmployeeItem(long empId, String empNo, String name, Long deptId, String jobGradeCode,
            String jobTitleCode, String employmentTypeCode, LocalDate hireDate, LocalDate retireDate,
            OffsetDateTime updatedAt) {
    }

    public record DepartmentItem(long deptId, String deptCode, String name, Long parentDeptId, int sortOrder,
            LocalDate validFrom, LocalDate validTo, OffsetDateTime updatedAt) {
    }

    /** 사원 한 명의 한 달 근태 집계(분 단위 정수). workDays: 근로시간이 있는 날 수. */
    public record AttendanceMonthItem(long empId, String empNo, String month, int workDays, long workedMinutes,
            long regularMinutes, long extraMinutes, long overtimeMinutes, long nightMinutes, long holidayMinutes,
            long holidayExcessMinutes, long leaveMinutes, OffsetDateTime updatedAt) {
    }

    public static class BadQueryException extends RuntimeException {
        public BadQueryException(String message) {
            super(message);
        }
    }

    @Transactional(readOnly = true)
    public Page<EmployeeItem> employees(ApiKeyPrincipal key, OffsetDateTime updatedSince, int page, int size) {
        checkPage(page, size);
        List<Object> args = new ArrayList<>();
        args.add(key.enterCd());
        String since = sinceClause("e.updated_at", updatedSince, args);
        return page(jdbc.query("SELECT e.emp_id, e.emp_no, e.emp_name, e.current_dept_id, e.job_grade_code,"
                + " e.job_title_code, e.employment_type_code, e.hire_date, e.retire_date, e.updated_at"
                + " FROM employee e WHERE e.enter_cd = ?" + since
                + " ORDER BY e.updated_at, e.emp_id OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",
                (rs, i) -> new EmployeeItem(rs.getLong(1), rs.getString(2), rs.getString(3), longOrNull(rs, 4),
                        rs.getString(5), rs.getString(6), rs.getString(7), date(rs, 8), date(rs, 9), time(rs, 10)),
                withPage(args, page, size)), page, size);
    }

    /** 부서마다 오늘(서울) 기준 이력 한 행(오늘 시작 전이면 가장 이른 이력). 폐지 부서도 validTo 와 함께 나온다. */
    @Transactional(readOnly = true)
    public Page<DepartmentItem> departments(ApiKeyPrincipal key, OffsetDateTime updatedSince, int page, int size) {
        checkPage(page, size);
        List<Object> args = new ArrayList<>();
        args.add(Date.valueOf(LocalDate.now(SEOUL)));
        args.add(key.enterCd());
        String since = sinceClause("x.changed_at", updatedSince, args);
        RowMapper<DepartmentItem> mapper = (rs, i) -> new DepartmentItem(rs.getLong(1), rs.getString(2),
                rs.getString(3), longOrNull(rs, 4), rs.getInt(5), date(rs, 6), date(rs, 7), time(rs, 8));
        return page(jdbc.query("SELECT x.dept_id, x.dept_code, x.dept_name, x.parent_dept_id, x.sort_order, x.valid_from,"
                + " x.valid_to, x.changed_at FROM ("
                + "   SELECT d.dept_id, d.dept_code, h.dept_name, h.parent_dept_id, h.sort_order, d.valid_from, d.valid_to,"
                + "          GREATEST(d.updated_at, h.created_at,"
                + "            CASE WHEN h.valid_from <= ? THEN CAST(h.valid_from AS TIMESTAMP) ELSE h.created_at END) AS changed_at,"
                + "          ROW_NUMBER() OVER (PARTITION BY d.dept_id ORDER BY CASE WHEN h.valid_from <= ? THEN 0 ELSE 1 END,"
                + "            CASE WHEN h.valid_from <= ? THEN h.valid_from END DESC NULLS LAST, h.valid_from) AS rn"
                + "     FROM org_dept d JOIN org_dept_hist h ON h.enter_cd = d.enter_cd AND h.dept_id = d.dept_id"
                + "    WHERE d.enter_cd = ?) x WHERE x.rn = 1" + since
                + " ORDER BY x.changed_at, x.dept_id OFFSET ? ROWS FETCH NEXT ? ROWS ONLY", mapper,
                withPage(withToday(args, 3), page, size)), page, size);
    }

    /**
     * 사원별 한 달 근태 집계. 항목별 마지막 수정이 취소이면 계산값을 쓴다(#315).
     * 변경분은 재계산·수정·취소 중 마지막 시각 기준.
     */
    @Transactional(readOnly = true)
    public Page<AttendanceMonthItem> attendanceMonthly(ApiKeyPrincipal key, String month, OffsetDateTime updatedSince,
            int page, int size) {
        checkPage(page, size);
        YearMonth ym = parseMonth(month);
        List<Object> args = new ArrayList<>();
        args.add(key.enterCd());
        args.add(Date.valueOf(ym.atDay(1)));
        args.add(Date.valueOf(ym.plusMonths(1).atDay(1)));
        args.addAll(List.copyOf(args)); // 수정 이력과 일별 집계에 같은 법인·월 조건
        String having = "";
        if (updatedSince != null) {
            having = " HAVING MAX(s.changed_at) > ?";
            args.add(Timestamp.valueOf(seoul(updatedSince)));
        }
        String m = ym.toString();
        return page(jdbc.query("""
                WITH ranked AS (
                    SELECT emp_id, work_date, item, value_minutes, created_at,
                           ROW_NUMBER() OVER (PARTITION BY emp_id, work_date, item ORDER BY override_id DESC) rn
                      FROM work_summary_override
                     WHERE enter_cd = ? AND work_date >= ? AND work_date < ?
                ), edits AS (
                    SELECT emp_id, work_date, MAX(created_at) changed_at,
                           MAX(CASE WHEN item = 'WORKED' THEN value_minutes END) worked,
                           MAX(CASE WHEN item = 'REGULAR' THEN value_minutes END) regular,
                           MAX(CASE WHEN item = 'EXTRA' THEN value_minutes END) extra,
                           MAX(CASE WHEN item = 'OVERTIME' THEN value_minutes END) overtime,
                           MAX(CASE WHEN item = 'NIGHT' THEN value_minutes END) night,
                           MAX(CASE WHEN item = 'HOLIDAY' THEN value_minutes END) holiday,
                           MAX(CASE WHEN item = 'HOLIDAY_EXCESS' THEN value_minutes END) holiday_excess
                      FROM ranked WHERE rn = 1
                     GROUP BY emp_id, work_date
                ), daily AS (
                    SELECT d.enter_cd, d.emp_id, d.leave_minutes,
                           COALESCE(o.worked, d.worked_minutes) worked_minutes,
                           COALESCE(o.regular, d.regular_minutes) regular_minutes,
                           COALESCE(o.extra, d.extra_minutes) extra_minutes,
                           COALESCE(o.overtime, d.overtime_minutes) overtime_minutes,
                           COALESCE(o.night, d.night_minutes) night_minutes,
                           COALESCE(o.holiday, d.holiday_minutes) holiday_minutes,
                           COALESCE(o.holiday_excess, d.holiday_excess_minutes) holiday_excess_minutes,
                           GREATEST(d.calculated_at, COALESCE(o.changed_at, d.calculated_at)) changed_at
                      FROM attendance_daily_summary d
                      LEFT JOIN edits o ON o.emp_id = d.emp_id AND o.work_date = d.work_date
                     WHERE d.enter_cd = ? AND d.work_date >= ? AND d.work_date < ?
                )
                SELECT s.emp_id, e.emp_no, SUM(CASE WHEN s.worked_minutes > 0 THEN 1 ELSE 0 END),
                       SUM(s.worked_minutes), SUM(s.regular_minutes), SUM(s.extra_minutes),
                       SUM(s.overtime_minutes), SUM(s.night_minutes), SUM(s.holiday_minutes),
                       SUM(s.holiday_excess_minutes), SUM(s.leave_minutes), MAX(s.changed_at)
                  FROM daily s JOIN employee e ON e.enter_cd = s.enter_cd AND e.emp_id = s.emp_id
                 GROUP BY s.emp_id, e.emp_no
                """ + having + " ORDER BY MAX(s.changed_at), s.emp_id OFFSET ? ROWS FETCH NEXT ? ROWS ONLY",
                (rs, i) -> new AttendanceMonthItem(rs.getLong(1), rs.getString(2), m, rs.getInt(3), rs.getLong(4),
                        rs.getLong(5), rs.getLong(6), rs.getLong(7), rs.getLong(8), rs.getLong(9), rs.getLong(10),
                        rs.getLong(11), time(rs, 12)),
                withPage(args, page, size)), page, size);
    }

    static YearMonth parseMonth(String month) {
        try {
            return YearMonth.parse(month == null ? "" : month);
        } catch (java.time.format.DateTimeParseException e) {
            throw new BadQueryException("month 는 YYYY-MM 형식으로 보내 주세요");
        }
    }

    static void checkPage(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_SIZE) {
            throw new BadQueryException("page 는 0 이상, size 는 1~" + MAX_SIZE + " 로 보내 주세요");
        }
    }

    private static String sinceClause(String column, OffsetDateTime since, List<Object> args) {
        if (since == null) {
            return "";
        }
        args.add(Timestamp.valueOf(seoul(since)));
        return " AND " + column + " > ?";
    }

    /** departments 의 오늘 날짜 자리를 SQL의 개수만큼 넣는다. */
    private static List<Object> withToday(List<Object> args, int count) {
        List<Object> out = new ArrayList<>(args);
        for (int i = 1; i < count; i++) {
            out.add(1, args.get(0));
        }
        return out;
    }

    /** size + 1 행을 읽어 다음 쪽이 있는지 본다. */
    private static Object[] withPage(List<Object> args, int page, int size) {
        List<Object> out = new ArrayList<>(args);
        out.add((long) page * size);
        out.add(size + 1);
        return out.toArray();
    }

    private static <T> Page<T> page(List<T> rows, int page, int size) {
        boolean hasNext = rows.size() > size;
        return new Page<>(hasNext ? List.copyOf(rows.subList(0, size)) : List.copyOf(rows), page, size, hasNext);
    }

    private static LocalDateTime seoul(OffsetDateTime t) {
        return t.atZoneSameInstant(SEOUL).toLocalDateTime();
    }

    private static Long longOrNull(ResultSet rs, int col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    private static LocalDate date(ResultSet rs, int col) throws SQLException {
        Date d = rs.getDate(col);
        return d == null ? null : d.toLocalDate();
    }

    private static OffsetDateTime time(ResultSet rs, int col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toLocalDateTime().atZone(SEOUL).toOffsetDateTime();
    }
}
