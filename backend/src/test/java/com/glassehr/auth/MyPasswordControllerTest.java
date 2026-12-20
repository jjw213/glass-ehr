package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.MapSession;
import org.springframework.session.Session;

/** 비밀번호를 바꾸면 지금 세션은 두고 같은 계정(주체 법인:아이디)의 다른 세션만 끝낸다(#255). */
class MyPasswordControllerTest {

    private static final AuthUser ME = new AuthUser("T001", "C002", "C001", "u1", 1L, Set.of(AuthUser.ROLE_EMPLOYEE),
            Set.of(), Set.of(), "10.0.0.1");

    @SuppressWarnings("unchecked")
    private static ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> provider(
            FindByIndexNameSessionRepository<MapSession> repo) {
        ObjectProvider<FindByIndexNameSessionRepository<? extends Session>> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn((FindByIndexNameSessionRepository) repo);
        return p;
    }

    @SuppressWarnings("unchecked")
    private static FindByIndexNameSessionRepository<MapSession> repoWith(String... ids) {
        FindByIndexNameSessionRepository<MapSession> repo = mock(FindByIndexNameSessionRepository.class);
        Map<String, MapSession> found = new LinkedHashMap<>();
        for (String id : ids) {
            found.put(id, new MapSession(id));
        }
        when(repo.findByPrincipalName(anyString())).thenReturn(Map.of());
        when(repo.findByPrincipalName("C001:u1")).thenReturn(found);
        return repo;
    }

    private static MockHttpServletRequest requestWithSession(String id) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setSession(new MockHttpSession(null, id));
        return req;
    }

    @Test
    void 성공하면_지금_세션은_두고_다른_세션은_모두_지운다() {
        MyPasswordService service = mock(MyPasswordService.class);
        FindByIndexNameSessionRepository<MapSession> repo = repoWith("current", "phone", "laptop");
        MyPasswordController c = new MyPasswordController(service, provider(repo));
        MockHttpServletRequest req = requestWithSession("current");

        ResponseEntity<Void> res = c.change(new MyPasswordController.ChangeRequest("old-pass-1", "new-pass-2"), ME, req);

        assertThat(res.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        verify(service).change(ME, "old-pass-1", "new-pass-2");
        // 법인 전환 중(현재 C002)이어도 계정은 로그인한 법인 C001 의 것이다.
        verify(repo).findByPrincipalName("C001:u1");
        verify(repo).deleteById("phone");
        verify(repo).deleteById("laptop");
        verify(repo, never()).deleteById("current");
        assertThat(req.getSession(false)).isNotNull();
        assertThat(((MockHttpSession) req.getSession(false)).isInvalid()).isFalse();
    }

    @Test
    void 실패하면_다른_세션도_건드리지_않는다() {
        MyPasswordService service = mock(MyPasswordService.class);
        doThrow(new MyPasswordService.ChangeException(HttpStatus.BAD_REQUEST, "현재 비밀번호가 맞지 않아요"))
                .when(service).change(any(), any(), any());
        FindByIndexNameSessionRepository<MapSession> repo = repoWith("current", "phone");
        MyPasswordController c = new MyPasswordController(service, provider(repo));
        try {
            c.change(new MyPasswordController.ChangeRequest("bad", "new-pass-2"), ME, requestWithSession("current"));
        } catch (MyPasswordService.ChangeException e) {
            assertThat(c.failed(e).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(c.failed(e).getBody()).containsEntry("error", "현재 비밀번호가 맞지 않아요");
        }
        verify(repo, never()).deleteById(anyString());
    }

    @Test
    void 요청_본문은_로그에_원문이_찍히지_않는다() {
        assertThat(new MyPasswordController.ChangeRequest("old-pass-1", "new-pass-2").toString())
                .doesNotContain("old-pass-1").doesNotContain("new-pass-2");
    }
}
