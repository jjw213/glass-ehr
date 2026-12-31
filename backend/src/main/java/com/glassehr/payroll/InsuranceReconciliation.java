package com.glassehr.payroll;

import static com.glassehr.employee.EmployeeCsv.cell;

import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.InsuranceLedgerStore.EmpSum;
import com.glassehr.payroll.InsuranceLedgerStore.LeaveAmounts;
import com.glassehr.payroll.InsuranceLedgerStore.Member;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class InsuranceReconciliation {
    private final InsuranceLedgerStore ledger;
    private final InsuranceNoticeStore notices;
    private final PayEmpInfoStore info;
    private final SocialInsuranceAdminService admin;

    public InsuranceReconciliation(InsuranceLedgerStore ledger, InsuranceNoticeStore notices, PayEmpInfoStore info,
            SocialInsuranceAdminService admin) {
        this.ledger = ledger;
        this.notices = notices;
        this.info = info;
        this.admin = admin;
    }

    public record Review(long empId, String status, String memo) {}
    public record Row(Member member, Long noticeEmployee, Long noticeEmployer, long included, Long employee,
            Long employer, long settlement, LeaveAmounts leave, long employeeDiff, long employerDiff,
            boolean direct, boolean missingNotice, boolean missingPay, boolean changed, int directRuns,
            String status, String memo) {}
    private static final Map<String, String> STATES = Map.of("OPEN", "미처리", "CHECKING", "확인 중", "DONE", "완료");

    @Transactional(readOnly = true)
    public List<Row> rows(String company, YearMonth month, String kind) {
        if (!InsuranceLedgerService.KINDS.contains(kind)) throw PayrollInputException.badRequest("보험 종류를 확인해 주세요");
        var day = month.atEndOfMonth();
        var directMode = admin.noticeMode(company, day) == 1;
        var notice = notices.byEmployee(company, month);
        var leaves = ledger.leaveAmounts(company, month, kind);
        Map<Long, EmpSum> pay = new HashMap<>();
        for (var p : ledger.empSums(company, month)) {
            if (kind.equals(p.insurance())) pay.put(p.empId(), p);
        }
        Map<Long, String> qualifications = new HashMap<>();
        var insurances = info.insurances(company, null);
        // PayCalcService.accident와 같이 월말까지 산재 신고 이력이 한 건이라도 있으면 고용보험으로 대체하지 않는다.
        boolean accident = "INDUSTRIAL_ACCIDENT".equals(kind);
        Set<Long> reported = accident ? insurances.stream()
                .filter(q -> kind.equals(q.insurance()) && !q.eventDate().isAfter(day))
                .map(PayEmpInfoStore.Insurance::empId).collect(Collectors.toSet()) : Set.of();
        for (var q : insurances) {
            if (!q.covers(day) || q.eventDate().isAfter(day)) continue;
            if (kind.equals(q.insurance())) qualifications.put(q.empId(), q.status());
            if (accident && "EMPLOYMENT".equals(q.insurance()) && !"EXEMPT".equals(q.status())
                    && !reported.contains(q.empId())) {
                qualifications.put(q.empId(), q.status());
            }
            // 노인장기요양보험법 제7조제3항, 급여 계산과 같이 별도 신고가 없으면 건강보험 자격을 따른다.
            if ("LONG_TERM_CARE".equals(kind) && "HEALTH".equals(q.insurance())) {
                qualifications.putIfAbsent(q.empId(), q.status());
            }
        }
        List<Row> out = new ArrayList<>();
        for (var c : ledger.candidates(company, month, kind)) {
            long id = c.member().empId();
            long[] n = notice.getOrDefault(id, Map.of()).get(kind);
            EmpSum p = pay.get(id);
            String status = qualifications.get(id);
            // 부담 면제·납부예외·유예는 #494에서 확정한 부과 결과를 따른다.
            boolean expected = c.targeted() && "ACQUIRED".equals(status) && (p == null || !p.noBilling());
            if (p == null && n == null && !expected) continue;
            long worker = (p == null ? 0 : p.employee()) - (n == null ? 0 : n[0]);
            long companyDiff = (p == null ? 0 : p.employer()) - (n == null ? 0 : n[1]);
            long settle = p == null ? 0 : p.settlement();
            int directRuns = p == null ? 0 : p.directRuns();
            boolean direct = directRuns > 0 || (directMode && (p == null || !p.charged()));
            // 월중 상실 등으로 월말 자격이 없어도 별도 정산 외에 확정된 보험료가 있으면 고지가 필요하다.
            boolean missingNotice = n == null && (expected || directRuns > 0 ||
                    (p != null && p.charged() && !p.noBilling() && (worker != settle || companyDiff != 0)));
            boolean missingPay = (p == null || !p.charged()) && (expected || (n != null && (n[0] != 0 || n[1] != 0)));
            boolean changed = directRuns > 0 && n != null && (p.changed() || worker != settle || companyDiff != 0);
            out.add(new Row(c.member(), n == null ? null : n[0], n == null ? null : n[1],
                    n != null && n.length > 2 ? n[2] : 0, p == null ? null : p.employee(), p == null ? null : p.employer(),
                    settle, leaves.get(id), worker, companyDiff, direct, missingNotice, missingPay, changed, directRuns,
                    c.status() == null ? "OPEN" : c.status(), c.memo()));
        }
        return out;
    }

    @Transactional
    public void save(AuthUser user, YearMonth month, String kind, Review review) {
        String memo = review.memo() == null ? null : review.memo().strip();
        if (review.status() == null || !STATES.containsKey(review.status())
                || (memo != null && memo.length() > InsuranceLedgerService.MEMO_MAX)
                || rows(user.enterCd(), month, kind).stream().noneMatch(r -> r.member().empId() == review.empId())) {
            throw PayrollInputException.badRequest("대사 대상과 상태, 메모(200자 이내)를 확인해 주세요");
        }
        ledger.review(user.enterCd(), month, kind, review.empId(), review.status(), memo, user.loginId());
    }

    static StringBuilder csv(YearMonth month, String kind, List<Row> rows) {
        var csv = new StringBuilder("\uFEFF귀속월,보험,사업장,사번,이름,방식,근로자 고지,사업주 고지,고지 포함 정산,근로자 급여,사업주 급여,"
                + "근로자 별도 정산,사업주 별도 정산,휴직 근로자 반영,휴직 사업주 반영,휴직 고지 포함,휴직 원장 포함,근로자 차이,사업주 차이,차액,"
                + "고지 누락,급여 반영 누락,고지 변경 확인,직접 공제 차수 수,상태,메모\r\n");
        for (var r : rows) {
            Member m = r.member();
            var l = r.leave();
            csv.append(String.join(",", month.toString(), kind, cell(m.siteName() == null ? m.siteCode() : m.siteName()), cell(m.empNo()), cell(m.empName()),
                    r.direct() ? "고지 직접 공제" : "자체 계산", amount(r.noticeEmployee()), amount(r.noticeEmployer()),
                    "" + r.included(), amount(r.employee()), amount(r.employer()), "" + r.settlement(),
                    "" + (l == null ? 0 : l.separateCompany()), l == null ? "" : "" + l.worker(), l == null ? "" : "" + l.company(),
                    l == null ? "" : "" + l.inNotice(), l == null ? "" : "" + l.inInput(), "" + r.employeeDiff(),
                    "" + r.employerDiff(), "" + (r.employeeDiff() + r.employerDiff()), r.missingNotice() ? "Y" : "",
                    r.missingPay() ? "Y" : "", r.changed() ? "Y" : "", "" + r.directRuns(), STATES.get(r.status()),
                    cell(r.memo()))).append("\r\n");
        }
        return csv;
    }

    private static String amount(Long value) {
        return value == null ? "미등록" : value.toString();
    }
}
