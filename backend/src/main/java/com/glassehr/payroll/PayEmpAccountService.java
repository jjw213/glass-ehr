package com.glassehr.payroll;

import com.glassehr.auth.AuthUser;
import com.glassehr.employee.RrnCrypto;
import com.glassehr.employee.TenantKeyedData;
import com.glassehr.employee.TenantRrnKeys;
import com.glassehr.payroll.PayEmpInfoStore.Account;
import com.glassehr.payroll.PayEmpInfoStore.Cipher;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 급여 지급 계좌(#415, docs/payroll-design.md 2.2).
 * <ul>
 *   <li>계좌번호는 주민등록번호와 같은 고객사 데이터 키(tenant_key DEK, {@link TenantRrnKeys})로 애플리케이션에서 AES-GCM
 *       암호화해 암호문만 저장한다(개인정보 보호법 제29조 안전조치). AAD 에 법인·사원을 넣어 다른 행으로 옮긴 암호문은 풀리지 않는다.</li>
 *   <li>화면·목록·오류 문구·로그에는 뒤 4자리만 남긴 가린 값만 쓴다. 원문은 {@link #reveal}(급여 담당 권한 + 사유,
 *       컨트롤러가 privacy_access_log PAY_ACCOUNT 를 남김)로만 나간다.</li>
 *   <li>키 교체 때 {@link com.glassehr.employee.RrnKeyMigration}이 {@link TenantKeyedData}로 이 표도 새 키로 옮긴 뒤에만
 *       옛 키를 파기한다.</li>
 * </ul>
 */
@Service
public class PayEmpAccountService implements TenantKeyedData {

    private static final Logger log = LoggerFactory.getLogger(PayEmpAccountService.class);
    private static final Pattern BANK = Pattern.compile("^[A-Z][A-Z0-9_]*$");
    /** 숫자만 남긴 계좌번호 길이 상한(열 크기 RAW(128) 안). 법정 수치 아님. */
    static final int ACCOUNT_MAX = 30;
    private static final int HOLDER_MAX = 100;
    static final int REASON_MIN = 2;
    static final int REASON_MAX = 200;
    /** 가린 값에 남기는 뒷자리 수(화면 확인용). */
    private static final int VISIBLE = 4;

    private final PayEmpInfoStore store;
    private final PayEmpInfoService info;
    private final TenantRrnKeys keys;
    private final RrnCrypto crypto;

    public PayEmpAccountService(PayEmpInfoStore store, PayEmpInfoService info, TenantRrnKeys keys,
            RrnCrypto crypto) {
        this.store = store;
        this.info = info;
        this.keys = keys;
        this.crypto = crypto;
    }

    /** 저장 요청. 수정에서 accountNo 가 비면 계좌번호는 그대로 둔다. */
    public record AccountRequest(String bankCode, String accountNo, String holderName, LocalDate effectiveFrom,
            LocalDate effectiveTo) {
        @Override public String toString() { return "AccountRequest[effectiveFrom=" + effectiveFrom + "]"; }
    }

    /** 원문 보기 결과. logEmpId 는 조회 로그 대상 사원. */
    public record Reveal(long accountId, long logEmpId, String accountNo) {
    }

    @Transactional
    public Account create(AuthUser user, long empId, AccountRequest req) {
        return create(user.enterCd(), user.loginId(), empId, req);
    }

    /** 가져오기(#415)도 쓰는 저장. enterCd 는 세션 법인. */
    @Transactional
    public Account create(String enterCd, String actor, long empId, AccountRequest req) {
        info.lockForCreate(enterCd, empId);
        Account a = valid(enterCd, 0L, empId, req, true);
        List<Account> close = closeBefore(enterCd, empId, a);
        String tenantId = keys.tenantOf(enterCd);
        keys.lockTenant(tenantId);
        // 키 교체와 같은 순서로 고객사를 잠근 뒤 계좌 행을 갱신한다.
        for (Account c : close) {
            store.updateAccount(enterCd, c, null, null, actor);
        }
        TenantRrnKeys.DataKey key = keys.current(tenantId);
        byte[] sealed = crypto.sealData(key.dek(), context(enterCd, empId), digits(req.accountNo()));
        return store.account(enterCd, store.insertAccount(enterCd, a, sealed, key.version(), actor)).orElseThrow();
    }

    /** 저장 전 검사(형식·은행 코드·겹침). 가져오기 미리보기도 쓴다. */
    Account check(String enterCd, long empId, AccountRequest req) {
        Account a = valid(enterCd, 0L, empId, req, true);
        closeBefore(enterCd, empId, a);
        return a;
    }

    private List<Account> closeBefore(String enterCd, long empId, Account a) {
        return info.requireCloseOpen(enterCd, a, PayEmpInfoService.closeBefore(a, store.accounts(enterCd, empId),
                x -> true, (x, to) -> new Account(x.id(), x.empId(), x.bankCode(), x.accountNoMasked(), x.holderName(),
                        x.effectiveFrom(), to), "지급 계좌"));
    }

    @Transactional
    public Account update(AuthUser user, long id, AccountRequest req) {
        String enterCd = user.enterCd();
        Account cur = store.account(enterCd, id).orElseThrow(PayEmpInfoService::notFound);
        info.lockEmp(user, cur.empId());
        boolean newNo = req != null && req.accountNo() != null && !req.accountNo().isBlank();
        Account a = valid(enterCd, id, cur.empId(), req, newNo);
        PayEmpInfoService.noOverlap(a, store.accounts(enterCd, cur.empId()), x -> x.id() != id, "지급 계좌");
        if (!newNo) {
            store.updateAccount(enterCd, a, null, null, user.loginId());
        } else {
            String tenantId = keys.tenantOf(enterCd);
            keys.lockTenant(tenantId);
            TenantRrnKeys.DataKey key = keys.current(tenantId);
            byte[] sealed = crypto.sealData(key.dek(), context(enterCd, cur.empId()), digits(req.accountNo()));
            store.updateAccount(enterCd, a, sealed, key.version(), user.loginId());
        }
        return store.account(enterCd, id).orElseThrow();
    }

    /**
     * 계좌번호 원문(권한 검사는 컨트롤러의 PAYROLL_CLOSE). 사유 2~200자 필수. 다른 법인·없는 id 는 404.
     * 키가 파기되었거나 풀리지 않으면 원문 없이 실패한다(원문·키를 로그에 남기지 않는다).
     */
    @Transactional(readOnly = true)
    public Reveal reveal(AuthUser user, long id, String reason) {
        String r = reason == null ? "" : reason.strip();
        if (r.length() < REASON_MIN || r.length() > REASON_MAX) {
            throw PayrollInputException.badRequest("원문 보기 사유를 " + REASON_MIN + "~" + REASON_MAX + "자로 적어 주세요");
        }
        String enterCd = user.enterCd();
        Cipher c = store.accountCipher(enterCd, id).orElseThrow(PayEmpInfoService::notFound);
        String tenantId = keys.tenantOf(enterCd);
        TenantRrnKeys.DataKey key = keys.find(tenantId, c.keyVersion()).orElseThrow(
                () -> new RrnCrypto.KeyNotConfiguredException("계좌번호를 푸는 고객사 키가 없어요(파기되었거나 없는 버전)"));
        byte[] plain = crypto.openData(key.dek(), context(c.enterCd(), c.empId()), c.sealed());
        return new Reveal(c.id(), c.empId(), new String(plain, StandardCharsets.US_ASCII));
    }

    // ---- 키 교체 재암호화(TenantKeyedData) ----

    @Override
    public long countForTenant(String tenantId) {
        return store.countAccountsForTenant(tenantId);
    }

    @Override
    public long countPendingForTenant(String tenantId, int activeVersion) {
        return store.countAccountsNotOnForTenant(tenantId, activeVersion);
    }

    @Override
    public Batch reencrypt(String tenantId, TenantRrnKeys keyStore, TenantRrnKeys.DataKey current, long after,
            int limit) {
        List<Cipher> rows = store.lockAccountsNotOnForTenant(tenantId, current.version(), after, limit);
        return rekey(rows, tenantId, keyStore, current, after, crypto, (c, bytes) ->
                store.rekeyAccount(c.enterCd(), c.id(), bytes, current.version()));
    }

    static Batch rekey(List<Cipher> rows, String tenantId, TenantRrnKeys keyStore, TenantRrnKeys.DataKey current,
            long after, RrnCrypto crypto, java.util.function.BiConsumer<Cipher, byte[]> update) {
        long last = after;
        int failed = 0;
        for (Cipher c : rows) {
            last = c.id();
            try {
                TenantRrnKeys.DataKey old = keyStore.find(tenantId, c.keyVersion()).orElseThrow(
                        () -> new RrnCrypto.KeyNotConfiguredException("옛 키 없음"));
                String ctx = context(c.enterCd(), c.empId());
                byte[] plain = crypto.openData(old.dek(), ctx, c.sealed());
                update.accept(c, crypto.sealData(current.dek(), ctx, plain));
            } catch (RuntimeException e) {
                // 옛 키로 계속 읽히도록 그대로 둔다(남은 행이 있으면 옛 키를 파기하지 않는다). 번호·키 값은 남기지 않는다.
                failed++;
                log.warn("급여 계좌 재암호화 실패: tenant={}, accountId={}, {}", tenantId, c.id(),
                        e.getClass().getSimpleName());
            }
        }
        return new Batch(last, rows.size(), failed);
    }

    // ---- 도우미 ----

    /** AAD 맥락: 법인·사원. 암호문을 다른 법인·사원 행으로 옮기면 풀리지 않는다. */
    static String context(String enterCd, long empId) {
        return "pay_emp_account:" + enterCd + ":" + empId;
    }

    /** 숫자만 남긴 계좌번호 바이트. 형식이 틀리면 400(입력값은 문구에 넣지 않는다). */
    static byte[] digits(String accountNo) {
        return normalize(accountNo).getBytes(StandardCharsets.US_ASCII);
    }

    static String normalize(String accountNo) {
        String s = accountNo == null ? "" : accountNo.replace("-", "").replace(" ", "").strip();
        if (s.isEmpty() || s.length() > ACCOUNT_MAX || !s.chars().allMatch(ch -> ch >= '0' && ch <= '9')) {
            throw PayrollInputException.badRequest("계좌번호는 숫자와 - 로 " + ACCOUNT_MAX + "자리까지 넣어 주세요");
        }
        return s;
    }

    /** 뒤 4자리만 남기고 가린다(4자리 이하면 모두 가림). */
    static String mask(String digits) {
        int keep = digits.length() > VISIBLE ? VISIBLE : 0;
        return "*".repeat(digits.length() - keep) + digits.substring(digits.length() - keep);
    }

    private Account valid(String enterCd, long id, long empId, AccountRequest r, boolean withNo) {
        if (r == null || r.bankCode() == null || !BANK.matcher(r.bankCode().strip()).matches()) {
            throw PayrollInputException.badRequest("은행을 골라 주세요");
        }
        String holder = PayEmpInfoService.text(r.holderName(), HOLDER_MAX, "예금주");
        if (holder == null) {
            throw PayrollInputException.badRequest("예금주를 적어 주세요");
        }
        PayEmpInfoService.period(r.effectiveFrom(), r.effectiveTo());
        if (!store.bankExists(enterCd, r.bankCode().strip())) {
            throw PayrollInputException.badRequest("공통코드 관리의 은행(PAY_BANK)에 없는 코드예요: " + r.bankCode().strip());
        }
        String masked = withNo ? mask(normalize(r.accountNo())) : null;
        return new Account(id, empId, r.bankCode().strip(), masked, holder, r.effectiveFrom(), r.effectiveTo());
    }
}
