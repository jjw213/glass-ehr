package com.glassehr.payroll;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantKeyedData;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.employee.TenantRrnKeys.DataKey;
import com.glassehr.form.FormRequestApprovedEvent;
import com.glassehr.payroll.PayEmpAccountService.AccountRequest;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.workperiod.WorkPeriodGuard;
import com.glassehr.workperiod.WorkPeriodKind;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.springframework.stereotype.Service;

/** 신청·결재·취소 트랜잭션에서 호출한다. 기존 신청서는 법인 → 사원 → 고객사 → 신청서 순으로 잠근다. */
@Service
public class FormAccountChange implements TenantKeyedData {
    private final FormAccountStore requests;
    private final PayEmpInfoStore store;
    private final PayEmpInfoService info;
    private final PayEmpAccountService accounts;
    private final WorkPeriodGuard periods;
    private final TenantRrnKeys keys;
    private final RrnCrypto crypto;

    FormAccountChange(FormAccountStore requests, PayEmpInfoStore store, PayEmpInfoService info,
            PayEmpAccountService accounts, WorkPeriodGuard periods, TenantRrnKeys keys, RrnCrypto crypto) {
        this.requests = requests;
        this.store = store;
        this.info = info;
        this.accounts = accounts;
        this.periods = periods;
        this.keys = keys;
        this.crypto = crypto;
    }

    private static String context(String enter, long emp, long id) {
        return "form_request:" + enter + ":" + emp + ":" + id;
    }

    String lockForChange(String enter, long emp) {
        info.lockForCreate(enter, emp);
        String tenant = keys.tenantOf(enter);
        keys.lockTenant(tenant);
        return tenant;
    }

    void save(String enter, long emp, long id, String number) {
        // 신규 행은 아직 다른 트랜잭션에서 보이지 않는다. 즉시 승인도 같은 잠금 순서를 따른다.
        String tenant = lockForChange(enter, emp);
        DataKey key = keys.current(tenant);
        requests.seal(enter, emp, id, crypto.sealData(key.dek(), context(enter, emp, id),
                PayEmpAccountService.digits(number)), key.version());
    }

    /** 날짜의 달이 마감(잠금·확정 차수)됐으면 다음 열린 달 1일, 아니면 그대로. 원천징수 비율 신청도 같이 쓴다. */
    LocalDate openDate(String enter, LocalDate day) {
        YearMonth month = YearMonth.from(day);
        YearMonth last = periods.latestLocked(enter, WorkPeriodKind.PAYROLL_MONTH).orElse(null);
        YearMonth run = requests.latestConfirmed(enter);
        if (run != null && (last == null || run.isAfter(last))) last = run;
        return last != null && !month.isAfter(last) ? last.plusMonths(1).atDay(1) : day;
    }

    // 신청 계좌는 종료일이 없으므로 마지막 확정 지급일이 적용 시작일 이상이면 이체 계좌가 바뀐다.
    private LocalDate accountOpenDate(String enter, long emp, LocalDate requested) {
        LocalDate from = openDate(enter, requested);
        LocalDate payDate = requests.latestConfirmedPayDate(enter, emp);
        return payDate != null && !payDate.isBefore(from) ? YearMonth.from(payDate).plusMonths(1).atDay(1) : from;
    }

    void apply(FormRequestApprovedEvent event) {
        String enter = event.enterCd();
        long emp = event.empId();
        long id = event.requestId();
        var row = requests.lock(enter, emp, id);
        if (row.appliedId() != null) return;
        LocalDate requested = LocalDate.parse((String) event.values().get("effectiveFrom"));
        LocalDate from = accountOpenDate(enter, emp, requested);
        Account prior = PayEmpInfoService.on(store.accounts(enter, emp), from).orElse(null);
        DataKey key = keys.find(keys.tenantOf(enter), row.version()).orElseThrow(
                () -> PayrollInputException.conflict("신청 계좌의 암호화 키를 찾을 수 없어요"));
        byte[] plain = crypto.openData(key.dek(), context(enter, emp, id), row.sealed());
        Account created = accounts.create(enter, PayrollFormLink.ACTOR, emp, new AccountRequest(
                (String) event.values().get("bankCode"), new String(plain, StandardCharsets.US_ASCII),
                (String) event.values().get("holderName"), from, null));
        requests.applied(enter, id, created, prior, !from.equals(requested));
    }

    void cancel(String enter, long emp, long id, String actor) {
        var row = requests.lock(enter, emp, id);
        if (row.appliedId() == null || !row.from().equals(accountOpenDate(enter, emp, row.from()))) {
            throw PayrollInputException.conflict("확정된 급여 차수에 적용된 지급 계좌는 취소할 수 없어요. 새 변경을 신청해 주세요");
        }
        List<Account> history = store.accounts(enter, emp);
        Account current = history.stream().filter(a -> row.appliedId().equals(a.id())
                && a.effectiveFrom().equals(row.from()) && a.effectiveTo() == null)
                .findFirst().orElseThrow(FormAccountChange::changed);
        Account prior = row.priorId() == null ? null : history.stream().filter(a -> row.priorId().equals(a.id())
                && row.from().minusDays(1).equals(a.effectiveTo())).findFirst().orElseThrow(FormAccountChange::changed);
        if (store.delete(enter, PayEmpInfoStore.Kind.ACCOUNT, current.id()) != 1) throw changed();
        if (prior != null) {
            Account restored = new Account(prior.id(), emp, prior.bankCode(), prior.accountNoMasked(),
                    prior.holderName(), prior.effectiveFrom(), row.priorTo());
            PayEmpInfoService.noOverlap(restored, history, a -> a.id() != prior.id() && a.id() != current.id(), "지급 계좌");
            if (store.updateAccount(enter, restored, null, null, actor) != 1) throw changed();
        }
    }

    private static PayrollInputException changed() {
        return PayrollInputException.conflict("이후 지급 계좌 이력이 바뀌었어요. 최근 변경부터 확인해 주세요");
    }

    @Override public long countForTenant(String tenant) { return requests.count(tenant, null); }
    @Override public long countPendingForTenant(String tenant, int version) { return requests.count(tenant, version); }

    @Override
    public Batch reencrypt(String tenant, TenantRrnKeys keyStore, DataKey current, long after, int limit) {
        var rows = requests.pending(tenant, current.version(), after, limit);
        int failed = 0;
        for (var row : rows) {
            after = row.id();
            try {
                DataKey old = keyStore.find(tenant, row.version()).orElseThrow();
                String ctx = context(row.enter(), row.emp(), row.id());
                byte[] plain = crypto.openData(old.dek(), ctx, row.sealed());
                requests.seal(row.enter(), row.emp(), row.id(), crypto.sealData(current.dek(), ctx, plain), current.version());
            } catch (RuntimeException e) {
                failed++;
            }
        }
        return new Batch(after, rows.size(), failed);
    }
}
