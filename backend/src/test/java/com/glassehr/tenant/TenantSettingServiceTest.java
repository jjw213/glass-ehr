package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.tenant.EnterSettingService.SettingException;
import com.glassehr.tenant.TenantSettingService.SettingView;
import com.glassehr.tenant.TenantSettingService.UpdateRequest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 고객사 설정(#172): 고객사별 값, 기본값, 범위 검사(DB 없이). */
class TenantSettingServiceTest {

    private TenantSettingRepository repo;
    private TenantSettingService service;

    @BeforeEach
    void setUp() {
        repo = mock(TenantSettingRepository.class);
        when(repo.find(anyString(), any())).thenReturn(Optional.empty());
        service = new TenantSettingService(repo,
                Map.of(TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS, 5, TenantSettingKey.AUTH_LOCK_MINUTES, 30),
                Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), ZoneId.of("Asia/Seoul")));
    }

    @Test
    void 고객사_값이_없으면_서버_기본값이고_고객사마다_다른_값을_쓴다() {
        when(repo.find("T002", TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS)).thenReturn(Optional.of(8));
        when(repo.find("T002", TenantSettingKey.AUTH_LOCK_MINUTES)).thenReturn(Optional.of(90));
        assertThat(service.value("T001", TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS)).isEqualTo(5);
        assertThat(service.lockDuration("T001")).isEqualTo(Duration.ofMinutes(30));
        assertThat(service.value("T002", TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS)).isEqualTo(8);
        assertThat(service.lockDuration("T002")).isEqualTo(Duration.ofMinutes(90));
        assertThat(service.value(null, TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS)).isEqualTo(5);
    }

    @Test
    void 범위_밖_소수_없는_키는_거부하고_저장하지_않는다() {
        for (String v : new String[] {"2", "11", "4.5"}) {
            assertThatThrownBy(() -> service.update("T001", "AUTH_MAX_FAILED_ATTEMPTS",
                    new UpdateRequest(new BigDecimal(v)), "admin"))
                    .isInstanceOfSatisfying(SettingException.class,
                            e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThatThrownBy(() -> service.update("T001", "AUTH_LOCK_MINUTES", new UpdateRequest(BigDecimal.ZERO), "admin"))
                .isInstanceOf(SettingException.class);
        assertThatThrownBy(() -> service.update("T001", "NOPE", new UpdateRequest(BigDecimal.ONE), "admin"))
                .isInstanceOfSatisfying(SettingException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(repo, never()).update(anyString(), any(), anyInt(), anyString(), any());
    }

    @Test
    void 범위_안이면_저장하고_화면값을_돌려준다() {
        TenantSettingRepository.Row before = new TenantSettingRepository.Row(Map.of(), null);
        TenantSettingRepository.Row after = new TenantSettingRepository.Row(
                Map.of(TenantSettingKey.AUTH_MAX_FAILED_ATTEMPTS, 10), "admin");
        when(repo.lockRow("T001")).thenReturn(Optional.of(before));
        when(repo.findRow("T001")).thenReturn(Optional.of(after));
        var view = service.update("T001", "AUTH_MAX_FAILED_ATTEMPTS", new UpdateRequest(BigDecimal.TEN), "admin");
        verify(repo).update(anyString(), any(), anyInt(), anyString(), any());
        SettingView attempts = view.settings().get(0);
        assertThat(attempts.value()).isEqualTo(10);
        assertThat(attempts.defaultValue()).isEqualTo(5);
        assertThat(attempts.custom()).isTrue();
        assertThat(view.settings().get(1).custom()).isFalse();
        assertThat(view.settings().get(1).value()).isEqualTo(30);
    }

    @Test
    void 없는_고객사는_404() {
        when(repo.findRow("T404")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.list("T404")).isInstanceOfSatisfying(SettingException.class,
                e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }
}
