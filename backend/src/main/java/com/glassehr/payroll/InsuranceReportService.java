package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.employee.EmployeeCsv;
import java.sql.Date;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** #503 발령·보수 이력을 조회할 때 후보를 구성한다. 담당자 확인만 저장하므로 재조회로 결과가 덮이지 않는다. */
@Service
public class InsuranceReportService {
    public record Key(long empId, String kind, long sourceId, String insurance) {}
    public record Review(Key key, String status, LocalDate reportDate, String receipt, String reportCase, Integer employeeCount) {
        public Review(Key key, String status, LocalDate reportDate, String receipt) {
            this(key, status, reportDate, receipt, null, null);
        }
    }
    public record Item(Key key, String empNo, String empName, String site, String siteName, LocalDate occurred,
            Long amount, String unit, String qualification, String missing, LocalDate deadline,
            String status, LocalDate reportDate, String receipt, String reportCase, Integer employeeCount,
            Map<String, String> choices, String target, String required, Long base) {}

    private static final Map<String, String> TYPES = Map.of("HIRE", "취득", "RETIREMENT", "상실",
            "LEAVE", "휴직", "RETURN", "복직", "WAGE", "보수 변경", "BASE", "신고 기준 금액 변경");
    private static final Map<String, String> STATES = Map.of("PENDING", "대기", "MISSING", "정보 미비",
            "DONE", "완료", "EXCLUDED", "제외");
    private final JdbcTemplate jdbc;
    private final PayEmpInfoStore employees;
    private final InsuranceLeaveReportDeadline deadlines;

    private final InsuranceReportRules rules;

    public InsuranceReportService(JdbcTemplate jdbc, PayEmpInfoStore employees, InsuranceLeaveReportDeadline deadlines,
            InsuranceReportRules rules) {
        this.rules = rules;
        this.jdbc = jdbc;
        this.employees = employees;
        this.deadlines = deadlines;
    }

