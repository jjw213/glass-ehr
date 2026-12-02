package com.glassehr.employee;

import com.glassehr.tenant.EnterCompanyGate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * 고객사별 주민등록번호 키(봉투 암호화, #179, docs/rrn-design.md 7장, docs/saas-design.md 1장 T4).
 *
 * <ul>
 *   <li>개인정보 보호법 제29조(안전조치의무)·제24조의2 제2항: 주민등록번호는 암호화해 저장한다. 키 하나가 모든 고객사
 *       데이터를 열지 않도록 고객사마다 DEK(AES-256)와 중복 검사용 HMAC 키를 따로 만든다.</li>
 *   <li>두 키는 서버 마스터 키({@code RRN_ENC_KEYS} 현재 버전)로 감싸서 tenant_key 에만 둔다. 감쌀 때 AAD 에
 *       고객사·버전·용도를 넣어 다른 고객사 행으로 옮긴 감싼 키는 풀리지 않는다.</li>
 *   <li>고객사 키가 없으면 처음 저장할 때 만든다(버전 1).</li>
 *   <li>emp_rrn 행의 key_scope 가 SERVER 면 #179 이전 방식(마스터 키 직접)으로 읽는다. 이전 배치가 실패해도 계속 읽힌다.</li>
 * </ul>
 */
@Component
public class TenantRrnKeys {

    public static final String SCOPE_TENANT = "TENANT";
    public static final String SCOPE_SERVER = "SERVER";
    static final String ACTIVE = "ACTIVE";
    static final String DESTROYED = "DESTROYED";

    /** 풀어 낸 고객사 키 한 버전. 메모리에서만 쓰고 저장·로그하지 않는다. */
    public record DataKey(String tenantId, int version, byte[] dek, byte[] hmacKey) {
        @Override
        public String toString() {
            return "DataKey[tenantId=" + tenantId + ", version=" + version + "]";
        }
    }

    private final TenantKeyRepository store;
    private final RrnCrypto crypto;
    private final EnterCompanyGate gate;

    public TenantRrnKeys(TenantKeyRepository store, RrnCrypto crypto, EnterCompanyGate gate) {
        this.store = store;
        this.crypto = crypto;
        this.gate = gate;
    }

    /** 법인이 속한 고객사. 고객사는 법인으로만 정한다(saas-design.md 2.3). */
    public String tenantOf(String enterCd) {
        String tenantId = gate.tenantOf(enterCd);
        if (tenantId == null) {
            throw new IllegalStateException("법인의 고객사를 찾을 수 없어요");
        }
        return tenantId;
    }

    /** 주민등록번호 쓰기와 키 수명주기를 고객사 단위로 직렬화한다. */
    public void lockTenant(String tenantId) {
        store.lockTenant(tenantId);
    }

    /** 새로 암호화할 때 쓰는 키. 없으면 만든다. 파기된 고객사면 만들지 않고 거부한다. */
    public DataKey current(String tenantId) {
        List<TenantKeyRepository.Row> all = store.findByTenant(tenantId);
        Optional<TenantKeyRepository.Row> active = all.stream().filter(r -> ACTIVE.equals(r.status())).findFirst();
        if (active.isPresent()) {
            return unwrap(active.get());
        }
        if (all.stream().anyMatch(r -> DESTROYED.equals(r.status()))) {
            throw new RrnCrypto.KeyNotConfiguredException("이 고객사의 주민등록번호 키는 파기되었어요");
        }
        int next = all.isEmpty() ? 1 : all.get(0).keyVersion() + 1;
        try {
            return create(tenantId, next);
        } catch (DuplicateKeyException e) {
            // 동시에 다른 요청이 먼저 만들었다. 그 키를 쓴다.
            return store.findByTenant(tenantId).stream().filter(r -> ACTIVE.equals(r.status())).findFirst()
                    .map(this::unwrap).orElseThrow(() -> e);
        }
    }

    /** 지금 쓰는 키 버전. 키가 없으면 빈 값. */
    public Optional<Integer> activeVersion(String tenantId) {
        return store.findByTenant(tenantId).stream().filter(r -> ACTIVE.equals(r.status())).findFirst()
                .map(TenantKeyRepository.Row::keyVersion);
    }

    /** 그 버전의 키(파기 전 키만). */
    public Optional<DataKey> find(String tenantId, int version) {
        return store.find(tenantId, version).filter(r -> !DESTROYED.equals(r.status())).map(this::unwrap);
    }

    /** 파기 전 모든 키(ACTIVE·RETIRED). 재암호화 중에는 두 버전의 HMAC 으로 중복 검사를 해야 한다. */
    public List<DataKey> readable(String tenantId) {
        List<DataKey> keys = new ArrayList<>();
        for (TenantKeyRepository.Row r : store.findByTenant(tenantId)) {
            if (!DESTROYED.equals(r.status())) {
                keys.add(unwrap(r));
            }
        }
        return keys;
    }

    /** 저장된 행을 그 행의 키로 복호화한다(SERVER = 마스터 키 직접, TENANT = 고객사 DEK). */
    public Rrn open(EmpRrn row) {
        if (SCOPE_SERVER.equals(row.getKeyScope())) {
            return crypto.decrypt(row.getRrnEnc(), row.getKeyVersion(), row.getEmpId());
        }
        DataKey key = find(tenantOf(row.getEnterCd()), row.getKeyVersion()).orElseThrow(
                () -> new RrnCrypto.KeyNotConfiguredException("주민등록번호 고객사 키가 없어요(파기되었거나 없는 버전)"));
        return crypto.open(key.dek(), row.getRrnEnc(), row.getEmpId());
    }

    /**
     * DEK 교체: 지금 키를 RETIRED 로 두고 새 버전을 만든다. 옛 행은 재암호화 배치({@link RrnKeyMigration})가 옮길 때까지
     * RETIRED 키로 읽는다.
     */
    @Transactional
    public DataKey rotate(String tenantId) {
        store.lockTenant(tenantId);
        List<TenantKeyRepository.Row> all = store.findByTenant(tenantId);
        if (all.stream().anyMatch(r -> DESTROYED.equals(r.status()))
                && all.stream().noneMatch(r -> ACTIVE.equals(r.status()))) {
            throw new RrnCrypto.KeyNotConfiguredException("이 고객사의 주민등록번호 키는 파기되었어요");
        }
        int next = all.isEmpty() ? 1 : all.get(0).keyVersion() + 1;
        store.retireActive(tenantId);
        return create(tenantId, next);
    }

    /**
     * 마스터 키 교체: 다른 마스터 버전으로 감싼 키를 현재 마스터 키로 다시 감싼다. DEK 는 그대로라 주민등록번호는
     * 재암호화하지 않는다. 다시 감싼 키 수.
     */
    @Transactional
    public int rewrapAll() {
        int master = crypto.currentKeyVersion();
        int n = 0;
        for (TenantKeyRepository.Row r : store.findNeedingRewrap(master)) {
            DataKey k = unwrap(r);
            store.rewrap(r.tenantId(), r.keyVersion(), crypto.wrap(k.dek(), context(k, "dek")).cipherText(),
                    crypto.wrap(k.hmacKey(), context(k, "hmac")).cipherText(), master);
            n++;
        }
        return n;
    }

    /** 한 고객사의 키만 현재 마스터 키로 다시 감싼다. 호출자가 고객사별 트랜잭션을 경계로 삼는다. */
    public int rewrap(String tenantId) {
        store.lockTenant(tenantId);
        int master = crypto.currentKeyVersion();
        int n = 0;
        for (TenantKeyRepository.Row r : store.findNeedingRewrap(tenantId, master)) {
            DataKey k = unwrap(r);
            store.rewrap(r.tenantId(), r.keyVersion(), crypto.wrap(k.dek(), context(k, "dek")).cipherText(),
                    crypto.wrap(k.hmacKey(), context(k, "hmac")).cipherText(), master);
            n++;
        }
        return n;
    }

    private DataKey create(String tenantId, int version) {
        DataKey k = new DataKey(tenantId, version, crypto.newDataKey(), crypto.newDataKey());
        RrnCrypto.Sealed dek = crypto.wrap(k.dek(), context(k, "dek"));
        RrnCrypto.Sealed hmac = crypto.wrap(k.hmacKey(), context(k, "hmac"));
        store.insertActive(tenantId, version, dek.cipherText(), hmac.cipherText(), dek.keyVersion());
        return k;
    }

    private DataKey unwrap(TenantKeyRepository.Row r) {
        DataKey ctx = new DataKey(r.tenantId(), r.keyVersion(), null, null);
        return new DataKey(r.tenantId(), r.keyVersion(),
                crypto.unwrap(r.wrappedDek(), r.masterVersion(), context(ctx, "dek")),
                crypto.unwrap(r.wrappedHmac(), r.masterVersion(), context(ctx, "hmac")));
    }

    private static String context(DataKey k, String purpose) {
        return k.tenantId() + ":" + k.version() + ":" + purpose;
    }
}
