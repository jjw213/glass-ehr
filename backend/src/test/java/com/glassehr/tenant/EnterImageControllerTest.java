package com.glassehr.tenant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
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

import com.glassehr.auth.TestAuth;
import com.glassehr.auth.TestAuthUsers;
import com.glassehr.tenant.EnterImageService.ImageException;
import com.glassehr.tenant.EnterImageStore.Content;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 법인 이미지 API(#370): 관리 권한만 조회·올리기·지우기, 법인은 세션 값만 쓴다, 거부 사유 전달. */
@WebMvcTest(EnterImageController.class)
@Import(TestAuth.class)
class EnterImageControllerTest {

    private static final MockMultipartFile FILE = new MockMultipartFile("file", "logo.png", "image/png", new byte[] {1});

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private EnterImageService service;

    @Test
    void 일반_사원은_목록_미리보기_올리기_지우기_모두_못_한다() throws Exception {
        mvc.perform(get("/api/enter-images").header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        mvc.perform(get("/api/enter-images/SEAL").header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        mvc.perform(multipart("/api/enter-images/SEAL").file(FILE).header("X-Actor-Id", "emp1"))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/enter-images/SEAL").header("X-Actor-Id", "emp1")).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void 관리자는_세션_법인의_이미지만_올리고_본다() throws Exception {
        mvc.perform(multipart("/api/enter-images/LOGO").file(FILE).param("enterCd", "ZZ02"))
                .andExpect(status().isOk());
        verify(service).upload(eq(TestAuthUsers.C001), eq("LOGO"), eq(new byte[] {1}), anyString(), any());
        verify(service, never()).upload(eq("ZZ02"), any(), any(), any(), any());

        when(service.content(TestAuthUsers.C001, "SEAL")).thenReturn(new Content("image/png", new byte[] {7, 8}));
        mvc.perform(get("/api/enter-images/SEAL")).andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(content().bytes(new byte[] {7, 8}))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", "no-store"));

        mvc.perform(delete("/api/enter-images/SEAL")).andExpect(status().isNoContent());
        verify(service).delete(eq(TestAuthUsers.C001), eq("SEAL"), anyString(), any());
    }

    @Test
    void 형식_위반은_사유와_함께_거부() throws Exception {
        when(service.upload(any(), any(), any(), any(), any())).thenThrow(
                new ImageException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "로고 이미지는 PNG·JPG 파일만 올릴 수 있어요"));
        mvc.perform(multipart("/api/enter-images/LOGO").file(FILE)).andExpect(status().isUnsupportedMediaType())
                .andExpect(jsonPath("$.error").value("로고 이미지는 PNG·JPG 파일만 올릴 수 있어요"));
    }
}