    // 휴직은 #493의 모드·수정 우선·취소 처리가 끝난 행만 사용한다. 최초 임금 등록과 같은 금액 갱신은 변경이 아니다.
    // 복직(RETURN)과 휴직 행 연결: 예정보다 일찍 복직하면 InsuranceLeaveService.endByReturn 이 ended_by_appt_id 를 남기고,
    // 예정대로 복직하면 종료일을 바꾸지 않아 연결 ID가 없다. 그래서 연결 ID가 없으면 '종료일 다음 날 = 복직일'인 행을 같은 휴직으로 본다.
    private static final String SQL = """
            WITH people AS (
                SELECT e.enter_cd, e.emp_id, e.emp_no, e.emp_name, e.site_code, b.site_name, e.retire_date,
                       CASE WHEN EXISTS (SELECT 1 FROM emp_rrn t WHERE t.enter_cd=e.enter_cd AND t.emp_id=e.emp_id)
                            THEN 1 ELSE 0 END has_rrn
                FROM employee e LEFT JOIN biz_site b ON b.enter_cd=e.enter_cd AND b.site_code=e.site_code
                WHERE e.enter_cd=? AND (?=0 OR e.emp_id=?)
            ), employee_wages AS (
                SELECT w.* FROM pay_emp_wage w JOIN people p ON p.enter_cd=w.enter_cd AND p.emp_id=w.emp_id
            ), applied_wages AS (
                SELECT emp_id,wage_id,effective_from,amount,wage_type FROM employee_wages WHERE follow_table_yn='N'
                UNION ALL
                -- 임금 시작일에는 기존 검토 키를 유지하고, 이후 버전 변경은 음수 버전 ID로 구분한다.
                SELECT w.emp_id, CASE WHEN t.effective_from>w.effective_from THEN -t.table_id ELSE w.wage_id END,
                       GREATEST(w.effective_from,t.effective_from),a.amount,w.wage_type
                FROM employee_wages w JOIN pay_salary_table t ON t.enter_cd=w.enter_cd
                    AND (w.effective_to IS NULL OR t.effective_from<=w.effective_to)
                    AND (t.effective_to IS NULL OR w.effective_from<=t.effective_to)
                JOIN pay_salary_table_amount a ON a.enter_cd=t.enter_cd AND a.table_id=t.table_id
                    AND a.job_grade_code=w.job_grade_code AND a.step=w.step
                WHERE w.follow_table_yn='Y'
            ), wages AS (
                SELECT w.*, LAG(w.amount) OVER (PARTITION BY w.emp_id ORDER BY w.effective_from) prev_amount,
                       LAG(w.wage_type) OVER (PARTITION BY w.emp_id ORDER BY w.effective_from) prev_unit
                FROM applied_wages w
            ), quals AS (
                SELECT q.*, LAG(q.base_amount) OVER (PARTITION BY q.emp_id,q.insurance ORDER BY q.effective_from) prev_base,
                       LAG(q.status) OVER (PARTITION BY q.emp_id,q.insurance ORDER BY q.effective_from) prev_status
                FROM pay_emp_insurance q JOIN people p ON p.enter_cd=q.enter_cd AND p.emp_id=q.emp_id
            ), events AS (
                SELECT a.emp_id, c.process_type kind, a.appt_id source_id, CASE WHEN c.process_type='RETIREMENT'
                       AND p.retire_date IN (a.effective_date,a.effective_date-1) THEN p.retire_date
                       ELSE a.effective_date END occurred,
                       NULL ins, NULL leave_date, NULL leave_status, NULL amount, NULL wage_unit
                FROM hr_appointment a JOIN people p ON p.enter_cd=a.enter_cd AND p.emp_id=a.emp_id
                JOIN common_code c ON c.enter_cd=a.enter_cd AND c.group_code='APPOINTMENT_TYPE' AND c.code=a.appt_type_code
                WHERE a.confirmed_yn='Y' AND c.process_type IN ('HIRE','RETIREMENT','RETURN')
                AND NOT EXISTS (SELECT 1 FROM hr_appointment_cancel x JOIN hr_appointment y
                    ON y.enter_cd=x.enter_cd AND y.appt_id=x.cancel_appt_id
                    WHERE x.enter_cd=a.enter_cd AND y.confirmed_yn='Y'
                    AND a.appt_id IN (x.cancel_appt_id,x.original_appt_id))
                UNION ALL
                SELECT l.emp_id,'LEAVE',l.leave_id,l.start_date,l.insurance,l.report_date,l.status,NULL,NULL
                FROM pay_insurance_leave l JOIN people p ON p.enter_cd=l.enter_cd AND p.emp_id=l.emp_id
                WHERE l.status <> 'CANCELLED'
                UNION ALL
                SELECT emp_id,'WAGE',wage_id,effective_from,NULL,NULL,NULL,amount,wage_type FROM wages
                WHERE amount<>prev_amount OR wage_type<>prev_unit
                UNION ALL
                SELECT emp_id,'BASE',insurance_id,effective_from,insurance,NULL,NULL,base_amount,'BASE' FROM quals
                WHERE status='ACQUIRED' AND prev_status='ACQUIRED' AND base_amount<>prev_base
            ), kinds AS (
                SELECT ? insurance FROM dual UNION ALL SELECT ? FROM dual
                UNION ALL SELECT ? FROM dual UNION ALL SELECT ? FROM dual
            )
            SELECT p.emp_id,p.emp_no,p.emp_name,p.site_code,p.site_name,v.kind,v.source_id,v.occurred,k.insurance,
                   v.amount,v.wage_unit,v.leave_date,v.leave_status,q.status qualification,r.report_status,r.report_date,r.receipt,
                   r.report_case,r.employee_count,p.has_rrn,
                   CASE WHEN v.kind='BASE' THEN q.prev_base ELSE q.base_amount END base,
                   CASE WHEN v.kind='RETURN' AND EXISTS (SELECT 1 FROM pay_insurance_leave l
                       WHERE l.enter_cd=p.enter_cd AND l.emp_id=v.emp_id AND l.insurance=k.insurance
                       AND (l.ended_by_appt_id=v.source_id OR l.ended_by_appt_id IS NULL AND l.end_date=v.occurred-1)
                       AND l.status='ACTIVE' AND l.report_date IS NOT NULL
                       AND l.edited_yn='N' AND l.planned_end_date=l.end_date) THEN 1 ELSE 0 END as_planned,
                   CASE WHEN v.kind='RETURN' AND EXISTS (SELECT 1 FROM pay_insurance_leave l
                       WHERE l.enter_cd=p.enter_cd AND l.emp_id=v.emp_id AND l.insurance=k.insurance
                       AND (l.ended_by_appt_id=v.source_id OR l.ended_by_appt_id IS NULL AND l.end_date=v.occurred-1)
                       AND l.status='ACTIVE' AND l.report_date IS NOT NULL)
                       THEN 1 ELSE 0 END reported_leave
            FROM events v JOIN people p ON p.emp_id=v.emp_id
            JOIN kinds k ON (v.ins IS NULL OR v.ins=k.insurance)
            LEFT JOIN quals q ON q.emp_id=v.emp_id AND q.insurance=k.insurance AND q.effective_from<=v.occurred
                AND (q.effective_to IS NULL OR q.effective_to>=v.occurred)
            LEFT JOIN pay_insurance_report r ON r.enter_cd=p.enter_cd AND r.emp_id=p.emp_id
                AND r.source_kind=v.kind AND r.source_id=v.source_id AND r.insurance=k.insurance
            """;

