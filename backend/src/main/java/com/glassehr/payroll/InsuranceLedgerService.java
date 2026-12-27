package com.glassehr.payroll;

import com.glassehr.appointment.AppointmentDtos.AssignmentView;
import com.glassehr.appointment.AppointmentService;
import com.glassehr.auth.AuthUser;
import com.glassehr.payroll.InsuranceLedgerStore.DeptCc;
import com.glassehr.payroll.InsuranceLedgerStore.EmpSum;
import com.glassehr.payroll.InsuranceLedgerStore.MonthSum;
import com.glassehr.payroll.InsuranceLedgerStore.Remit;
import com.glassehr.payroll.InsuranceLedgerStore.RunRow;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 4대보험 예수금 관리(4대보험 관리 › 예수금, 2026-12-27). 귀속월 급여대장(확정 이후 차수)의 보험별 근로자 공제 + 회사 부담 합계와
 * 회사가 넣은 공단 고지 총액을 비교한다. 차액 = 급여대장 합계 − 고지 총액(양수면 더 떼어 둔 돈, 음수면 모자란 돈).
 * 잔액은 고지 총액을 넣은 달들의 차액을 귀속월까지 더한 값이다(고지 총액을 넣지 않은 달은 모르는 달이라 더하지 않는다).
 * 코스트센터별 공제·부담은 사원의 귀속월 말일 소속 부서 코스트센터로 나눠 보인다(부서에 코스트센터가 없으면 '미지정').
 */
@Service
public class InsuranceLedgerService {

    static final List<String> KINDS = PayCalcService.NOTICE_KINDS;
    static final int MEMO_MAX = 200;

    public record Row(String insurance, long employee, long employer, long total, Long noticeTotal, Long uploadedNotice,
            Long diff, long carriedBefore, long balance, String memo) {
    }

    public record CcRow(String code, String name, String insurance, int empCount, long employee, long employer) {
    }

    public record LedgerView(YearMonth month, List<RunRow> runs, List<Row> rows, List<CcRow> costCenters) {
    }

    public record RemitRequest(String insurance, Long noticeTotal, String memo) {
    }

    private final InsuranceLedgerStore store;
    private final AppointmentService appointments;

    public InsuranceLedgerService(InsuranceLedgerStore store, AppointmentService appointments) {
        this.store = store;
        this.appointments = appointments;
    }

    @Transactional(readOnly = true)
    public LedgerView view(AuthUser user, YearMonth month) {
        String enterCd = user.enterCd();
        String ym = InsuranceLedgerStore.ym(month);
        List<MonthSum> sums = store.monthSumsUpTo(enterCd, month);
        List<Remit> remits = store.remitsUpTo(enterCd, month);
        Map<String, Long> uploaded = store.uploadedNoticeTotals(enterCd, month);
        List<Row> rows = rows(ym, sums, remits, uploaded);
        return new LedgerView(month, store.runs(enterCd, month), rows, costCenters(enterCd, month));
    }

    /** 보험별 행. 순수 계산(테스트용). */
    static List<Row> rows(String ym, List<MonthSum> sums, List<Remit> remits, Map<String, Long> uploaded) {
        Map<String, MonthSum> byKey = new HashMap<>();
        sums.forEach(s -> byKey.put(s.month() + "|" + s.insurance(), s));
        List<Row> out = new ArrayList<>();
        for (String kind : KINDS) {
            long carried = 0;
            Remit cur = null;
            for (Remit r : remits) {
                if (!r.insurance().equals(kind)) {
                    continue;
                }
                MonthSum s = byKey.get(r.month() + "|" + kind);
                long total = s == null ? 0 : s.employee() + s.employer();
                if (r.month().equals(ym)) {
                    cur = r;
                } else {
                    carried += total - r.noticeTotal();
                }
            }
            MonthSum s = byKey.get(ym + "|" + kind);
            long employee = s == null ? 0 : s.employee();
            long employer = s == null ? 0 : s.employer();
            long total = employee + employer;
            Long diff = cur == null ? null : total - cur.noticeTotal();
            if (s == null && cur == null && !uploaded.containsKey(kind) && carried == 0) {
                continue;
            }
            out.add(new Row(kind, employee, employer, total, cur == null ? null : cur.noticeTotal(), uploaded.get(kind), diff,
                    carried, carried + (diff == null ? 0 : diff), cur == null ? null : cur.memo()));
        }
        return out;
    }

    private List<CcRow> costCenters(String enterCd, YearMonth month) {
        List<EmpSum> sums = store.empSums(enterCd, month);
        if (sums.isEmpty()) {
            return List.of();
        }
        Map<Long, AssignmentView> at = appointments.assignmentsOn(enterCd, month.atEndOfMonth());
        Map<Long, DeptCc> ccOfDept = store.deptCostCenters(enterCd, month.atEndOfMonth());
        Map<String, long[]> acc = new LinkedHashMap<>();
        Map<String, Set<Long>> emps = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (EmpSum s : sums) {
            AssignmentView a = at.get(s.empId());
            DeptCc cc = a == null || a.deptId() == null ? null : ccOfDept.get(a.deptId());
            String code = cc == null ? "" : cc.code();
            names.put(code, cc == null ? "미지정" : cc.name());
            String key = code + "|" + s.insurance();
            long[] v = acc.computeIfAbsent(key, k -> new long[2]);
            v[0] += s.employee();
            v[1] += s.employer();
            emps.computeIfAbsent(key, k -> new HashSet<>()).add(s.empId());
        }
        List<CcRow> out = new ArrayList<>();
        acc.forEach((key, v) -> {
            String code = key.substring(0, key.indexOf('|'));
            String ins = key.substring(key.indexOf('|') + 1);
            out.add(new CcRow(code.isEmpty() ? null : code, names.get(code), ins, emps.get(key).size(), v[0], v[1]));
        });
        out.sort(Comparator.comparing((CcRow r) -> r.code() == null ? "\uFFFF" : r.code())
                .thenComparing(r -> KINDS.indexOf(r.insurance())));
        return out;
    }

    /** 고지 총액 저장. noticeTotal 이 null 이면 그 보험의 입력을 지운다. */
    @Transactional
    public LedgerView saveRemits(AuthUser user, YearMonth month, List<RemitRequest> reqs) {
        if (reqs == null || reqs.isEmpty()) {
            throw PayrollInputException.badRequest("저장할 고지 총액이 없어요");
        }
        Set<String> seen = new HashSet<>();
        for (RemitRequest r : reqs) {
            if (r == null || r.insurance() == null || !KINDS.contains(r.insurance()) || !seen.add(r.insurance())) {
                throw PayrollInputException.badRequest("보험 종류가 올바르지 않거나 두 번 있어요");
            }
            if (r.noticeTotal() != null && r.noticeTotal() < 0) {
                throw PayrollInputException.badRequest("고지 총액은 0 이상 원 단위로 넣어 주세요");
            }
            if (r.memo() != null && r.memo().strip().length() > MEMO_MAX) {
                throw PayrollInputException.badRequest("메모는 " + MEMO_MAX + "자까지예요");
            }
        }
        for (RemitRequest r : reqs) {
            String memo = r.memo() == null || r.memo().isBlank() ? null : r.memo().strip();
            store.saveRemit(user.enterCd(), month, r.insurance(), r.noticeTotal(), memo, user.loginId());
        }
        return view(user, month);
    }
}
