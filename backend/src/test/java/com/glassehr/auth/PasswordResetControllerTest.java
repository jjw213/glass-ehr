package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.tenant.TenantIdentifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.MapSession;
import org.springframework.session.Session;

/** 비밀번호 찾기 API(#257): 바꾸면 그 계정 세션을 모두 끝내고, 요청 응답에는 메일 주소·토큰이 없다. */
class PasswordResetControllerTest {

    private final PasswordResetService service = mock(PasswordResetService.class);
    private final PasswordResetMailer mailer = mock(PasswordResetMailer.class);
    private final TenantIdentifier tenants = mock(TenantIdentifier.class);

    @SuppressWarnings({"unchecked", "rawtypes"})
    private FindByIndexNameSessionRepository<MapSession> repo() {
        FindByIndexNameSessionRepository<MapSession> repo = mock(FindByIndexNameSessionRepository.class);
        Map<String, MapSession> found = new LinkedHashMap<>();
        found.put("phone", new MapSession("phone"));
        found.put("laptop", new MapSession("laptop"));
        when(repo.findByPrincipalName(anyString())).thenReturn(Map.of());
        when(repo.findByPrincipalName("C001:emp1")).thenReturn(found);
        return repo;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private PasswordResetController controller(FindByIndexNameSessionRepository<MapSession> repo) {
        ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn((FindByIndexNameSessionRepository) repo);
        return new PasswordResetController(service, mailer, tenants, p);
    }

    @Test
    void 바꾸면_그_계정_세션을_모두_끝낸다() {
        FindByIndexNameSessionRepository<MapSession> repo = repo();
        when(tenants.identify(any())).thenReturn(
                Optional.of(new TenantIdentifier.Identified("T001", TenantIdentifier.Source.HOST)));
        when(service.confirm(eq("T001"), eq("tok"), eq("Newpass#2026"), any()))
                .thenReturn(new PasswordResetService.Changed("C001", "emp1"));

        ResponseEntity<Void> res = controller(repo).confirm(
                new PasswordResetController.ConfirmRequest("tok", "Newpass#2026"), new MockHttpServletRequest());

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(repo).deleteById("phone");
        verify(repo).deleteById("laptop");
    }

    @Test
    void 회사_코드로_정한_고객사는_링크_확인에_쓰지_않는다() {
        FindByIndexNameSessionRepository<MapSession> repo = repo();
        when(tenants.identify(any())).thenReturn(
                Optional.of(new TenantIdentifier.Identified("T002", TenantIdentifier.Source.CODE)));
        when(service.confirm(eq(null), anyString(), anyString(), any()))
                .thenReturn(new PasswordResetService.Changed("C001", "emp1"));
        controller(repo).confirm(new PasswordResetController.ConfirmRequest("tok", "Newpass#2026"),
                new MockHttpServletRequest());
        verify(service).confirm(eq(null), eq("tok"), eq("Newpass#2026"), any());
    }

    @Test
    void 실패하면_세션을_건드리지_않는다() {
        FindByIndexNameSessionRepository<MapSession> repo = repo();
        when(tenants.identify(any())).thenReturn(Optional.empty());
        when(service.confirm(any(), any(), any(), any())).thenThrow(new PasswordResetService.ResetException(
                HttpStatus.BAD_REQUEST, "INVALID_TOKEN", PasswordResetService.INVALID_LINK));
        PasswordResetController c = controller(repo);
        try {
            c.confirm(new PasswordResetController.ConfirmRequest("tok", "x"), new MockHttpServletRequest());
        } catch (PasswordResetService.ResetException e) {
            assertThat(c.failed(e).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(c.failed(e).getBody()).containsEntry("code", "INVALID_TOKEN");
        }
        verify(repo, never()).deleteById(anyString());
    }

    @Test
    void 요청_응답은_보냈든_안_보냈든_같고_메일은_따로_보낸다() {
        when(service.enabled()).thenReturn(true);
        when(tenants.tenantIdOf(any())).thenReturn("T001");
        PasswordResetMailer.Mail mail = new PasswordResetMailer.Mail("emp1@example.com", "고객사", "법인",
                "https://x/reset-password?token=abc", 30);
        when(service.request(eq("T001"), eq("C001"), eq("emp1"), any()))
                .thenReturn(new PasswordResetService.RequestResult(PasswordResetService.Outcome.SENT, Optional.of(mail)));
        when(service.request(eq("T001"), eq("C001"), eq("ghost"), any()))
                .thenReturn(new PasswordResetService.RequestResult(PasswordResetService.Outcome.SENT, Optional.empty()));
        PasswordResetController c = controller(repo());

        ResponseEntity<?> a = c.request(new PasswordResetController.ResetRequest("C001", "emp1"),
                new MockHttpServletRequest());
        ResponseEntity<?> b = c.request(new PasswordResetController.ResetRequest("C001", "ghost"),
                new MockHttpServletRequest());

        assertThat(a.getStatusCode()).isEqualTo(b.getStatusCode());
        assertThat(a.getBody()).isEqualTo(b.getBody());
        assertThat(String.valueOf(a.getBody())).doesNotContain("example.com").doesNotContain("token");
        verify(mailer).sendAsync(mail);
    }

    @Test
    void 고객사가_정해지지_않으면_400() {
        when(service.enabled()).thenReturn(true);
        when(tenants.tenantIdOf(any())).thenReturn(null);
        ResponseEntity<?> r = controller(repo()).request(new PasswordResetController.ResetRequest("C001", "emp1"),
                new MockHttpServletRequest());
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verify(service, never()).request(any(), any(), any(), any());
    }

    @Test
    void 요청_본문은_로그에_원문이_찍히지_않는다() {
        assertThat(new PasswordResetController.ConfirmRequest("secret-token", "Newpass#2026").toString())
                .doesNotContain("secret-token").doesNotContain("Newpass#2026");
    }
}