    @Transactional(readOnly = true)
    public List<Item> list(AuthUser user, String insurance, String site, String type) {
        return query(user.enterCd(), null, insurance, site, type);
    }

    private List<Item> query(String company, Key key, String insurance, String site, String type) {
        long emp = key == null ? 0 : key.empId();
        var args = new java.util.ArrayList<Object>(List.of(company, emp, emp));
        args.addAll(InsuranceLeaveService.INSURANCES);
        String sql = SQL + " WHERE 1=1";
        if (key != null) {
            sql += " AND v.source_id=?";
            args.add(key.sourceId());
        }
        if (insurance != null) {
            sql += " AND k.insurance=?";
            args.add(insurance);
        }
        if (site != null) {
            sql += " AND p.site_code=?";
            args.add(site);
        }
        if (type != null) {
            sql += " AND v.kind=?";
            args.add(type);
        }
        return jdbc.query(sql + " ORDER BY v.occurred DESC,p.emp_no,v.kind,k.insurance", (rs, n) -> {
            Key id = new Key(rs.getLong("emp_id"), rs.getString("kind"), rs.getLong("source_id"), rs.getString("insurance"));
            boolean leave = "LEAVE".equals(id.kind());
            LocalDate day = rs.getDate("occurred").toLocalDate();
            Date saved = rs.getDate("report_date");
            Date reported = leave ? rs.getDate("leave_date") : saved;
            boolean changed = !Objects.equals(saved, reported);
            String qualification = rs.getString("qualification");
            Map<String, String> choices = InsuranceReportRules.choices(id);
            String fact = rs.getString("report_case");
            Integer count = rs.getObject("employee_count") == null ? null : rs.getInt("employee_count");
            Long base = rs.getObject("base") == null ? null : rs.getLong("base");
            Long amount = rs.getObject("amount") == null ? null : rs.getLong("amount");
            String unit = rs.getString("wage_unit");
            String missing = "PROPOSED".equals(rs.getString("leave_status")) ? "휴직 제안 확인" : null;
            InsuranceReportRules.Assessment result;
            if (leave) {
                result = new InsuranceReportRules.Assessment(null, null, deadlines.deadline(company, id.insurance(), day)
                        .orElse(null), null);
            } else {
                String condition = fact;
                if (condition == null) {
                    if ("HIRE".equals(id.kind()) && "EXEMPT".equals(qualification) && choices.containsKey("EXEMPT"))
                        condition = "EXEMPT";
                    else if ("RETURN".equals(id.kind())) {
                        if ("NATIONAL_PENSION".equals(id.insurance()) && rs.getBoolean("reported_leave")) condition = "NORMAL";
                        if (("EMPLOYMENT".equals(id.insurance()) || "INDUSTRIAL_ACCIDENT".equals(id.insurance()))
                                && rs.getBoolean("as_planned")) condition = "UNCHANGED";
                    } else if ("RETIREMENT".equals(id.kind()) && !"EXEMPT".equals(qualification)
                            || "HIRE".equals(id.kind()) && "ACQUIRED".equals(qualification) && !"HEALTH".equals(id.insurance()))
                        condition = "NORMAL";
                }
                day = InsuranceReportRules.occurred(id, day, condition);
                Long income = "MONTHLY".equals(unit) || "BASE".equals(unit) ? amount : null;
                result = rules.assess(company, id, day, condition, count, base, income);
                if (!"비대상".equals(result.target())) {
                    var checks = new java.util.ArrayList<String>();
                    if (result.note() != null) checks.add(result.note());
                    if (qualification == null) checks.add("보험 자격 이력");
                    if (!rs.getBoolean("has_rrn")) checks.add("주민등록번호 미등록");
                    if ("HIRE".equals(id.kind()) && base == null) checks.add("신고 기준 금액");
                    if (!checks.isEmpty()) missing = String.join(" · ", checks);
                }
            }
            String status = changed ? null : rs.getString("report_status");
            if (status == null) status = reported != null ? "DONE" : missing == null ? "PENDING" : "MISSING";
            return new Item(id, rs.getString("emp_no"), rs.getString("emp_name"), rs.getString("site_code"),
                    rs.getString("site_name"), day, amount, unit, qualification, missing, result.deadline(),
                    status, reported == null ? null : reported.toLocalDate(), changed ? null : rs.getString("receipt"),
                    fact, count, choices, result.target(), result.required(), base);
        }, args.toArray());
    }

