package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.payroll.PayTransferStore.Account;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PayTransferService {
    private final PayRunStore runs;
    private final PayLedgerStore ledger;
    private final PayTransferStore store;
    private final TenantRrnKeys keys;
    private final RrnCrypto crypto;
    private final PrivacyAccessLogger logs;

    public PayTransferService(PayRunStore runs, PayLedgerStore ledger, PayTransferStore store,
            TenantRrnKeys keys, RrnCrypto crypto, PrivacyAccessLogger logs) {
        this.runs = runs;
        this.ledger = ledger;
        this.store = store;
        this.keys = keys;
        this.crypto = crypto;
        this.logs = logs;
    }

    public record Row(long empId, String empNo, String empName, String bank, String masked, String holder,
            long net, String reason, List<String> warnings) {}
    public record View(int confirmNo, LocalDate payDate, String revision, List<Row> rows, long sentTotal,
            long excludedTotal, long netTotal, Map<String, Long> byReason, List<PayTransferStore.History> history) {}
    public record Request(Set<Long> excluded, String revision, String reason) {}

    // 원문은 컨트롤러 반환형에 절대 포함하지 않는다.
    private record Prepared(View view, Map<Long, Account> accounts, Map<Long, String> numbers) {}

    @Transactional(readOnly = true)
    public View preview(AuthUser user, long run, Set<Long> excluded, String path) {
        View view = prepare(user.enterCd(), run, excluded, false).view();
        logPay(user, view, PrivacyAccessLog.Action.VIEW, path);
        return view;
    }

    @Transactional
    public byte[] export(AuthUser user, long run, Request request, String path) {
        String reason = request.reason() == null ? "" : request.reason().strip();
        if (reason.length() < PayEmpAccountService.REASON_MIN || reason.length() > PayEmpAccountService.REASON_MAX) {
            throw PayrollInputException.badRequest("다운로드 사유를 2~200자로 적어 주세요");
        }
        Prepared prepared = prepare(user.enterCd(), run, request.excluded(), true);
        View view = prepared.view();
        if (!view.revision().equals(request.revision())) {
            throw PayrollInputException.conflict("확정본이나 계좌가 변경됐어요. 새로 고침 후 다시 확인해 주세요");
        }
        byte[] file = workbook(view, prepared.numbers());
        store.save(user.enterCd(), user.loginId(), run, view, HexFormat.of().formatHex(sha256().digest(file)), prepared.accounts());
        logPay(user, view, PrivacyAccessLog.Action.DOWNLOAD, path);
        logs.logTransfer(user, view.rows().stream().filter(r -> r.reason() == null).map(Row::empId).toList(), reason, path);
        return file;
    }

    private void logPay(AuthUser user, View view, PrivacyAccessLog.Action action, String path) {
        logs.logEach(user, view.rows().stream().map(Row::empId).toList(), PrivacyAccessLog.Item.PAY_INFO, action, path);
    }

    private Prepared prepare(String enter, long run, Set<Long> excluded, boolean download) {
        Map<Long, Account> snapshots = new HashMap<>();
        Map<Long, String> originals = new HashMap<>();
        var current = (download ? runs.lock(enter, run) : runs.find(enter, run))
                .orElseThrow(() -> PayrollInputException.notFound("급여 차수를 찾을 수 없어요"));
        if (!PayLedgerService.finalStage(current)) throw PayrollInputException.conflict("확정 이후 차수만 이체할 수 있어요");
        var head = ledger.latest(enter, run).orElseThrow(() -> PayrollInputException.conflict("확정본이 없어요"));
        var employees = ledger.emps(enter, run, head.confirmNo());
        String tenant = keys.tenantOf(enter);
        if (download) keys.lockTenant(tenant);
        Map<Long, Account> accounts = new HashMap<>();
        Map<Long, String> numbers = new HashMap<>();
        Map<Integer, TenantRrnKeys.DataKey> versions = new HashMap<>();
        Map<String, Integer> counts = new HashMap<>();
        for (Account a : store.accounts(enter, head)) {
            var c = a.cipher();
            if (accounts.put(c.empId(), a) != null) throw PayrollInputException.conflict("지급일에 유효한 계좌가 여러 개예요");
            var key = versions.computeIfAbsent(c.keyVersion(), v -> keys.find(tenant, v).orElseThrow(
                    () -> new RrnCrypto.KeyNotConfiguredException("계좌번호를 푸는 고객사 키가 없어요")));
            String number = new String(crypto.openData(key.dek(), PayEmpAccountService.context(enter, c.empId()),
                    c.sealed()), StandardCharsets.US_ASCII);
            numbers.put(c.empId(), number);
            counts.merge(a.bank() + "/" + number, 1, Integer::sum);
        }
        var digest = sha256();
        digest.update((enter + "/" + run + "/" + head.confirmNo()).getBytes(StandardCharsets.UTF_8));
        Set<Long> remaining = excluded == null ? new HashSet<>() : new HashSet<>(excluded);
        List<Row> rows = new ArrayList<>();
        Map<String, Long> byReason = new LinkedHashMap<>();
        long sent = 0, omitted = 0;
        for (var e : employees) {
            long id = e.empId();
            Account a = accounts.get(id);
            String number = numbers.get(id);
            List<String> warnings = new ArrayList<>();
            if (a == null) {
                warnings.add("계좌 없음");
            } else {
                if (counts.get(a.bank() + "/" + number) > 1) warnings.add("같은 계좌 중복");
                if (!a.holder().equals(e.empName())) warnings.add("예금주 불일치");
                digest.update(("/" + id + "/" + a.bank() + "/" + a.holder()).getBytes(StandardCharsets.UTF_8));
                digest.update(a.cipher().sealed());
            }
            String reason = e.net() <= 0 ? "실지급 0 이하" : a == null ? "계좌 없음" :
                    remaining.remove(id) ? "담당자 제외" : null;
            if (reason == null) {
                sent = Math.addExact(sent, e.net());
                if (download) {
                    snapshots.put(id, a);
                    originals.put(id, number);
                }
            } else {
                omitted = Math.addExact(omitted, e.net());
                byReason.merge(reason, e.net(), Math::addExact);
            }
            rows.add(new Row(id, e.empNo(), e.empName(), a == null ? "" : a.bank(),
                    a == null ? "" : PayEmpAccountService.mask(number), a == null ? "" : a.holder(), e.net(), reason, warnings));
        }
        if (!remaining.isEmpty()) throw PayrollInputException.badRequest("제외할 수 없는 사원이 있어요. 새로 고침해 주세요");
        if (rows.size() != head.empCount() || Math.addExact(sent, omitted) != head.netTotal()) {
            throw PayrollInputException.conflict("이체·제외 건수 또는 합계가 확정 급여대장과 맞지 않아요");
        }
        View view = new View(head.confirmNo(), head.payDate(), HexFormat.of().formatHex(digest.digest()), rows,
                sent, omitted, head.netTotal(), byReason, store.history(enter, run));
        return new Prepared(view, snapshots, originals);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] workbook(View view, Map<Long, String> numbers) {
        try {
            return PayLedgerXlsx.render("은행이체", 5, out -> {
                out.accept(List.of("사번", "사원명", "은행 코드", "계좌번호", "예금주", "이체액", "제외액", "제외 사유"));
                for (Row r : view.rows()) {
                    boolean sent = r.reason() == null;
                    out.accept(List.of(r.empNo(), r.empName(), r.bank(), numbers.getOrDefault(r.empId(), ""), r.holder(),
                            sent ? Long.toString(r.net()) : "", sent ? "" : Long.toString(r.net()), sent ? "" : r.reason()));
                }
                out.accept(List.of("합계", "", "", "", "", Long.toString(view.sentTotal()), Long.toString(view.excludedTotal()), ""));
                view.byReason().forEach((why, amount) -> out.accept(List.of("제외 소계", "", "", "", "", "", amount.toString(), why)));
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
