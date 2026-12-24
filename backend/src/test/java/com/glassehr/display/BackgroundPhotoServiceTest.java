package com.glassehr.display;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.SupportContext;
import com.glassehr.display.BackgroundPhotoStore.Meta;
import com.glassehr.tenant.EnterCompanyGate;
import com.glassehr.tenant.EnterImageService.ImageException;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingRepository;
import com.glassehr.tenant.EnterSettingTestSupport;
import com.glassehr.webhook.WebhookEvent;
import com.glassehr.webhook.WebhookEventType;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Optional;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * 배경 사진(#391): 본인만·그 법인만·로그인 배경은 같은 고객사만, 회사 고정·장면만 허용, 어둡게 하기 최소값.
 * 가짜 법인 코드 ZA·ZB, 가짜 아이디·고객사만 쓴다.
 */
class BackgroundPhotoServiceTest {

    private static final String SHA = "a".repeat(64);
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 24, 9, 0);

    private final EnterSettingRepository settingRepo = mock(EnterSettingRepository.class);
    private final BackgroundPhotoStore store = mock(BackgroundPhotoStore.class);
    private final EnterCompanyGate gate = mock(EnterCompanyGate.class);
    private final BackgroundPhotoProcessor processor = new BackgroundPhotoProcessor(8 * 1024 * 1024, 2560);
    private BackgroundPhotoService service;

    @BeforeEach
    void setUp() {
        var settings = EnterSettingTestSupport.withRepo(settingRepo, Map.of(
                EnterSettingKey.DESIGN_SCENE, 0, EnterSettingKey.DESIGN_NIGHT, 0,
                EnterSettingKey.DESIGN_PERSONAL_ALLOWED, 1, EnterSettingKey.DESIGN_PHOTO_ALLOWED, 1));
        when(settingRepo.findEffective(anyString(), anyString(), any())).thenReturn(Optional.empty());
        when(store.user(anyString(), anyString())).thenReturn(Optional.empty());
        when(store.company(anyString(), anyString())).thenReturn(Optional.empty());
        when(store.userContent(anyString(), anyString(), anyString(), anyBoolean())).thenReturn(Optional.empty());
        when(store.companyContent(anyString(), anyString(), anyString(), anyBoolean())).thenReturn(Optional.empty());
        service = new BackgroundPhotoService(store, processor, settings, gate, 55,
                Clock.fixed(Instant.parse("2026-12-24T00:00:00Z"), ZoneId.of("Asia/Seoul")));
    }

    private static AuthUser user(String enterCd, String loginId) {
        return new AuthUser("T-FAKE", enterCd, enterCd, loginId, null, java.util.Set.of(), java.util.Set.of(),
                java.util.Set.of(), "127.0.0.1");
    }

    private void company(String enterCd, EnterSettingKey key, int value) {
        when(settingRepo.findEffective(eq(enterCd), eq(key.name()), any())).thenReturn(Optional.of(value));
    }

    private static Meta meta(String sha) {
        return new Meta(sha, 100, 50, "center", 60, AT);
    }

    private static byte[] jpeg() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB), "jpeg", out);
        return out.toByteArray();
    }

    @Test
    void 내_사진_본문은_세션_본인_것만_찾는다_다른_사람_사진은_404() {
        when(store.userContent("ZA", "fake-a", SHA, false)).thenReturn(Optional.of(new byte[] {1}));
        assertThat(service.myContent(user("ZA", "fake-a"), SHA, false)).containsExactly(1);
        // 같은 해시라도 다른 사람(fake-b)의 세션으로는 fake-b 행만 찾는다 → 없음.
        assertThatThrownBy(() -> service.myContent(user("ZA", "fake-b"), SHA, false))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).userContent(eq("ZA"), eq("fake-a"), anyString(), eq(true));
    }

    @Test
    void 회사_사진_본문은_세션_현재_법인_것만_다른_법인_배경은_404() {
        when(store.companyContent("ZA", "APP", SHA, true)).thenReturn(Optional.of(new byte[] {2}));
        assertThat(service.companyContent(user("ZA", "fake-a"), "app", SHA, true)).containsExactly(2);
        assertThatThrownBy(() -> service.companyContent(user("ZB", "fake-b"), "app", SHA, true))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
    }

    @Test
    void 지원_중에는_대상자_개인_사진을_주지_않고_바꿀_수도_없다() throws IOException {
        AuthUser supported = user("ZA", "fake-a").withSupport(
                new SupportContext(1L, "fake-admin", null, "가짜 관리자", "가짜 대상자", AT));
        assertThatThrownBy(() -> service.myContent(supported, SHA, false))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        byte[] raw = jpeg();
        assertThatThrownBy(() -> service.saveMine(supported, raw, "center", 60))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.FORBIDDEN));
        verify(store, never()).userContent(anyString(), anyString(), anyString(), anyBoolean());
    }

    @Test
    void 로그인_배경은_회사_코드로_정한_고객사의_법인만_비어_있으면_앱_배경을_흐리게() {
        when(gate.allows("ZA")).thenReturn(true);
        when(gate.tenantOf("ZA")).thenReturn("T-FAKE");
        when(store.company("ZA", "APP")).thenReturn(Optional.of(meta(SHA)));

        var view = service.login("T-FAKE", "ZA").orElseThrow();
        assertThat(view.blur()).isTrue();
        assertThat(view.photo().url()).isEqualTo("/api/auth/login-background/ZA/" + SHA);
        // 다른 고객사·고객사 미정이면 없음(법인이 있는지도 알려 주지 않는다).
        assertThat(service.login("T-OTHER", "ZA")).isEmpty();
        assertThat(service.login(null, "ZA")).isEmpty();
        assertThatThrownBy(() -> service.loginContent("T-OTHER", "ZA", SHA, false))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));

        when(store.company("ZA", "LOGIN")).thenReturn(Optional.of(meta("b".repeat(64))));
        assertThat(service.login("T-FAKE", "ZA").orElseThrow().blur()).isFalse();
    }

    @Test
    void 회사_배경은_장면을_고른_사용자에게도_보이고_개인_허용이면_내_사진으로_바꾼다() {
        when(store.company("ZA", "APP")).thenReturn(Optional.of(meta(SHA)));
        assertThat(service.effective(user("ZA", "fake-a")).url()).isEqualTo("/api/backgrounds/app/" + SHA);

        when(store.photoUse("ZA", "fake-a")).thenReturn(true);
        when(store.user("ZA", "fake-a")).thenReturn(Optional.of(meta("c".repeat(64))));
        assertThat(service.effective(user("ZA", "fake-a")).url()).isEqualTo("/api/me/background-photo/" + "c".repeat(64));
        // 다른 사용자는 여전히 회사 배경
        assertThat(service.effective(user("ZA", "fake-b")).url()).isEqualTo("/api/backgrounds/app/" + SHA);
    }

    @Test
    void 회사_고정이거나_장면_선택만_허용이면_회사_배경이고_올릴_수_없다() throws IOException {
        when(store.company("ZA", "APP")).thenReturn(Optional.of(meta(SHA)));
        when(store.photoUse("ZA", "fake-a")).thenReturn(true);
        when(store.user("ZA", "fake-a")).thenReturn(Optional.of(meta("c".repeat(64))));
        byte[] raw = jpeg();

        company("ZA", EnterSettingKey.DESIGN_PHOTO_ALLOWED, 0);
        assertThat(service.effective(user("ZA", "fake-a")).url()).isEqualTo("/api/backgrounds/app/" + SHA);
        assertThat(service.my(user("ZA", "fake-a")).allowed()).isFalse();
        assertThatThrownBy(() -> service.saveMine(user("ZA", "fake-a"), raw, "center", 60))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));

        company("ZA", EnterSettingKey.DESIGN_PHOTO_ALLOWED, 1);
        company("ZA", EnterSettingKey.DESIGN_PERSONAL_ALLOWED, 0);
        assertThat(service.effective(user("ZA", "fake-a")).url()).isEqualTo("/api/backgrounds/app/" + SHA);
        assertThatThrownBy(() -> service.useMine(user("ZA", "fake-a"), true))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).saveUser(anyString(), anyString(), any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    void 올리면_세션_본인_행에_저장하고_내_사진을_고른다() throws IOException {
        service.saveMine(user("ZA", "fake-a"), jpeg(), "top", 70);
        verify(store).saveUser(eq("ZA"), eq("fake-a"), any(), anyString(), eq("top"), eq(70), any());
        verify(store).setPhotoUse(eq("ZA"), eq("fake-a"), eq(true), eq("sunset"), eq(false), any());
    }

    @Test
    void 어둡게_하기는_최소값보다_밝게_할_수_없고_초점은_위_가운데_아래만() throws IOException {
        byte[] raw = jpeg();
        assertThatThrownBy(() -> service.saveMine(user("ZA", "fake-a"), raw, "center", 54))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.saveCompany("ZA", "APP", raw, "center", 91, "fake-admin"))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        assertThatThrownBy(() -> service.saveCompany("ZA", "APP", raw, "left", 60, "fake-admin"))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        // 예전에 낮게 저장된 값도 내보낼 때 최소값으로 올린다.
        when(store.company("ZA", "APP")).thenReturn(Optional.of(new Meta(SHA, 1, 1, "center", 10, AT)));
        assertThat(service.effective(user("ZA", "fake-a")).dim()).isEqualTo(55);
    }

    // ---------------------------------------------------------------- 서비스 기본 로그인 배경(#412)

    @Test
    void 기본_로그인_배경은_같은_처리기로_위치_정보를_지우고_PNG_JPEG가_아니면_거부한다() throws IOException {
        byte[] gps = BackgroundPhotoProcessorTest.withExif(jpeg(), 6);
        String sha = service.saveService(gps, "bottom", 70, "fake-ops");
        org.mockito.ArgumentCaptor<BackgroundPhotoProcessor.Processed> saved =
                org.mockito.ArgumentCaptor.forClass(BackgroundPhotoProcessor.Processed.class);
        verify(store).saveService(saved.capture(), eq(sha), eq("bottom"), eq(70), eq("fake-ops"), any());
        byte[] mark = "FAKE-GPS-MARK".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        assertThat(BackgroundPhotoProcessorTest.contains(gps, mark)).isTrue();
        assertThat(BackgroundPhotoProcessorTest.contains(saved.getValue().large(), mark)).isFalse();
        assertThat(BackgroundPhotoProcessorTest.contains(saved.getValue().small(), mark)).isFalse();
        // 회전 적용: 40×20 → 20×40, 해시는 다시 인코딩한 큰 것의 내용 해시.
        assertThat(saved.getValue().width()).isEqualTo(20);
        assertThat(sha).isEqualTo(com.glassehr.tenant.EnterImageService.sha256(saved.getValue().large()));

        assertThatThrownBy(() -> service.saveService("GIF89a-fake".getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                "center", 60, "fake-ops"))
                .isInstanceOfSatisfying(ImageException.class,
                        e -> assertThat(e.status()).isEqualTo(HttpStatus.UNSUPPORTED_MEDIA_TYPE));
        assertThatThrownBy(() -> service.saveService(jpeg(), "center", 54, "fake-ops"))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        verify(store).saveService(any(), anyString(), anyString(), anyInt(), anyString(), any());
    }

    @Test
    void 기본_로그인_배경_조절은_사진이_있어야_하고_지우면_해시를_돌려준다() {
        when(store.styleService(anyString(), anyInt(), anyString(), any())).thenReturn(0);
        when(store.service()).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.saveService(null, "top", 60, "fake-ops"))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> service.deleteService("fake-ops"))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).deleteService();

        when(store.service()).thenReturn(Optional.of(meta(SHA)));
        when(store.styleService("top", 60, "fake-ops", LocalDateTime.of(2026, 12, 24, 9, 0))).thenReturn(1);
        assertThat(service.saveService(null, "top", 60, "fake-ops")).isEqualTo(SHA);
        assertThat(service.deleteService("fake-ops")).isEqualTo(SHA);
        verify(store).deleteService();
    }

    @Test
    void 공개_기본_배경_정보에는_고객사_정보가_없고_본문은_지금_해시만() {
        when(store.service()).thenReturn(Optional.empty());
        when(store.serviceContent(anyString(), anyBoolean())).thenReturn(Optional.empty());
        assertThat(service.serviceLogin()).isEmpty();

        when(store.service()).thenReturn(Optional.of(new Meta(SHA, 1, 1, "top", 10, AT)));
        when(store.serviceContent(SHA, true)).thenReturn(Optional.of(new byte[] {7}));
        var ref = service.serviceLogin().orElseThrow();
        assertThat(ref.url()).isEqualTo("/api/auth/default-login-background/" + SHA);
        assertThat(ref.smallUrl()).isEqualTo("/api/auth/default-login-background/" + SHA + "?size=small");
        assertThat(ref.dim()).isEqualTo(55); // 예전 낮은 값도 최소값으로
        assertThat(service.serviceContent(SHA, true)).containsExactly(7);
        assertThatThrownBy(() -> service.serviceContent("b".repeat(64), false))
                .isInstanceOfSatisfying(ImageException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.NOT_FOUND));
        verify(store, never()).company(anyString(), anyString());
    }

    @Test
    void 퇴직_처리하면_그_사원_계정의_개인_사진을_지운다() {
        service.onRetired(WebhookEvent.of("ZA", WebhookEventType.EMPLOYEE_RETIRED, 7L, 7L));
        verify(store).deleteForEmployee("ZA", 7L);
    }
}
