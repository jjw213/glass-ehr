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
    public record Review(Key key, String status, LocalDate reportDate, String receipt) {}
    public record Item(Key key, String empNo, String empName, String site, String siteName, LocalDate occurred,
            Long amount, String unit, String qualification, String missing, LocalDate deadline,
            String status, LocalDate reportDate, String receipt) {}

    private static final Map<String, String> TYPES = Map.of("HIRE", "취득", "RETIREMENT", "상실",
            "LEAVE", "휴직", "RETURN", "복직", "WAGE", "보수 변경", "BASE", "신고 기준 금액 변경");
    private static final Map<String, String> STATES = Map.of("PENDING", "대기", "MISSING", "정보 미비",
            "DONE", "완료", "EXCLUDED", "제외");
    private final JdbcTemplate jdbc;
    private final PayEmpInfoStore employees;
    private final InsuranceLeaveReportDeadline deadlines;

    public InsuranceReportService(JdbcTemplate jdbc, PayEmpInfoStore employees, InsuranceLeaveReportDeadline deadlines) {
        this.jdbc = jdbc;
        this.employees = employees;
        this.deadlines = deadlines;
    }

    // 휴직은 #493의 모드·수정 우선·취소 처리가 끝난 행만 사용한다. 최초 임금 등록과 같은 금액 갱신은 변경이 아니다.
    private static final String SQL = """
            WITH people AS (
                SELECT e.enter_cd, e.emp_id, e.emp_no, e.emp_name, e.site_code, b.site_name
                FROM employee e LEFT JOIN biz_site b ON b.enter_cd=e.enter_cd AND b.site_code=e.site_code
                WHERE e.enter_cd=? AND (?=0 OR e.emp_id=?)
            ), wages AS (
                SELECT w.*, LAG(w.amount) OVER (PARTITION BY w.emp_id ORDER BY w.effective_from) prev_amount,
                       LAG(w.wage_type) OVER (PARTITION BY w.emp_id ORDER BY w.effective_from) prev_unit
                FROM pay_emp_wage w JOIN people p ON p.enter_cd=w.enter_cd AND p.emp_id=w.emp_id
            ), quals AS (
                SELECT q.*, LAG(q.base_amount) OVER (PARTITION BY q.emp_id,q.insurance ORDER BY q.effective_from) prev_base,
                       LAG(q.status) OVER (PARTITION BY q.emp_id,q.insurance ORDER BY q.effective_from) prev_status
                FROM pay_emp_insurance q JOIN people p ON p.enter_cd=q.enter_cd AND p.emp_id=q.emp_id
            ), events AS (
                SELECT a.emp_id, c.process_type kind, a.appt_id source_id, a.effective_date occurred,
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
                   v.amount,v.wage_unit,v.leave_date,v.leave_status,q.status qualification,r.report_status,r.report_date,r.receipt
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
            String missing = "PROPOSED".equals(rs.getString("leave_status")) ? "휴직 제안 확인"
                    : !leave && qualification == null ? "보험 자격 이력" : null;
            String status = changed ? null : rs.getString("report_status");
            if (status == null) status = reported != null ? "DONE" : missing == null ? "PENDING" : "MISSING";
            return new Item(id, rs.getString("emp_no"), rs.getString("emp_name"), rs.getString("site_code"),
                    rs.getString("site_name"), day, rs.getObject("amount") == null ? null : rs.getLong("amount"),
                    rs.getString("wage_unit"), qualification, missing,
                    leave ? deadlines.deadline(company, id.insurance(), day).orElse(null) : null,
                    status, reported == null ? null : reported.toLocalDate(), changed ? null : rs.getString("receipt"));
        }, args.toArray());
    }

    static void validate(Review r) {
        if (r == null || r.key() == null || r.key().empId() <= 0 || r.key().sourceId() <= 0
                || r.key().kind() == null || !TYPES.containsKey(r.key().kind()) || r.key().insurance() == null
                || !InsuranceLeaveService.INSURANCES.contains(r.key().insurance())
                || r.status() == null || !STATES.containsKey(r.status())) {
            throw PayrollInputException.badRequest("신고 대상과 상태를 확인해 주세요");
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
        jdbc.update("""
                MERGE INTO pay_insurance_report r
                USING (SELECT ? enter_cd, ? emp_id, ? source_kind, ? source_id, ? insurance FROM dual) s
                ON (r.enter_cd=s.enter_cd AND r.emp_id=s.emp_id AND r.source_kind=s.source_kind
                    AND r.source_id=s.source_id AND r.insurance=s.insurance)
                WHEN MATCHED THEN UPDATE SET report_status=?,report_date=?,receipt=?,updated_by=?,updated_at=SYSTIMESTAMP
                WHEN NOT MATCHED THEN INSERT (enter_cd,emp_id,source_kind,source_id,insurance,report_status,report_date,receipt,updated_by)
                    VALUES (s.enter_cd,s.emp_id,s.source_kind,s.source_id,s.insurance,?,?,?,?)
                """, company, k.empId(), k.kind(), k.sourceId(), k.insurance(),
                review.status(), date, receipt, user.loginId(),
                review.status(), date, receipt, user.loginId());
    }

    static String csv(List<Item> items) {
        StringBuilder out = new StringBuilder("\uFEFF사번,이름,사업장,보험,유형,발생일,금액,단위,자격,확인 사항,신고 기한,상태,신고일,접수 결과\r\n");
        for (Item i : items) {
            out.append(Stream.of(i.empNo(), i.empName(), i.site(), i.key().insurance(), TYPES.get(i.key().kind()),
                    i.occurred(), i.amount(), i.unit(), i.qualification(), i.missing(), i.deadline(), STATES.get(i.status()),
                    i.reportDate(), i.receipt()).map(v -> EmployeeCsv.cell(Objects.toString(v, "")))
                    .collect(Collectors.joining(","))).append("\r\n");
        }
        return out.toString();
    }
}
