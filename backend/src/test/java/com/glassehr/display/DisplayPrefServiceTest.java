package com.glassehr.display;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.SupportContext;
import com.glassehr.display.DisplayPrefRepository.Pref;
import com.glassehr.display.DisplayPrefService.DisplayException;
import com.glassehr.display.DisplayPrefService.DisplayView;
import com.glassehr.display.DisplayPrefService.SaveRequest;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingRepository;
import com.glassehr.tenant.EnterSettingTestSupport;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 화면 설정 적용 순서·고정·본인만·지원 전환·법인 격리(#390). 가짜 법인 코드 ZA·ZB, 가짜 아이디만 쓴다. */
class DisplayPrefServiceTest {

    private final EnterSettingRepository settingRepo = mock(EnterSettingRepository.class);
    private final DisplayPrefRepository repo = mock(DisplayPrefRepository.class);
    private DisplayPrefService service;

    @BeforeEach
    void setUp() {
        // 제품 기본값: 노을·야간 끔·개인 변경 허용(application.yml glassehr.design.*).
        var settings = EnterSettingTestSupport.withRepo(settingRepo, Map.of(
                EnterSettingKey.DESIGN_SCENE, 0, EnterSettingKey.DESIGN_NIGHT, 0,
                EnterSettingKey.DESIGN_PERSONAL_ALLOWED, 1));
        service = new DisplayPrefService(repo, settings, Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneOffset.UTC));
        when(settingRepo.findEffective(anyString(), anyString(), any())).thenReturn(Optional.empty());
        when(repo.find(anyString(), anyString())).thenReturn(Optional.empty());
    }

    private static AuthUser user(String enterCd, String homeEnterCd, String loginId) {
        return new AuthUser("T001", enterCd, homeEnterCd, loginId, null, java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of(), "127.0.0.1");
    }

    private void company(String enterCd, EnterSettingKey key, int value) {
        when(settingRepo.findEffective(eq(enterCd), eq(key.name()), any())).thenReturn(Optional.of(value));
    }

    @Test
    void 아무것도_정하지_않으면_제품_기본값_노을() {
        assertThat(service.view(user("ZA", "ZA", "fake-a"))).isEqualTo(new DisplayView("sunset", false, false, true));
    }

    @Test
    void 내_값이_없으면_회사_기본값_있으면_내_값() {
        company("ZA", EnterSettingKey.DESIGN_SCENE, 1);
        company("ZA", EnterSettingKey.DESIGN_NIGHT, 1);
        assertThat(service.view(user("ZA", "ZA", "fake-a"))).isEqualTo(new DisplayView("dawn", true, false, true));

        when(repo.find("ZA", "fake-a")).thenReturn(Optional.of(new Pref("sunset", false)));
        assertThat(service.view(user("ZA", "ZA", "fake-a"))).isEqualTo(new DisplayView("sunset", false, false, true));
    }

    @Test
    void 회사가_고정하면_회사_값_풀면_내_값이_다시_살아난다() {
        when(repo.find("ZA", "fake-a")).thenReturn(Optional.of(new Pref("dawn", true)));
        company("ZA", EnterSettingKey.DESIGN_SCENE, 2);
        company("ZA", EnterSettingKey.DESIGN_PERSONAL_ALLOWED, 0);
        assertThat(service.view(user("ZA", "ZA", "fake-a"))).isEqualTo(new DisplayView("night", false, true, false));
        assertThatThrownBy(() -> service.save(user("ZA", "ZA", "fake-a"), new SaveRequest("sunset", false)))
                .isInstanceOfSatisfying(DisplayException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(repo, never()).save(anyString(), anyString(), any(), any());

        company("ZA", EnterSettingKey.DESIGN_PERSONAL_ALLOWED, 1);
        assertThat(service.view(user("ZA", "ZA", "fake-a"))).isEqualTo(new DisplayView("dawn", true, false, true));
    }

    @Test
    void 다른_법인의_고정과_기본값은_섞이지_않는다() {
        company("ZB", EnterSettingKey.DESIGN_PERSONAL_ALLOWED, 0);
        company("ZB", EnterSettingKey.DESIGN_SCENE, 2);
        when(repo.find("ZA", "fake-a")).thenReturn(Optional.of(new Pref("dawn", false)));
        assertThat(service.view(user("ZA", "ZA", "fake-a"))).isEqualTo(new DisplayView("dawn", false, false, true));
        assertThat(service.view(user("ZA", "ZA", "fake-other"))).isEqualTo(new DisplayView("sunset", false, false, true));
        assertThat(service.view(user("ZB", "ZB", "fake-b"))).isEqualTo(new DisplayView("night", false, true, false));
        // 그룹 관리자가 ZB 로 전환하면 ZB 의 고정을 따르고, 풀린 법인이면 내(주체 법인 ZA) 값을 쓴다.
        assertThat(service.view(user("ZB", "ZA", "fake-a"))).isEqualTo(new DisplayView("night", false, true, false));
    }

    @Test
    void 저장은_본인_행_주체_법인과_로그인_ID로() {
        AuthUser me = user("ZB", "ZA", "fake-a");
        service.save(me, new SaveRequest("dawn", true));
        verify(repo).save(eq("ZA"), eq("fake-a"), eq(new Pref("dawn", true)), any());
    }

    @Test
    void 잘못된_값은_400() {
        AuthUser me = user("ZA", "ZA", "fake-a");
        for (SaveRequest bad : new SaveRequest[] {null, new SaveRequest("noon", false), new SaveRequest("dawn", null),
                new SaveRequest(null, true)}) {
            assertThatThrownBy(() -> service.save(me, bad)).isInstanceOfSatisfying(DisplayException.class,
                    e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        verify(repo, never()).save(anyString(), anyString(), any(), any());
    }

    @Test
    void 지원_전환_중에는_개인_값을_읽지_않고_바꿀_수_없다() {
        when(repo.find("ZA", "fake-a")).thenReturn(Optional.of(new Pref("dawn", true)));
        AuthUser supported = user("ZA", "ZA", "fake-a").withSupport(
                new SupportContext(1L, "fake-admin", null, "가짜 관리자", "가짜 대상자", LocalDateTime.of(2026, 12, 24, 18, 0)));
        assertThat(service.view(supported)).isEqualTo(new DisplayView("sunset", false, false, false));
        assertThatThrownBy(() -> service.save(supported, new SaveRequest("night", true)))
                .isInstanceOfSatisfying(DisplayException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(repo, never()).save(anyString(), anyString(), any(), any());
    }
}
