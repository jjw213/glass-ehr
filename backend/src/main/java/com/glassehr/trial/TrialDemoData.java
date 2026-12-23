package com.glassehr.trial;

import com.glassehr.code.CodeGroups;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 체험 고객사의 데모 데이터(#178): 예시 조직·사원·출퇴근 기록. 이름·주소는 모두 "(예시)"·가상 값이다(실존 인물 아님).
 * 주민등록번호 등 고유식별정보는 넣지 않는다. 넣은 부서·사원은 trial_demo_row 에 적어 두고 "데모 데이터 지우기"는 그 행만 지운다.
 *
 * <p>공통코드(직급·직책 등)는 복사해 온 기준 데이터에 있을 때만 채운다(없으면 비움). 고용형태는 필수라 REGULAR 를 쓴다.
 * 사번은 법인 사번 규칙(사업장-입사연도-순번)을 따르고 사번 순번(emp_no_seq)도 맞춰 두어, 체험 중 새로 등록하는 사원 사번과 겹치지 않게 한다.
 */
@Component
public class TrialDemoData {

    static final String CREATED_BY = "trial-demo";

    private record Dept(String code, String name, int sort) {
    }

    private record Emp(String name, String gender, LocalDate birth, String job, String family, String dept,
            LocalDate hire, String grade, String title) {
    }

    private static final List<Dept> DEPTS = List.of(
            new Dept("DEMO_MGMT", "경영지원팀(예시)", 10),
            new Dept("DEMO_DEV", "개발팀(예시)", 20),
            new Dept("DEMO_SALES", "영업팀(예시)", 30));

    private static final List<Emp> EMPS = List.of(
            new Emp("예시사원01", "F", LocalDate.of(1985, 3, 14), "인사·총무 총괄", "MANAGEMENT", "DEMO_MGMT",
                    LocalDate.of(2022, 1, 3), "MANAGER", "TEAM_LEADER"),
            new Emp("예시사원02", "M", LocalDate.of(1992, 7, 21), "급여·회계 실무", "MANAGEMENT", "DEMO_MGMT",
                    LocalDate.of(2023, 3, 2), "STAFF", "MEMBER"),
            new Emp("예시사원03", "M", LocalDate.of(1988, 11, 2), "개발 리드", "ENGINEERING", "DEMO_DEV",
                    LocalDate.of(2022, 4, 1), "MANAGER", "TEAM_LEADER"),
            new Emp("예시사원04", "F", LocalDate.of(1995, 5, 9), "백엔드 개발", "ENGINEERING", "DEMO_DEV",
                    LocalDate.of(2023, 7, 3), "STAFF", "MEMBER"),
            new Emp("예시사원05", "M", LocalDate.of(1997, 9, 30), "프론트엔드 개발", "ENGINEERING", "DEMO_DEV",
                    LocalDate.of(2024, 2, 5), "STAFF", "MEMBER"),
            new Emp("예시사원06", "F", LocalDate.of(1990, 1, 17), "영업 관리", "SALES", "DEMO_SALES",
                    LocalDate.of(2022, 9, 1), "MANAGER", "TEAM_LEADER"),
            new Emp("예시사원07", "M", LocalDate.of(1998, 4, 25), "법인 영업", "SALES", "DEMO_SALES",
                    LocalDate.of(2024, 6, 3), "STAFF", "MEMBER"));

    /** 출퇴근 예시를 넣을 최근 평일 수. */
    static final int PUNCH_DAYS = 5;

    private final JdbcTemplate jdbc;

    public TrialDemoData(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 새 체험 법인에 데모 데이터를 넣는다. 호출하는 쪽 트랜잭션 안에서 돈다. 넣은 사원 수를 돌려준다. */
    public int load(String enterCd, LocalDate today) {
        List<String> sites = jdbc.queryForList("SELECT site_code FROM biz_site WHERE enter_cd = ? AND use_yn = 'Y'"
                + " ORDER BY site_code", String.class, enterCd);
        if (sites.isEmpty()) {
            throw new IllegalStateException("기준 법인에 사용 중 사업장이 없어 데모 사원을 넣을 수 없어요");
        }
        String site = sites.get(0);
        Date from = Date.valueOf(LocalDate.of(2022, 1, 1));
        for (Dept d : DEPTS) {
            jdbc.update("INSERT INTO org_dept (enter_cd, dept_code, valid_from) VALUES (?, ?, ?)", enterCd, d.code(), from);
            long id = deptId(enterCd, d.code());
            jdbc.update("INSERT INTO org_dept_hist (enter_cd, dept_id, valid_from, dept_name, parent_dept_id, sort_order,"
                    + " change_type) VALUES (?, ?, ?, ?, NULL, ?, 'CREATE')", enterCd, id, from, d.name(), d.sort());
            track(enterCd, "DEPT", id);
        }
        List<LocalDate> days = recentWeekdays(today, PUNCH_DAYS);
        java.util.Map<Integer, Integer> seqByYear = new java.util.TreeMap<>();
        int n = 0;
        for (Emp e : EMPS) {
            int year = e.hire().getYear();
            int seq = seqByYear.merge(year, 1, Integer::sum);
            String empNo = site + "-" + year + "-" + String.format("%03d", seq);
            jdbc.update("INSERT INTO employee (enter_cd, emp_no, site_code, emp_name, gender, birth_date, address,"
                    + " job_description, job_family_code, hire_date, employment_type_code, weekly_contract_minutes,"
                    + " work_location_code, current_dept_id, job_grade_code, job_title_code)"
                    + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'REGULAR', 2400, ?, ?, ?, ?)",
                    enterCd, empNo, site, e.name(), e.gender(), Date.valueOf(e.birth()), "가상시 예시구 샘플로 " + (n + 1),
                    e.job(), code(enterCd, CodeGroups.JOB_FAMILY, e.family()), Date.valueOf(e.hire()),
                    code(enterCd, CodeGroups.WORK_LOCATION, "HQ"), deptId(enterCd, e.dept()),
                    code(enterCd, CodeGroups.JOB_GRADE, e.grade()), code(enterCd, CodeGroups.JOB_TITLE, e.title()));
            long empId = jdbc.queryForObject("SELECT emp_id FROM employee WHERE enter_cd = ? AND emp_no = ?", Long.class,
                    enterCd, empNo);
            track(enterCd, "EMP", empId);
            for (LocalDate day : days) {
                punch(enterCd, empId, "IN", day, day.atTime(8, 50 + (n % 10)));
                punch(enterCd, empId, "OUT", day, day.atTime(18, n % 30));
            }
            n++;
        }
        for (var y : seqByYear.entrySet()) {
            jdbc.update("INSERT INTO emp_no_seq (enter_cd, site_code, hire_year, last_seq) VALUES (?, ?, ?, ?)",
                    enterCd, site, y.getKey(), y.getValue());
        }
        return n;
    }

    /**
     * 고객사 법인의 데모 데이터(trial_demo_row 에 적힌 부서·사원과 그 사원의 출퇴근·일별 근태)를 지운다. 지운 사원 수.
     * 체험 중 데모 사원·부서를 다른 데이터(발령·결재·계정 연결 등)가 쓰고 있으면 DB 제약으로 실패하고, 호출한 트랜잭션이 전부 되돌린다.
     */
    public int clear(String tenantId) {
        List<String> enters = jdbc.queryForList("SELECT enter_cd FROM enter_company WHERE tenant_id = ?", String.class,
                tenantId);
        int removed = 0;
        for (String enterCd : enters) {
            List<Long> emps = ids(enterCd, "EMP");
            for (Long empId : emps) {
                jdbc.update("DELETE FROM attendance_daily_summary WHERE enter_cd = ? AND emp_id = ?", enterCd, empId);
                jdbc.update("DELETE FROM attendance_punch WHERE enter_cd = ? AND emp_id = ?", enterCd, empId);
                // #346 매일 연차 배치가 남긴 반영 결과(근무유형 없는 데모 사원은 보류). 업무 데이터가 아니라 함께 지운다.
                jdbc.update("DELETE FROM annual_leave_sync_result WHERE enter_cd = ? AND emp_id = ?", enterCd, empId);
                removed += jdbc.update("DELETE FROM employee WHERE enter_cd = ? AND emp_id = ?", enterCd, empId);
            }
            for (Long deptId : ids(enterCd, "DEPT")) {
                jdbc.update("DELETE FROM org_dept_hist WHERE enter_cd = ? AND dept_id = ?", enterCd, deptId);
                jdbc.update("DELETE FROM org_dept WHERE enter_cd = ? AND dept_id = ?", enterCd, deptId);
            }
            jdbc.update("DELETE FROM trial_demo_row WHERE enter_cd = ?", enterCd);
        }
        return removed;
    }

    /** 고객사에 지울 데모 데이터가 남아 있는가. */
    public boolean present(String tenantId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM trial_demo_row r JOIN enter_company c ON c.enter_cd = r.enter_cd"
                + " WHERE c.tenant_id = ?", Integer.class, tenantId);
        return n != null && n > 0;
    }

    /** today 전(오늘 제외)의 최근 평일 count 개, 오래된 날부터. */
    static List<LocalDate> recentWeekdays(LocalDate today, int count) {
        List<LocalDate> out = new ArrayList<>();
        LocalDate d = today.minusDays(1);
        while (out.size() < count) {
            if (d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY) {
                out.add(0, d);
            }
            d = d.minusDays(1);
        }
        return out;
    }

    private List<Long> ids(String enterCd, String kind) {
        return jdbc.queryForList("SELECT row_id FROM trial_demo_row WHERE enter_cd = ? AND row_kind = ?", Long.class,
                enterCd, kind);
    }

    private long deptId(String enterCd, String code) {
        return jdbc.queryForObject("SELECT dept_id FROM org_dept WHERE enter_cd = ? AND dept_code = ?", Long.class,
                enterCd, code);
    }

    private void track(String enterCd, String kind, long id) {
        jdbc.update("INSERT INTO trial_demo_row (enter_cd, row_kind, row_id) VALUES (?, ?, ?)", enterCd, kind, id);
    }

    /** 법인 공통코드에 있으면 그 코드, 없으면 null. */
    private String code(String enterCd, String group, String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM common_code WHERE enter_cd = ? AND group_code = ? AND code = ?",
                Integer.class, enterCd, group, code);
        return n != null && n > 0 ? code : null;
    }

    private void punch(String enterCd, long empId, String type, LocalDate day, java.time.LocalDateTime at) {
        jdbc.update("INSERT INTO attendance_punch (enter_cd, emp_id, punch_type, punched_at, work_date, source, created_by)"
                + " VALUES (?, ?, ?, ?, ?, 'WEB', ?)", enterCd, empId, type, Timestamp.valueOf(at), Date.valueOf(day),
                CREATED_BY);
    }
}