    static void validate(Review r) {
        if (r == null || r.key() == null || r.key().empId() <= 0 || r.key().sourceId() == 0
                || (r.key().sourceId() < 0 && !"WAGE".equals(r.key().kind()))
                || r.key().kind() == null || !TYPES.containsKey(r.key().kind()) || r.key().insurance() == null
                || !InsuranceLeaveService.INSURANCES.contains(r.key().insurance())
                || r.status() == null || !STATES.containsKey(r.status())) {
            throw PayrollInputException.badRequest("신고 대상과 상태를 확인해 주세요");
        }
        if (r.reportCase() != null && !InsuranceReportRules.choices(r.key()).containsKey(r.reportCase())
                || r.employeeCount() != null && (r.employeeCount() <= 0 || r.employeeCount() > 999999999
                || !"HEALTH".equals(r.key().insurance()) || !List.of("WAGE", "BASE").contains(r.key().kind()))) {
            throw PayrollInputException.badRequest("신고 조건과 상시근로자 수를 확인해 주세요");
        }
        if ("DONE".equals(r.status()) && r.reportDate() == null) {
            throw PayrollInputException.badRequest("완료하려면 신고일을 입력해 주세요");
        }
        if (r.receipt() != null && r.receipt().length() > 200) {
            throw PayrollInputException.badRequest("접수 결과는 200자까지 입력해 주세요");
        }
    }

    @Transactional
    public void save(AuthUser user, Review review) {
        validate(review);
        Key k = review.key();
        String company = user.enterCd();
        employees.lockEmployee(company, k.empId());
        Item item = query(company, k, k.insurance(), null, k.kind()).stream().findFirst()
                .orElseThrow(() -> PayrollInputException.notFound("신고 후보를 찾을 수 없어요"));
        var date = new SqlParameterValue(Types.DATE, review.reportDate() == null ? null : Date.valueOf(review.reportDate()));
        var receipt = new SqlParameterValue(Types.VARCHAR, review.receipt());
        if ("LEAVE".equals(k.kind()) && !Objects.equals(item.reportDate(), review.reportDate())) {
            jdbc.update("""
                    UPDATE pay_insurance_leave SET report_date=?, updated_by=?, updated_at=SYSTIMESTAMP
                    WHERE enter_cd=? AND emp_id=? AND leave_id=? AND insurance=?
                    """, date, user.loginId(), company, k.empId(), k.sourceId(), k.insurance());
        }
        var fact = new SqlParameterValue(Types.VARCHAR, review.reportCase());
        var count = new SqlParameterValue(Types.NUMERIC, review.employeeCount());
        jdbc.update("""
                MERGE INTO pay_insurance_report r
                USING (SELECT ? enter_cd, ? emp_id, ? source_kind, ? source_id, ? insurance FROM dual) s
                ON (r.enter_cd=s.enter_cd AND r.emp_id=s.emp_id AND r.source_kind=s.source_kind
                    AND r.source_id=s.source_id AND r.insurance=s.insurance)
                WHEN MATCHED THEN UPDATE SET report_status=?,report_date=?,receipt=?,report_case=?,employee_count=?,updated_by=?,updated_at=SYSTIMESTAMP
                WHEN NOT MATCHED THEN INSERT (enter_cd,emp_id,source_kind,source_id,insurance,report_status,report_date,receipt,report_case,employee_count,updated_by)
                    VALUES (s.enter_cd,s.emp_id,s.source_kind,s.source_id,s.insurance,?,?,?,?,?,?)
                """, company, k.empId(), k.kind(), k.sourceId(), k.insurance(),
                review.status(), date, receipt, fact, count, user.loginId(),
                review.status(), date, receipt, fact, count, user.loginId());
    }

    static String csv(List<Item> items) {
        StringBuilder out = new StringBuilder("\uFEFF사번,이름,사업장,보험,유형,발생일,금액,단위,자격,신고 대상,필수 항목,확인 사항,신고 기한,상태,신고일,접수 결과\r\n");
        for (Item i : items) {
            out.append(Stream.of(i.empNo(), i.empName(), i.site(), i.key().insurance(), TYPES.get(i.key().kind()),
                    i.occurred(), i.amount(), i.unit(), i.qualification(), i.target(), i.required(), i.missing(), i.deadline(), STATES.get(i.status()),
                    i.reportDate(), i.receipt()).map(v -> EmployeeCsv.cell(Objects.toString(v, "")))
                    .collect(Collectors.joining(","))).append("\r\n");
        }
        return out.toString();
    }
}
