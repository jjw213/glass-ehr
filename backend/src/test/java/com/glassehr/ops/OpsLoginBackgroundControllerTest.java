package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.display.BackgroundPhotoController;
import com.glassehr.display.BackgroundPhotoService;
import com.glassehr.display.BackgroundPhotoService.Limits;
import com.glassehr.display.BackgroundPhotoService.PhotoRef;
import com.glassehr.display.BackgroundPhotoService.ServiceView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;

/**
 * 서비스 기본 로그인 배경(#412): 운영자 세션만 바꾸고(고객사 관리자 세션·세션 없음은 401) 변경은 운영자 감사 기록에
 * 누가·IP·해시만 남긴다(사진 본문 없음). 공개 조회는 고객사 정보 없이, 없으면 204·no-store. 가짜 아이디·해시만 쓴다.
 */
class OpsLoginBackgroundControllerTest {

    private static final String SHA = "c".repeat(64);
    private static final Limits LIMITS = new Limits(65, 90, 8 * 1024 * 1024, 2560);

    private final OpsAccountService accounts = mock(OpsAccountService.class);
    private final BackgroundPhotoService photos = mock(BackgroundPhotoService.class);
    private final OpsAudit audit = mock(OpsAudit.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        when(accounts.isActive("fake-ops")).thenReturn(true);
        List<HandlerMethodArgumentResolver> resolvers = new ArrayList<>();
        new OpsWebConfig(accounts).addArgumentResolvers(resolvers);
        mvc = MockMvcBuilders.standaloneSetup(new OpsLoginBackgroundController(photos, audit))
                .addInterceptors(new OpsAuthInterceptor(accounts))
                .setCustomArgumentResolvers(resolvers.toArray(new HandlerMethodArgumentResolver[0])).build();
        when(photos.service()).thenReturn(new ServiceView(
                new PhotoRef("/api/auth/default-login-background/" + SHA, null, "center", 70), LIMITS));
    }

    private static MockHttpSession opsSession() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(OpsAuthInterceptor.SESSION_OPS_LOGIN_ID, "fake-ops");
        return s;
    }

    /** 고객사 관리자(ADMIN) 세션. 운영자 API 는 고객사 세션으로 열리지 않는다. */
    private static MockHttpSession customerAdminSession() {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(AuthInterceptor.SESSION_LOGIN_ID, "fake-admin");
        s.setAttribute(AuthInterceptor.SESSION_ENTER_CD, "ZA");
        s.setAttribute(AuthInterceptor.SESSION_CURRENT_ENTER_CD, "ZA");
        s.setAttribute(AuthInterceptor.SESSION_TENANT_ID, "T-FAKE");
        return s;
    }

    private static MockMultipartFile file() {
        return new MockMultipartFile("file", "bg.jpg", "image/jpeg", new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2});
    }

    @Test
    void 고객사_관리자_세션이나_세션_없이는_조회_올리기_지우기_모두_401() throws Exception {
        for (MockHttpSession s : new MockHttpSession[] {customerAdminSession(), new MockHttpSession()}) {
            mvc.perform(get("/api/ops/login-background").session(s)).andExpect(status().isUnauthorized());
            mvc.perform(multipart("/api/ops/login-background").file(file()).session(s)
                    .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE))
                    .andExpect(status().isUnauthorized());
            mvc.perform(delete("/api/ops/login-background").session(s)
                    .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE))
                    .andExpect(status().isUnauthorized());
        }
        // 운영자 세션이어도 CSRF 헤더 없는 변경은 403.
        mvc.perform(delete("/api/ops/login-background").session(opsSession())).andExpect(status().isForbidden());
        verifyNoInteractions(photos, audit);
    }

    @Test
    void 운영자가_올리고_조절하고_지우면_감사_기록에_해시만_남는다() throws Exception {
        when(photos.saveService(any(), eq("top"), eq(70), eq("fake-ops"))).thenReturn(SHA);
        mvc.perform(get("/api/ops/login-background").session(opsSession())).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.limits.minDim").value(65));

        mvc.perform(multipart("/api/ops/login-background").file(file()).param("focus", "top").param("dim", "70")
                .session(opsSession()).header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)
                .with(r -> {
                    r.setRemoteAddr("198.51.100.7");
                    return r;
                }))
                .andExpect(status().isOk()).andExpect(jsonPath("$.photo.dim").value(70));
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(audit).record(eq("fake-ops"), isNull(), eq(OpsAudit.Action.SERVICE_BACKGROUND_SAVE), detail.capture(),
                eq("198.51.100.7"));
        assertThat(detail.getValue()).startsWith("올림").contains("sha256=" + SHA).hasSizeLessThan(200);

        when(photos.saveService(isNull(), eq("bottom"), eq(80), eq("fake-ops"))).thenReturn(SHA);
        mvc.perform(multipart("/api/ops/login-background").param("focus", "bottom").param("dim", "80")
                .session(opsSession()).header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE))
                .andExpect(status().isOk());
        verify(audit).record(eq("fake-ops"), isNull(), eq(OpsAudit.Action.SERVICE_BACKGROUND_SAVE),
                eq("조절 sha256=" + SHA + " focus=bottom dim=80"), any());

        when(photos.deleteService("fake-ops")).thenReturn(SHA);
        mvc.perform(delete("/api/ops/login-background").session(opsSession())
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE)).andExpect(status().isOk());
        verify(audit).record(eq("fake-ops"), isNull(), eq(OpsAudit.Action.SERVICE_BACKGROUND_DELETE),
                eq("sha256=" + SHA), any());
    }

    @Test
    void 처리기가_거부한_파일은_그_상태로_돌려주고_감사_기록을_남기지_않는다() throws Exception {
        when(photos.saveService(any(), any(), any(), eq("fake-ops"))).thenThrow(new com.glassehr.tenant.EnterImageService
                .ImageException(org.springframework.http.HttpStatus.UNSUPPORTED_MEDIA_TYPE, "PNG·JPG 파일만"));
        mvc.perform(multipart("/api/ops/login-background").file(file()).session(opsSession())
                .header(AuthInterceptor.CSRF_HEADER, AuthInterceptor.CSRF_HEADER_VALUE))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(audit);
    }

    @Test
    void 공개_기본_배경_조회는_고객사_정보_없이_없으면_204_no_store() throws Exception {
        MockMvc pub = MockMvcBuilders.standaloneSetup(new BackgroundPhotoController(photos, null)).build();
        when(photos.serviceLogin()).thenReturn(Optional.empty());
        pub.perform(get("/api/auth/default-login-background")).andExpect(status().isNoContent())
                .andExpect(header().string("Cache-Control", "no-store"));

        when(photos.serviceLogin()).thenReturn(Optional.of(new PhotoRef("/api/auth/default-login-background/" + SHA,
                "/api/auth/default-login-background/" + SHA + "?size=small", "center", 70)));
        String body = pub.perform(get("/api/auth/default-login-background")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("tenant").doesNotContain("enterCd").doesNotContain("T-FAKE");

        when(photos.serviceContent(SHA, true)).thenReturn(new byte[] {9});
        pub.perform(get("/api/auth/default-login-background/" + SHA).param("size", "small"))
                .andExpect(status().isOk()).andExpect(content().bytes(new byte[] {9}))
                .andExpect(header().string("Cache-Control", "max-age=31536000, private, immutable"));
    }
}
