package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 급여 계산(PayCalcService.calculate)은 한 트랜잭션 안에서 회사 설정·비과세 한도를 읽고, 값이 없으면 예외를 잡아 경고로 바꾼다.
 * 그 읽기 전용 조회가 예외로 바깥 트랜잭션을 rollback-only 로 만들면 끝에 UnexpectedRollbackException(500)이 난다
 * (2026-12-27 운영: 고용안정 보험료 구간 PAY_EI_STABILITY_TIER 미설정). 잡은 뒤에도 커밋돼야 한다.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class ReadOnlyLookupRollbackOracleTest {

    @Autowired
    private EnterSettingService settings;

    @Autowired
    private PayItemService items;

    @Autowired
    private PlatformTransactionManager txm;

    @Test
    void 읽기_전용_조회의_예외를_잡으면_바깥_트랜잭션은_그대로_커밋된다() {
        TransactionTemplate tx = new TransactionTemplate(txm);
        assertThatCode(() -> tx.executeWithoutResult(s -> {
            try {
                settings.value("C001", EnterSettingKey.PAY_EI_STABILITY_TIER, LocalDate.of(2026, 12, 1));
            } catch (RuntimeException expected) {
                // 회사가 아직 고르지 않은 설정 — 급여 계산은 경고로 바꾼다
            }
            try {
                items.nontaxLimit("NO_SUCH_KIND", LocalDate.of(2026, 12, 1));
            } catch (RuntimeException expected) {
                // 없는 비과세 종류
            }
        })).doesNotThrowAnyException();
    }

    @Test
    void 조회_자체는_여전히_값_없음을_알린다() {
        assertThatThrownBy(() -> items.nontaxLimit("NO_SUCH_KIND", LocalDate.of(2026, 12, 1)))
                .isInstanceOf(RuntimeException.class);
    }
}
