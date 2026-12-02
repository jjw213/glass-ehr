package com.glassehr.employee;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.tenant.EnterCompanyGate;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionOperations;

/**
 * 주민등록번호 서비스·고객사 키 단위 테스트용 메모리 가짜(#179). emp_rrn·tenant_key·법인→고객사를 메모리에 둔다.
 * C001·C003 은 T001, C002 는 T002.
 */
final class RrnFixture {

    static final Map<String, String> TENANT_OF = Map.of("C001", "T001", "C003", "T001", "C002", "T002");
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-12T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    final Map<Long, EmpRrn> store;
    final FakeKeyStore keyStore;
    final List<RrnAccessLog> logs;
    final RrnCrypto crypto;
    final EmpRrnRepository repo;
    final TenantRrnKeys keys;
    final RrnService service;
    final RrnKeyMigration migration;

    RrnFixture(RrnCrypto crypto) {
        this(crypto, new HashMap<>(), new FakeKeyStore(), new ArrayList<>());
    }

    private RrnFixture(RrnCrypto crypto, Map<Long, EmpRrn> store, FakeKeyStore keyStore, List<RrnAccessLog> logs) {
        this.crypto = crypto;
        this.store = store;
        this.keyStore = keyStore;
        this.logs = logs;
        this.repo = repo(store);
        EnterCompanyGate gate = mock(EnterCompanyGate.class);
        when(gate.tenantOf(any())).thenAnswer(inv -> TENANT_OF.get(inv.<String>getArgument(0)));
        this.keys = new TenantRrnKeys(keyStore, crypto, gate);
        RrnAccessLogRepository logRepo = mock(RrnAccessLogRepository.class);
        when(logRepo.save(any())).thenAnswer(inv -> {
            logs.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
        this.service = new RrnService(repo, crypto, keys, new RrnAccessLogger(logRepo), CLOCK);
        this.migration = new RrnKeyMigration(repo, keys, keyStore, crypto, TransactionOperations.withoutTransaction());
    }

    /** 같은 데이터(emp_rrn·tenant_key)에 다른 마스터 키 설정으로 뜬 서버. */
    RrnFixture withCrypto(RrnCrypto other) {
        return new RrnFixture(other, store, keyStore, logs);
    }

    /** #179 이전 방식(서버 마스터 키 직접, key_scope = SERVER)으로 저장된 행. */
    EmpRrn putLegacy(String enterCd, long empId, Rrn rrn) {
        EmpRrn row = new EmpRrn(enterCd, empId, crypto.encrypt(rrn, empId), rrn.masked(), crypto.hash(rrn), "old",
                LocalDateTime.of(2026, 1, 1, 9, 0));
        ReflectionTestUtils.setField(row, "keyScope", TenantRrnKeys.SCOPE_SERVER);
        store.put(empId, row);
        return row;
    }

    private static EmpRrnRepository repo(Map<Long, EmpRrn> store) {
        EmpRrnRepository repo = mock(EmpRrnRepository.class);
        when(repo.findByEnterCdAndEmpId(any(), anyLong())).thenAnswer(inv -> Optional
                .ofNullable(store.get(inv.<Long>getArgument(1))).filter(r -> r.getEnterCd().equals(inv.getArgument(0))));
        when(repo.saveAndFlush(any())).thenAnswer(inv -> {
            EmpRrn r = inv.getArgument(0);
            store.put(r.getEmpId(), r);
            return r;
        });
        when(repo.saveAllAndFlush(any())).thenAnswer(inv -> {
            List<EmpRrn> rows = inv.getArgument(0);
            rows.forEach(r -> store.put(r.getEmpId(), r));
            return rows;
        });
        when(repo.existsByEnterCdAndRrnHash(any(), any())).thenAnswer(inv -> {
            String ent = inv.getArgument(0);
            byte[] h = inv.getArgument(1);
            return store.values().stream().anyMatch(r -> r.getEnterCd().equals(ent) && Arrays.equals(r.getRrnHash(), h));
        });
        when(repo.existsByEnterCdAndRrnHashAndEmpIdNot(any(), any(), any())).thenAnswer(inv -> {
            String ent = inv.getArgument(0);
            byte[] h = inv.getArgument(1);
            Long id = inv.getArgument(2);
            return store.values().stream().anyMatch(r -> r.getEnterCd().equals(ent) && !r.getEmpId().equals(id)
                    && Arrays.equals(r.getRrnHash(), h));
        });
        when(repo.findPendingForTenant(anyString(), anyInt(), anyLong(), any())).thenAnswer(inv -> {
            long after = inv.getArgument(2);
            Pageable page = inv.getArgument(3);
            return rowsOf(store, inv.getArgument(0), pending(inv.getArgument(1))).stream()
                    .filter(r -> r.getEmpId() > after).sorted(Comparator.comparing(EmpRrn::getEmpId))
                    .limit(page.getPageSize()).toList();
        });
        when(repo.countForTenant(anyString())).thenAnswer(inv -> (long) rowsOf(store, inv.getArgument(0), r -> true).size());
        when(repo.countPendingForTenant(anyString(), anyInt()))
                .thenAnswer(inv -> (long) rowsOf(store, inv.getArgument(0), pending(inv.getArgument(1))).size());
        when(repo.countServerScopedForTenant(anyString())).thenAnswer(inv -> (long) rowsOf(store, inv.getArgument(0),
                r -> TenantRrnKeys.SCOPE_SERVER.equals(r.getKeyScope())).size());
        return repo;
    }

    private static Predicate<EmpRrn> pending(int version) {
        return r -> !TenantRrnKeys.SCOPE_TENANT.equals(r.getKeyScope()) || r.getKeyVersion() != version;
    }

    private static List<EmpRrn> rowsOf(Map<Long, EmpRrn> store, String tenantId, Predicate<EmpRrn> filter) {
        return store.values().stream().filter(r -> tenantId.equals(TENANT_OF.get(r.getEnterCd()))).filter(filter)
                .toList();
    }

    /** tenant_key 메모리 가짜. ACTIVE 하나·(고객사, 버전) 유일을 DB 처럼 지킨다. */
    static final class FakeKeyStore extends TenantKeyRepository {
        int lockCount;
        final List<Row> rows = new ArrayList<>();
        final Map<String, String> tenantStatus = new HashMap<>(Map.of("T001", "ACTIVE", "T002", "ACTIVE"));
        boolean failInsert;

        FakeKeyStore() {
            super(null);
        }

        @Override
        public List<Row> findByTenant(String tenantId) {
            return rows.stream().filter(r -> r.tenantId().equals(tenantId))
                    .sorted(Comparator.comparingInt(Row::keyVersion).reversed()).toList();
        }

        @Override
        public Optional<Row> find(String tenantId, int keyVersion) {
            return rows.stream().filter(r -> r.tenantId().equals(tenantId) && r.keyVersion() == keyVersion).findFirst();
        }

        @Override
        public List<Row> findNeedingRewrap(int currentMasterVersion) {
            return rows.stream().filter(r -> !"DESTROYED".equals(r.status()) && r.masterVersion() != currentMasterVersion)
                    .toList();
        }

        @Override
        public List<Row> findNeedingRewrap(String tenantId, int currentMasterVersion) {
            return rows.stream().filter(r -> r.tenantId().equals(tenantId) && !"DESTROYED".equals(r.status())
                    && r.masterVersion() != currentMasterVersion).toList();
        }

        @Override
        public List<String> tenantIds() {
            return tenantStatus.keySet().stream().sorted().toList();
        }

        @Override
        public boolean tenantExists(String tenantId) {
            return tenantStatus.containsKey(tenantId);
        }

        @Override
        public Optional<String> tenantStatus(String tenantId) {
            return Optional.ofNullable(tenantStatus.get(tenantId));
        }

        @Override
        public void lockTenant(String tenantId) {
            // 단위 테스트는 한 스레드에서 실행한다.
            lockCount++;
        }

        @Override
        public void insertActive(String tenantId, int keyVersion, byte[] wrappedDek, byte[] wrappedHmac,
                int masterVersion) {
            if (failInsert) {
                throw new IllegalStateException("가짜 DB 오류");
            }
            if (rows.stream().anyMatch(r -> r.tenantId().equals(tenantId)
                    && (r.keyVersion() == keyVersion || "ACTIVE".equals(r.status())))) {
                throw new DuplicateKeyException("pk_tenant_key / ux_tenant_key_active");
            }
            rows.add(new Row(tenantId, keyVersion, wrappedDek, wrappedHmac, masterVersion, "ACTIVE"));
        }

        @Override
        public int retireActive(String tenantId) {
            return replace(r -> r.tenantId().equals(tenantId) && "ACTIVE".equals(r.status()),
                    r -> new Row(r.tenantId(), r.keyVersion(), r.wrappedDek(), r.wrappedHmac(), r.masterVersion(),
                            "RETIRED"));
        }

        @Override
        public void rewrap(String tenantId, int keyVersion, byte[] wrappedDek, byte[] wrappedHmac, int masterVersion) {
            replace(r -> r.tenantId().equals(tenantId) && r.keyVersion() == keyVersion && !"DESTROYED".equals(r.status()),
                    r -> new Row(r.tenantId(), r.keyVersion(), wrappedDek, wrappedHmac, masterVersion, r.status()));
        }

        @Override
        public int destroy(String tenantId, boolean activeToo) {
            return replace(r -> r.tenantId().equals(tenantId)
                    && (activeToo ? !"DESTROYED".equals(r.status()) : "RETIRED".equals(r.status())),
                    r -> new Row(r.tenantId(), r.keyVersion(), null, null, null, "DESTROYED"));
        }

        @Override
        public int destroyRetiredBefore(String tenantId, int activeVersion) {
            return replace(r -> r.tenantId().equals(tenantId) && "RETIRED".equals(r.status())
                            && r.keyVersion() < activeVersion,
                    r -> new Row(r.tenantId(), r.keyVersion(), null, null, null, "DESTROYED"));
        }

        private int replace(Predicate<Row> match, java.util.function.UnaryOperator<Row> change) {
            int n = 0;
            for (int i = 0; i < rows.size(); i++) {
                if (match.test(rows.get(i))) {
                    rows.set(i, change.apply(rows.get(i)));
                    n++;
                }
            }
            return n;
        }
    }
}
