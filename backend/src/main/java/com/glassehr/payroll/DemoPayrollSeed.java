package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.ops.DemoDataService;
import com.glassehr.ops.DemoDataSet.Emp;
import com.glassehr.ops.DemoDataSet.Event;
import com.glassehr.payroll.PayEmpAccountService.AccountRequest;
import com.glassehr.payroll.PayEmpInfoService.FixedItemRequest;
import com.glassehr.payroll.PayEmpInfoService.InsuranceRequest;
import com.glassehr.payroll.PayEmpInfoService.TaxFamilyRequest;
import com.glassehr.payroll.PayEmpInfoService.WageRequest;
import com.glassehr.payroll.PayItemService.SaveRequest;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
class DemoPayrollSeed implements DemoDataService.PayrollSeed {
    private final JdbcTemplate jdbc;
    private final PayEmpInfoService payInfo;
    private final PayEmpAccountService accounts;
    private final PayItemService payItems;

    DemoPayrollSeed(JdbcTemplate jdbc, PayEmpInfoService payInfo, PayEmpAccountService accounts, PayItemService payItems) {
        this.jdbc = jdbc;
        this.payInfo = payInfo;
        this.accounts = accounts;
        this.payItems = payItems;
    }

    private boolean itemMissing(String enterCd, String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM pay_item WHERE enter_cd = ? AND item_code = ?",
                Integer.class, enterCd, code);
        return n == null || n == 0;
    }

    private boolean sameCalculation(LocalDate today, PayItemStore.Row row, SaveRequest request) {
        if (!row.use() || !row.covers(today) || !"PAY".equals(row.itemKind())
                || !row.calcMethod().equals(request.calcMethod())) {
            return false;
        }
        return "WAGE".equals(row.calcMethod())
                || ("PREMIUM".equals(row.calcMethod()) && row.premiumKind().equals(request.premiumKind()));
    }

    @Override
    public String payItems(AuthUser user, LocalDate today) {
        LocalDate from = LocalDate.of(2015, 1, 1);
        List<SaveRequest> items = List.of(
                new SaveRequest("BASE_PAY", "기본급", "PAY", "TAXABLE", null, true, true, true, true, from, null,
                        "WAGE", null, null, true),
                new SaveRequest("TITLE_ALLOW", "직책수당", "PAY", "TAXABLE", null, true, true, true, true, from, null,
                        "FIXED", null, null, true),
                new SaveRequest("MEAL_ALLOW", "식대", "PAY", "NONTAX", "MEAL", false, false, true, true, from, null,
                        "FIXED", null, null, true),
                new SaveRequest("CAR_ALLOW", "자가운전보조금", "PAY", "NONTAX", "CAR_ALLOWANCE", false, false, true, true,
                        from, null, "FIXED", null, null, true),
                new SaveRequest("OT_PAY", "연장근로수당", "PAY", "TAXABLE", null, true, false, true, true, from, null,
                        "PREMIUM", null, "OVERTIME_MIN", false),
                new SaveRequest("NIGHT_PAY", "야간근로수당", "PAY", "TAXABLE", null, true, false, true, true, from, null,
                        "PREMIUM", null, "NIGHT_MIN", false),
                new SaveRequest("HOLIDAY_PAY", "휴일근로수당", "PAY", "TAXABLE", null, true, false, true, true, from, null,
                        "PREMIUM", null, "HOLIDAY_MIN", false),
                new SaveRequest("BONUS", "상여금", "PAY", "TAXABLE", null, true, false, true, true, from, null),
                new SaveRequest("UNION_FEE", "노동조합비", "DEDUCT", null, null, false, false, false, true, from, null),
                new SaveRequest("CLUB_FEE", "사내 동호회비", "DEDUCT", null, null, false, false, false, true, from, null));
        List<String> added = new ArrayList<>();
        List<String> failed = new ArrayList<>();
        List<String> kinds = jdbc.queryForList("SELECT kind_code FROM payroll_nontax_kind", String.class);
        List<String> missing = new ArrayList<>();
        var existing = payItems.list(user);
        for (SaveRequest r : items) {
            // payroll_demo_seed.sql 등에서 다른 코드로 등록한 임금·가산수당도 한 번만 계산한다.
            if (existing.stream().anyMatch(row -> row.itemCode().equals(r.itemCode()) || sameCalculation(today, row, r))) {
                continue;
            }
            if (r.nontaxKind() != null && !kinds.contains(r.nontaxKind())) {
                missing.add(r.itemName());
                continue;
            }
            try {
                payItems.create(user, r);
                added.add(r.itemName());
            } catch (RuntimeException ex) {
                failed.add(r.itemName() + "(" + ex.getMessage() + ")");
            }
        }
        return "추가 " + added + (missing.isEmpty() ? "" : " · 비과세 종류 미등록으로 제외 " + missing)
                + (failed.isEmpty() ? "" : " · 실패 " + failed);
    }

    @Override
    public String payInfo(AuthUser user, Emp e, long empId) {
        String enterCd = user.enterCd();
        LocalDate from = e.hire();
        String status = jdbc.queryForObject("SELECT NVL(emp_status, 'ACTIVE') FROM employee WHERE enter_cd = ? AND emp_id = ?",
                String.class, enterCd, empId);
        if (e.annual() > 0) {
            payInfo.createWage(enterCd, user.loginId(), empId, new WageRequest("ANNUAL", e.annual(), from, null, "입사 연봉 계약", null));
        } else {
            payInfo.createWage(enterCd, user.loginId(), empId, new WageRequest("HOURLY", e.hourly(), from, null, "입사 시급 계약", null));
        }
        payInfo.createTaxFamily(enterCd, user.loginId(), empId, new TaxFamilyRequest(e.familyCount(), e.childCount(), null, from, null));
        int idx = e.index();
        String no = String.format("%03d-%04d-%04d", 100 + idx * 13 % 900, 1000 + idx * 377 % 9000, 2000 + idx * 911 % 8000);
        accounts.create(enterCd, user.loginId(), empId, new AccountRequest(e.bankCode(), no, e.name(), from, null));
        long monthly = e.annual() > 0 ? e.annual() / 12 : e.hourly() * e.weeklyMin() / 60 * 4;
        List<String> ins = new ArrayList<>(List.of("NATIONAL_PENSION", "HEALTH", "LONG_TERM_CARE", "EMPLOYMENT",
                "INDUSTRIAL_ACCIDENT"));
        for (String k : ins) {
            boolean base = "NATIONAL_PENSION".equals(k) || "HEALTH".equals(k);
            payInfo.createInsurance(user, empId, new InsuranceRequest(k, "ACQUIRED", base ? monthly / 1000 * 1000 : null,
                    from, from, null, "입사 취득"));
        }
        List<String> fixed = new ArrayList<>();
        if (e.hireTitle() != null && !"MEMBER".equals(finalTitle(e))) {
            fixed.add("TITLE_ALLOW");
            payInfo.createFixedItem(user, empId, new FixedItemRequest("TITLE_ALLOW", 300_000L, from, null));
        }
        if (e.annual() > 0 && !itemMissing(enterCd, "MEAL_ALLOW")) {
            payInfo.createFixedItem(user, empId, new FixedItemRequest("MEAL_ALLOW", 200_000L, from, null));
            fixed.add("MEAL_ALLOW");
        }
        if ("SALES".equals(e.family()) && e.annual() > 0 && !itemMissing(enterCd, "CAR_ALLOW")) {
            payInfo.createFixedItem(user, empId, new FixedItemRequest("CAR_ALLOW", 200_000L, from, null));
            fixed.add("CAR_ALLOW");
        }
        return "임금·공제가족·계좌·보험 5종" + (fixed.isEmpty() ? "" : "·고정수당 " + fixed) + ("RETIRED".equals(status) ? " (퇴직자)" : "");
    }

    private String finalTitle(Emp e) {
        String t = e.hireTitle();
        for (Event ev : e.events()) {
            if ("TITLE".equals(ev.kind())) {
                t = ev.value();
            }
        }
        return t;
    }
}
