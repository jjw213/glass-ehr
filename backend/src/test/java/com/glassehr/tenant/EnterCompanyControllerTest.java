package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.auth.AuthInterceptor;
import com.glassehr.auth.TestAuthUsers;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** 로그인 화면 법인 목록은 식별된 고객사의 법인만(#153). 서브도메인 식별을 켠 설정(base-domain=glass-hr.example)으로 띄운다. */
@WebMvcTest(controllers = EnterCompanyController.class, properties = "glassehr.saas.base-domain=glass-hr.example")
@Import({TestAuthUsers.class, TenantIdentifier.class}) // 로그인 전에 불러야 하므로 사용자 헤더 없이 부른다
class EnterCompanyControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private EnterCompanyRepository repository;

    @MockitoBean
    private TenantRepository tenants;

    private static EnterCompany company(String cd, String name) {
        EnterCompany c = mock(EnterCompany.class);
        when(c.getEnterCd()).thenReturn(cd);
        when(c.getEnterName()).thenReturn(name);
        return c;
    }

    private static Tenant tenant(String id, String slug) {
        Tenant t = mock(Tenant.class);
        when(t.getTenantId()).thenReturn(id);
        when(t.getSlug()).thenReturn(slug);
        return t;
    }

    @BeforeEach
    void setUp() {
        when(tenants.findBySlug(any())).thenReturn(Optional.empty());
        Tenant t1 = tenant("T001", "t001");
        Tenant t2 = tenant("T002", "demo-b");
        when(tenants.findBySlug("t001")).thenReturn(Optional.of(t1));
        when(tenants.findBySlug("demo-b")).thenReturn(Optional.of(t2));
        List<EnterCompany> a = List.of(company("C001", "기본 법인(예시)"), company("C002", "둘째 법인(예시)"));
        List<EnterCompany> b = List.of(company("D001", "예시고객사 B 법인(예시)"));
        when(repository.findByTenantIdAndActiveTrueOrderBySortOrderAscEnterCdAsc("T001")).thenReturn(a);
        when(repository.findByTenantIdAndActiveTrueOrderBySortOrderAscEnterCdAsc("T002")).thenReturn(b);
    }

    private static MockHttpSession codeSession(String tenantId) {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(TenantIdentifier.SESSION_PRE_LOGIN_TENANT, tenantId);
        return s;
    }

    @Test
    void 회사_코드로_식별한_고객사의_사용중인_법인_코드와_이름만_준다() throws Exception {
        String body = mockMvc.perform(get("/api/enter-companies").session(codeSession("T001")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].enterCd").value("C001"))
                .andExpect(jsonPath("$[0].enterName").value("기본 법인(예시)"))
                .andExpect(jsonPath("$[1].enterCd").value("C002"))
                .andExpect(jsonPath("$[0].bizRegNo").doesNotExist())
                .andExpect(jsonPath("$[0].active").doesNotExist())
                .andExpect(jsonPath("$[0].sortOrder").doesNotExist())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        // 다른 고객사 법인 이름은 나오지 않는다.
        assertThat(body).doesNotContain("D001").doesNotContain("예시고객사 B");
    }

    @Test
    void 고객사가_정해지지_않으면_빈_목록이_아니라_400이고_어떤_법인_이름도_내보내지_않는다() throws Exception {
        String body = mockMvc.perform(get("/api/enter-companies"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("C001").doesNotContain("기본 법인").doesNotContain("예시고객사 B");
        // 기본 도메인 자체(서브도메인 없음)도 미식별.
        mockMvc.perform(get("/api/enter-companies").with(r -> {
            r.setServerName("glass-hr.example");
            return r;
        })).andExpect(status().isBadRequest());
        verify(repository, never()).findByTenantIdAndActiveTrueOrderBySortOrderAscEnterCdAsc(any());
    }

    @Test
    void 서브도메인이면_Host_로_고객사를_정하고_세션의_회사_코드보다_앞선다() throws Exception {
        String body = mockMvc.perform(get("/api/enter-companies").session(codeSession("T001")).with(r -> {
            r.setServerName("Demo-B.Glass-HR.example");
            return r;
        })).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].enterCd").value("D001"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain("C001").doesNotContain("기본 법인");
    }

    @Test
    void 기본_도메인_아래_없는_서브도메인은_회사_코드로_넘어가지_않고_400() throws Exception {
        mockMvc.perform(get("/api/enter-companies").session(codeSession("T001")).with(r -> {
            r.setServerName("nobody.glass-hr.example");
            return r;
        })).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/enter-companies").with(r -> {
            r.setServerName("a.demo-b.glass-hr.example");
            return r;
        })).andExpect(status().isBadRequest());
    }

    @Test
    void X_Forwarded_Host_는_신뢰_프록시_설정이_없으면_믿지_않는다() throws Exception {
        // 테스트는 forward-headers-strategy 를 켜지 않는다. 헤더로 서브도메인을 흉내 내도 식별되지 않는다.
        mockMvc.perform(get("/api/enter-companies").header("X-Forwarded-Host", "demo-b.glass-hr.example"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 로그인한_세션은_로그인한_고객사의_법인을_준다() throws Exception {
        MockHttpSession s = new MockHttpSession();
        s.setAttribute(AuthInterceptor.SESSION_LOGIN_ID, "hr1");
        s.setAttribute(AuthInterceptor.SESSION_TENANT_ID, "T002");
        // 로그인 세션의 고객사가 남아 있던 회사 코드보다 앞선다.
        s.setAttribute(TenantIdentifier.SESSION_PRE_LOGIN_TENANT, "T001");
        mockMvc.perform(get("/api/enter-companies").session(s)).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].enterCd").value("D001"));
    }
}
