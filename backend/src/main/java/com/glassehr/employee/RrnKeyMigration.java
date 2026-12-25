package com.glassehr.employee;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 고객사 주민등록번호 재암호화 배치·진행률·암호학적 파기(#179, docs/rrn-design.md 7장).
 *
 * <ul>
 *   <li>옮길 행: 고객사 법인들의 emp_rrn 중 SERVER(#179 이전, 마스터 키 직접) 행과 지금 키가 아닌 버전의 TENANT 행.
 *       애플리케이션에서 복호화해 지금 DEK 로 다시 암호화하고 HMAC 도 지금 키로 다시 계산한다(SQL 로 복호화하지 않는다).</li>
 *   <li>한 묶음({@link #BATCH}행)씩 따로 커밋한다. 풀지 못한 행은 건너뛰고(로그에는 emp_id 만) 원래 키로 계속 읽힌다.</li>
 *   <li>모두 옮겨지면 RETIRED 키를 파기한다(옛 DEK 가 남아 있을 이유가 없다).</li>
 * </ul>
 */
@Service
public class RrnKeyMigration {

    private static final Logger log = LoggerFactory.getLogger(RrnKeyMigration.class);
    static final int BATCH = 200;

    /** 진행률. activeKeyVersion 은 키가 아직 없으면 null, pending = 지금 키로 옮겨야 하는 행 수. */
    public record Progress(String tenantId, Integer activeKeyVersion, long total, long pending, int failed) {
    }

    /** 운영자 요청을 받을 수 없는 상태(409). */
    public static class Conflict extends RuntimeException {
        Conflict(String message) {
            super(message);
        }
    }

    private record BatchResult(long lastEmpId, int rows, int failed) {
    }

    private final EmpRrnRepository rrns;
    private final TenantRrnKeys keys;
    private final TenantKeyRepository store;
    private final RrnCrypto crypto;
    private final TransactionOperations tx;
    private final List<TenantKeyedData> others;

    public RrnKeyMigration(EmpRrnRepository rrns, TenantRrnKeys keys, TenantKeyRepository store, RrnCrypto crypto,
            TransactionOperations tx) {
        this(rrns, keys, store, crypto, tx, List.of());
    }

    /** others: 같은 고객사 키로 암호화한 다른 표(급여 지급 계좌 등). 진행률·재암호화·옛 키 파기 판단에 함께 든다. */
    @Autowired
    public RrnKeyMigration(EmpRrnRepository rrns, TenantRrnKeys keys, TenantKeyRepository store, RrnCrypto crypto,
            TransactionOperations tx, ObjectProvider<TenantKeyedData> others) {
        this(rrns, keys, store, crypto, tx, others.orderedStream().toList());
    }

    public RrnKeyMigration(EmpRrnRepository rrns, TenantRrnKeys keys, TenantKeyRepository store, RrnCrypto crypto,
            TransactionOperations tx, List<TenantKeyedData> others) {
        this.rrns = rrns;
        this.keys = keys;
        this.store = store;
        this.crypto = crypto;
        this.tx = tx;
        this.others = List.copyOf(others);
    }

    public Progress progress(String tenantId) {
        return progress(tenantId, 0);
    }

    private Progress progress(String tenantId, int failed) {
        Integer active = keys.activeVersion(tenantId).orElse(null);
        long total = rrns.countForTenant(tenantId);
        long pending = active == null ? total : rrns.countPendingForTenant(tenantId, active);
        for (TenantKeyedData d : others) {
            long n = d.countForTenant(tenantId);
            total += n;
            pending += active == null ? n : d.countPendingForTenant(tenantId, active);
        }
        return new Progress(tenantId, active, total, pending, failed);
    }

    /** DEK 교체 후 그 고객사 주민등록번호를 모두 새 DEK 로 옮긴다. */
    public Progress rotate(String tenantId) {
        keys.rotate(tenantId);
        return reencrypt(tenantId);
    }

    /**
     * 지금 키로 옮겨야 하는 행을 모두 옮긴다(묶음마다 커밋). 실패한 행이 없으면 RETIRED 키를 파기한다.
     */
    public Progress reencrypt(String tenantId) {
        long after = 0;
        int failed = 0;
        while (true) {
            final long from = after;
            BatchResult r = tx.execute(s -> batch(tenantId, from));
            if (r == null || r.rows() == 0) {
                break;
            }
            after = r.lastEmpId();
            failed += r.failed();
        }
        // 같은 키로 암호화한 다른 표도 옮긴다. 하나라도 남으면 finish 가 옛 키를 파기하지 않는다.
        for (TenantKeyedData d : others) {
            long last = 0;
            while (true) {
                final long from = last;
                TenantKeyedData.Batch b = tx.execute(s -> {
                    store.lockTenant(tenantId);
                    return d.reencrypt(tenantId, keys, keys.current(tenantId), from, BATCH);
                });
                if (b == null || b.rows() == 0) {
                    break;
                }
                last = b.lastId();
                failed += b.failed();
            }
        }
        final int failures = failed;
        return tx.execute(s -> finish(tenantId, failures));
    }

    private BatchResult batch(String tenantId, long after) {
        store.lockTenant(tenantId);
        TenantRrnKeys.DataKey current = keys.current(tenantId);
        List<EmpRrn> rows = rrns.findPendingForTenant(tenantId, current.version(), after, PageRequest.of(0, BATCH));
        List<EmpRrn> changed = new ArrayList<>();
        int failed = 0;
        long last = after;
        for (EmpRrn row : rows) {
            last = row.getEmpId();
            try {
                Rrn rrn = keys.open(row);
                row.reseal(new RrnCrypto.Sealed(crypto.seal(current.dek(), rrn, row.getEmpId()), current.version()),
                        crypto.hash(current.hmacKey(), rrn));
                changed.add(row);
            } catch (RuntimeException e) {
                // 원래 키로 계속 읽히도록 그대로 둔다. 번호·키 값은 남기지 않는다.
                failed++;
                log.warn("주민등록번호 재암호화 실패: tenant={}, empId={}, {}", tenantId, row.getEmpId(),
                        e.getClass().getSimpleName());
            }
        }
        rrns.saveAllAndFlush(changed);
        return new BatchResult(last, rows.size(), failed);
    }

    private Progress finish(String tenantId, int failed) {
        store.lockTenant(tenantId);
        Progress p = progress(tenantId, failed);
        if (failed == 0 && p.pending() == 0 && p.activeKeyVersion() != null) {
            store.destroyRetiredBefore(tenantId, p.activeKeyVersion());
        }
        return p;
    }

    /**
     * 계약 종료 고객사의 키를 파기한다(감싼 DEK·HMAC 키 삭제 = 암호학적 파기). 고객사 상태가 TERMINATED 여야 하고,
     * 마스터 키로 직접 암호화한 옛 행(SERVER)이 남아 있으면 키를 지워도 풀 수 있으므로 거부한다.
     * 보존 기간이 지났는지는 사람이 판단한다(saas-design.md 2.2 — 기간은 후속 이슈에서 조문 확인).
     */
    public void destroy(String tenantId) {
        tx.executeWithoutResult(s -> destroyLocked(tenantId));
    }

    private void destroyLocked(String tenantId) {
        store.lockTenant(tenantId);
        String status = store.tenantStatus(tenantId).orElseThrow(() -> new Conflict("고객사가 없어요"));
        if (!"TERMINATED".equals(status)) {
            throw new Conflict("계약 종료(TERMINATED) 고객사만 키를 파기할 수 있어요");
        }
        if (rrns.countServerScopedForTenant(tenantId) > 0) {
            throw new Conflict("서버 키로 암호화된 옛 주민등록번호가 남아 있어요. 재암호화를 먼저 끝내 주세요");
        }
        store.destroy(tenantId, true);
    }

    /**
     * 서비스 기동 시 1회: 마스터 키 교체분을 다시 감싸고, 고객사마다 옮길 행이 있으면 옮긴다. 실패해도 기동은 막지 않는다
     * (옮기지 못한 행은 원래 키로 읽힌다). 키 설정이 없으면 아무것도 하지 않는다.
     */
    public void migrateAll() {
        if (!crypto.configured()) {
            return;
        }
        for (String tenantId : store.tenantIds()) {
            try {
                Integer rewrapped = tx.execute(s -> keys.rewrap(tenantId));
                if (rewrapped != null && rewrapped > 0) {
                    log.info("고객사 {} 주민등록번호 키 {}개를 현재 마스터 키로 다시 감쌌어요", tenantId, rewrapped);
                }
                List<TenantKeyRepository.Row> all = store.findByTenant(tenantId);
                if (all.stream().noneMatch(r -> TenantRrnKeys.ACTIVE.equals(r.status()))
                        && all.stream().anyMatch(r -> TenantRrnKeys.DESTROYED.equals(r.status()))) {
                    continue; // 파기한 고객사는 새 키를 만들지 않는다
                }
                Progress p = progress(tenantId);
                if (p.pending() > 0) {
                    Progress done = reencrypt(tenantId);
                    log.info("고객사 {} 주민등록번호 재암호화: 전체 {}건, 남은 {}건, 실패 {}건", tenantId, done.total(),
                            done.pending(), done.failed());
                }
            } catch (RuntimeException e) {
                log.warn("고객사 {} 주민등록번호 재암호화를 건너뛰었어요: {}", tenantId, e.getClass().getSimpleName());
            }
        }
    }
}
