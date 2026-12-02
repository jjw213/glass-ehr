package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.employee.RrnAccessLog.Purpose;
import java.util.Arrays;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 고객사별 주민등록번호 키(봉투 암호화, #179): 고객사 사이 키 분리, DEK 교체·재암호화, 마스터 키 교체 다시 감싸기,
 * 기존(SERVER) 데이터 이전, 계약 종료 파기. 저장소는 메모리 가짜({@link RrnFixture}).
 */
class TenantRrnKeyTest {

    private static final Rrn R1 = Rrn.parse("000000-0000001");
    private static final Rrn R2 = Rrn.parse("000000-0000002");
    private static final RequestActor HR = new RequestActor("tester", RequestActor.Role.HR, "127.0.0.1", "C001");

    private RrnFixture f;

    @BeforeEach
    void setUp() {
        f = new RrnFixture(RrnCryptoTest.crypto());
    }

    private Rrn reveal(RrnFixture fx, String enterCd, long empId) {
        return fx.service.reveal(enterCd, empId, HR, Purpose.VIEW);
    }

    @Test
    void 고객사_A의_DEK로_B의_주민번호를_풀_수_없다() {
        f.service.save("C001", 1L, R1, HR); // T001
        f.service.save("C002", 2L, R1, HR); // T002
        TenantRrnKeys.DataKey a = f.keys.current("T001");
        TenantRrnKeys.DataKey b = f.keys.current("T002");
        assertThat(a.dek()).isNotEqualTo(b.dek());
        assertThat(a.hmacKey()).isNotEqualTo(b.hmacKey());

        EmpRrn rowB = f.store.get(2L);
        assertThat(rowB.getKeyScope()).isEqualTo(TenantRrnKeys.SCOPE_TENANT);
        assertThat(f.crypto.open(b.dek(), rowB.getRrnEnc(), 2L)).isEqualTo(R1);
        assertThatThrownBy(() -> f.crypto.open(a.dek(), rowB.getRrnEnc(), 2L)).isInstanceOf(IllegalStateException.class);
        // 서버 마스터 키만으로도 고객사 행은 풀리지 않는다(마스터 키는 DEK 를 감쌀 뿐)
        assertThatThrownBy(() -> f.crypto.decrypt(rowB.getRrnEnc(), 1, 2L)).isInstanceOf(IllegalStateException.class);
        // HMAC 도 고객사별이라 고객사 사이에 같은 번호인지 해시로 비교되지 않는다
        assertThat(f.store.get(1L).getRrnHash()).isNotEqualTo(rowB.getRrnHash());
    }

    @Test
    void 감싼_키를_다른_고객사_행으로_옮기면_풀리지_않고_DB에는_평문_키가_없다() {
        f.service.save("C001", 1L, R1, HR);
        f.service.save("C002", 2L, R1, HR);
        TenantKeyRepository.Row t2 = f.keyStore.find("T002", 1).orElseThrow();
        TenantRrnKeys.DataKey b = f.keys.current("T002");
        assertThat(t2.wrappedDek()).isNotEqualTo(b.dek());
        assertThat(indexOf(t2.wrappedDek(), b.dek())).isNegative();
        assertThatThrownBy(() -> f.crypto.unwrap(t2.wrappedDek(), t2.masterVersion(), "T001:1:dek"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> f.crypto.unwrap(t2.wrappedDek(), t2.masterVersion(), "T002:1:hmac"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(f.keys.current("T002").toString()).doesNotContain(Arrays.toString(b.dek()));
    }

    @Test
    void 같은_고객사의_법인은_같은_키를_쓰고_키는_처음_저장할_때_한_번만_만든다() {
        f.service.save("C001", 1L, R1, HR);
        f.service.save("C003", 3L, R2, HR);
        assertThat(f.keyStore.findByTenant("T001")).singleElement()
                .satisfies(r -> assertThat(r.status()).isEqualTo("ACTIVE"));
        assertThat(f.store.get(1L).getKeyVersion()).isEqualTo(1);
        assertThat(f.store.get(3L).getKeyVersion()).isEqualTo(1);
    }

    @Test
    void DEK_교체_후_재암호화하고_조회가_정상이며_옛_DEK는_파기된다() {
        f.service.save("C001", 1L, R1, HR);
        f.service.save("C003", 3L, R2, HR);
        f.service.save("C002", 2L, R1, HR);
        byte[] oldEnc = f.store.get(1L).getRrnEnc();
        byte[] oldHash = f.store.get(1L).getRrnHash();

        RrnKeyMigration.Progress p = f.migration.rotate("T001");

        assertThat(p).isEqualTo(new RrnKeyMigration.Progress("T001", 2, 2, 0, 0));
        assertThat(f.store.get(1L).getKeyVersion()).isEqualTo(2);
        assertThat(f.store.get(1L).getRrnEnc()).isNotEqualTo(oldEnc);
        assertThat(f.store.get(1L).getRrnHash()).isNotEqualTo(oldHash);
        assertThat(f.store.get(1L).getUpdatedBy()).isEqualTo("tester"); // 재암호화는 내용 변경이 아니다
        assertThat(reveal(f, "C001", 1L)).isEqualTo(R1);
        assertThat(reveal(f, "C003", 3L)).isEqualTo(R2);
        assertThat(f.keyStore.find("T001", 1).orElseThrow().status()).isEqualTo("DESTROYED");
        assertThat(f.keyStore.find("T001", 2).orElseThrow().status()).isEqualTo("ACTIVE");
        // 다른 고객사는 그대로
        assertThat(f.store.get(2L).getKeyVersion()).isEqualTo(1);
        assertThat(f.keyStore.find("T002", 1).orElseThrow().status()).isEqualTo("ACTIVE");
        assertThat(reveal(f, "C002", 2L)).isEqualTo(R1);
        // 교체 뒤에도 중복 검사는 된다
        assertThatThrownBy(() -> f.service.save("C001", 9L, R1, HR)).isInstanceOfSatisfying(EmployeeException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
    }

    @Test
    void 교체_뒤_재암호화_전에도_옛_키로_읽히고_중복_검사가_된다() {
        f.service.save("C001", 1L, R1, HR);
        f.keys.rotate("T001");

        assertThat(f.migration.progress("T001")).isEqualTo(new RrnKeyMigration.Progress("T001", 2, 1, 1, 0));
        assertThat(reveal(f, "C001", 1L)).isEqualTo(R1);
        assertThat(f.service.isRegistered("C001", R1)).isTrue();
        assertThatThrownBy(() -> f.service.save("C001", 9L, R1, HR)).isInstanceOf(EmployeeException.class);
        f.service.save("C001", 4L, R2, HR);
        assertThat(f.store.get(4L).getKeyVersion()).isEqualTo(2);
    }

    @Test
    void 기존_SERVER_데이터는_기동_배치로_고객사_DEK로_옮겨지고_조회가_그대로다() {
        f.putLegacy("C001", 1L, R1);
        f.putLegacy("C002", 2L, R2);
        byte[] legacyHash = f.store.get(1L).getRrnHash();
        // 이전 전에도 서버 키로 읽히고 중복 검사가 된다
        assertThat(reveal(f, "C001", 1L)).isEqualTo(R1);
        assertThat(f.service.isRegistered("C001", R1)).isTrue();
        assertThat(f.migration.progress("T001").pending()).isEqualTo(1);

        f.migration.migrateAll();

        assertThat(f.store.values()).allSatisfy(r -> {
            assertThat(r.getKeyScope()).isEqualTo(TenantRrnKeys.SCOPE_TENANT);
            assertThat(r.getKeyVersion()).isEqualTo(1);
        });
        assertThat(f.store.get(1L).getRrnHash()).isNotEqualTo(legacyHash);
        assertThat(reveal(f, "C001", 1L)).isEqualTo(R1);
        assertThat(reveal(f, "C002", 2L)).isEqualTo(R2);
        assertThat(f.service.isRegistered("C001", R1)).isTrue();
        assertThat(f.migration.progress("T001")).isEqualTo(new RrnKeyMigration.Progress("T001", 1, 1, 0, 0));
        // 이전한 행은 서버 마스터 키만으로 풀리지 않는다
        assertThatThrownBy(() -> f.crypto.decrypt(f.store.get(1L).getRrnEnc(), 1, 1L))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 이전이_실패해도_기동은_계속되고_옛_키로_계속_읽힌다() {
        f.putLegacy("C001", 1L, R1);
        f.keyStore.failInsert = true;

        f.migration.migrateAll(); // 예외 없이 끝난다

        assertThat(f.store.get(1L).getKeyScope()).isEqualTo(TenantRrnKeys.SCOPE_SERVER);
        assertThat(reveal(f, "C001", 1L)).isEqualTo(R1);
    }

    @Test
    void 풀리지_않는_행은_건너뛰고_남기며_옛_키는_파기하지_않는다() {
        f.service.save("C001", 1L, R1, HR);
        f.service.save("C001", 2L, R2, HR);
        byte[] broken = f.store.get(2L).getRrnEnc().clone();
        broken[broken.length - 1] ^= 1;
        org.springframework.test.util.ReflectionTestUtils.setField(f.store.get(2L), "rrnEnc", broken);

        RrnKeyMigration.Progress p = f.migration.rotate("T001");

        assertThat(p.failed()).isEqualTo(1);
        assertThat(p.pending()).isEqualTo(1);
        assertThat(f.store.get(1L).getKeyVersion()).isEqualTo(2);
        assertThat(f.keyStore.find("T001", 1).orElseThrow().status()).isEqualTo("RETIRED");
    }

    @Test
    void 마스터_키_교체는_DEK를_다시_감싸기만_하고_주민번호는_재암호화하지_않는다() {
        f.service.save("C001", 1L, R1, HR);
        byte[] enc = f.store.get(1L).getRrnEnc();
        RrnFixture both = f.withCrypto(new RrnCrypto("1:" + RrnCryptoTest.key(1) + ",2:" + RrnCryptoTest.key(2), "2",
                RrnCryptoTest.key(9)));

        assertThat(both.keys.rewrapAll()).isEqualTo(1);

        assertThat(f.keyStore.find("T001", 1).orElseThrow().masterVersion()).isEqualTo(2);
        assertThat(f.store.get(1L).getRrnEnc()).isEqualTo(enc);
        // 옛 마스터 키를 빼도 읽힌다
        RrnFixture onlyNew = f.withCrypto(new RrnCrypto("2:" + RrnCryptoTest.key(2), "2", RrnCryptoTest.key(9)));
        assertThat(reveal(onlyNew, "C001", 1L)).isEqualTo(R1);
        assertThat(onlyNew.keys.rewrapAll()).isZero();
    }

    @Test
    void 한_고객사의_키_재감싸기가_실패해도_다른_고객사는_계속_이전한다() {
        f.service.save("C001", 1L, R1, HR);
        f.service.save("C002", 2L, R2, HR);
        TenantKeyRepository.Row broken = f.keyStore.find("T001", 1).orElseThrow();
        byte[] damaged = broken.wrappedDek().clone();
        damaged[damaged.length - 1] ^= 1;
        int index = f.keyStore.rows.indexOf(broken);
        f.keyStore.rows.set(index, new TenantKeyRepository.Row(broken.tenantId(), broken.keyVersion(), damaged,
                broken.wrappedHmac(), broken.masterVersion(), broken.status()));
        RrnFixture rotated = f.withCrypto(new RrnCrypto(
                "1:" + RrnCryptoTest.key(1) + ",2:" + RrnCryptoTest.key(2), "2", RrnCryptoTest.key(9)));

        rotated.migration.migrateAll();

        assertThat(f.keyStore.find("T001", 1).orElseThrow().masterVersion()).isEqualTo(1);
        assertThat(f.keyStore.find("T002", 1).orElseThrow().masterVersion()).isEqualTo(2);
        assertThat(reveal(rotated, "C002", 2L)).isEqualTo(R2);
    }

    @Test
    void 계약_종료_고객사만_키를_파기하고_파기하면_다시_풀_수_없다() {
        f.putLegacy("C001", 1L, R1);
        f.service.save("C001", 2L, R2, HR);
        f.service.save("C002", 3L, R1, HR);

        assertThatThrownBy(() -> f.migration.destroy("T001")).isInstanceOf(RrnKeyMigration.Conflict.class);
        f.keyStore.tenantStatus.put("T001", "TERMINATED");
        // 서버 키로 암호화된 옛 행이 남아 있으면 키를 지워도 풀 수 있으므로 거부
        assertThatThrownBy(() -> f.migration.destroy("T001")).isInstanceOf(RrnKeyMigration.Conflict.class)
                .hasMessageContaining("재암호화");
        f.migration.reencrypt("T001");

        f.migration.destroy("T001");

        assertThat(f.keyStore.findByTenant("T001")).allSatisfy(r -> {
            assertThat(r.status()).isEqualTo("DESTROYED");
            assertThat(r.wrappedDek()).isNull();
            assertThat(r.wrappedHmac()).isNull();
        });
        assertThatThrownBy(() -> reveal(f, "C001", 2L)).isInstanceOf(RrnCrypto.KeyNotConfiguredException.class);
        assertThatThrownBy(() -> f.keys.current("T001")).isInstanceOf(RrnCrypto.KeyNotConfiguredException.class);
        f.migration.migrateAll(); // 파기한 고객사에 새 키를 만들지 않는다
        assertThat(f.keyStore.findByTenant("T001")).allSatisfy(r -> assertThat(r.status()).isEqualTo("DESTROYED"));
        // 다른 고객사는 그대로
        assertThat(reveal(f, "C002", 3L)).isEqualTo(R1);
    }

    private static int indexOf(byte[] haystack, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= haystack.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }
}
