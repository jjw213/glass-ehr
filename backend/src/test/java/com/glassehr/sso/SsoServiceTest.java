package com.glassehr.sso;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.sso.SsoConfigRepository.MatchBy;
import com.glassehr.sso.SsoConfigRepository.Stored;
import com.glassehr.tenant.EnterCompanyGate;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** SSO 설정 검사·비밀번호 정책·사원 연결 값(#205). 흐름 전체는 SsoOracleTest(가짜 OIDC 서버). */
class SsoServiceTest {

    private SsoConfigRepository configs;
    private OidcClient oidc;
    private EnterCompanyGate companies;
    private SsoService service;

    @BeforeEach
    void setUp() {
        configs = mock(SsoConfigRepository.class);
        oidc = mock(OidcClient.class);
        companies = mock(EnterCompanyGate.class);
        service = new SsoService(configs, oidc, mock(RrnCrypto.class), companies,
                Clock.fixed(Instant.parse("2026-12-04T00:00:00Z"), ZoneOffset.UTC));
    }

    private static Stored stored(MatchBy by, boolean enabled, boolean enforced) {
        return new Stored("T001", "https://idp.example", "c", new byte[] {1}, 1, by,
                by == MatchBy.EMP_NO ? "employee_number" : null,
                by == MatchBy.EMAIL ? List.of("a.example") : List.of(), enabled, enforced, "C001", "bg-admin");
    }

    private static IDTokenClaimsSet claims(Map<String, Object> extra) throws Exception {
        JWTClaimsSet.Builder b = new JWTClaimsSet.Builder().issuer("https://idp.example").subject("s").audience("c")
                .expirationTime(new java.util.Date(4_000_000_000_000L)).issueTime(new java.util.Date());
        extra.forEach(b::claim);
        return new IDTokenClaimsSet(b.build());
    }

    @Test
    void 이메일은_허용_도메인만_소문자로_받고_미검증이면_버린다() throws Exception {
        Stored c = stored(MatchBy.EMAIL, true, false);
        assertThat(SsoService.mappingValue(c, claims(Map.of("email", " Kim@A.Example ")))).isEqualTo("kim@a.example");
        assertThat(SsoService.mappingValue(c, claims(Map.of("email", "kim@a.example.evil.com")))).isNull();
        assertThat(SsoService.mappingValue(c, claims(Map.of("email", "kim@sub.a.example")))).isNull();
        assertThat(SsoService.mappingValue(c, claims(Map.of("email", "kim@a.example", "email_verified", false))))
                .isNull();
        assertThat(SsoService.mappingValue(c, claims(Map.of()))).isNull();
    }

    @Test
    void 사번은_설정한_클레임에서만_읽는다() throws Exception {
        Stored c = stored(MatchBy.EMP_NO, true, false);
        assertThat(SsoService.mappingValue(c, claims(Map.of("employee_number", "S01-1903-801"))))
                .isEqualTo("S01-1903-801");
        assertThat(SsoService.mappingValue(c, claims(Map.of("emp_no", "S01-1903-801")))).isNull();
    }

    @Test
    void SSO_강제면_비상용_계정만_비밀번호를_쓴다() {
        when(configs.find("T001")).thenReturn(Optional.of(stored(MatchBy.EMAIL, true, true)));
        assertThat(service.passwordAllowed("T001", "C001", "bg-admin")).isTrue();
        assertThat(service.passwordAllowed("T001", "C001", "kim")).isFalse();
        assertThat(service.passwordAllowed("T001", "C002", "bg-admin")).isFalse();
        when(configs.find("T001")).thenReturn(Optional.of(stored(MatchBy.EMAIL, true, false)));
        assertThat(service.passwordAllowed("T001", "C001", "kim")).isTrue();
        assertThat(service.passwordAllowed("T002", "D001", "kim")).isTrue();
    }

    @Test
    void 설정_검사() {
        when(configs.find("T001")).thenReturn(Optional.empty());
        // 처음 저장인데 secret 없음
        assertThatThrownBy(() -> service.save("T001", new SsoService.SaveRequest("https://idp.example", "c", null,
                MatchBy.EMAIL, null, List.of("a.example"), false, false, null, null), "adm"))
                .isInstanceOf(SsoService.SsoConfigException.class);
        // 이메일 매핑인데 도메인 없음
        assertThatThrownBy(() -> service.save("T001", new SsoService.SaveRequest("https://idp.example", "c", "s",
                MatchBy.EMAIL, null, List.of(), false, false, null, null), "adm"))
                .isInstanceOf(SsoService.SsoConfigException.class);
        // 잘못된 도메인
        assertThatThrownBy(() -> service.save("T001", new SsoService.SaveRequest("https://idp.example", "c", "s",
                MatchBy.EMAIL, null, List.of("@a.example"), false, false, null, null), "adm"))
                .isInstanceOf(SsoService.SsoConfigException.class);
        // 강제인데 비상용 계정 없음
        assertThatThrownBy(() -> service.save("T001", new SsoService.SaveRequest("https://idp.example", "c", "s",
                MatchBy.EMAIL, null, List.of("a.example"), true, true, null, null), "adm"))
                .isInstanceOf(SsoService.SsoConfigException.class);
        // 비상용 계정이 이 고객사 그룹 관리자가 아님
        when(configs.isActiveGroupAdminWithPassword("T001", "D001", "x")).thenReturn(false);
        assertThatThrownBy(() -> service.save("T001", new SsoService.SaveRequest("https://idp.example", "c", "s",
                MatchBy.EMAIL, null, List.of("a.example"), true, true, "D001", "x"), "adm"))
                .isInstanceOf(SsoService.SsoConfigException.class);
        verify(configs, never()).save(any(), any());
    }

    @Test
    void SSO를_끄는_저장은_발급자_DNS를_검사하지_않는다() {
        Stored old = stored(MatchBy.EMAIL, true, false);
        when(configs.find("T001")).thenReturn(Optional.of(old));

        service.save("T001", new SsoService.SaveRequest("https://unavailable.example", "c", null,
                MatchBy.EMAIL, null, List.of("a.example"), false, false, null, null), "adm");

        verify(oidc, never()).checkUrl(any());
        verify(oidc, never()).provider(any(), any());
        verify(configs).save(any(), any());
    }

    @Test
    void 비상용_계정의_법인이_로그인_불가능하면_강제_설정을_거부한다() {
        when(configs.find("T001")).thenReturn(Optional.empty());
        when(configs.isActiveGroupAdminWithPassword("T001", "D001", "bg-admin")).thenReturn(true);
        when(companies.allows("D001")).thenReturn(false);

        assertThatThrownBy(() -> service.save("T001", new SsoService.SaveRequest("https://idp.example", "c", "s",
                MatchBy.EMAIL, null, List.of("a.example"), true, true, "D001", "bg-admin"), "adm"))
                .isInstanceOf(SsoService.SsoConfigException.class)
                .hasMessage("비상용 계정의 법인은 로그인할 수 있는 사용 중 법인이어야 해요");
        verify(configs, never()).save(any(), any());
    }

    @Test
    void 식별한_고객사_밖_법인이면_시작하지_않는다() {
        when(configs.find("T001")).thenReturn(Optional.of(stored(MatchBy.EMAIL, true, false)));
        when(companies.allows("D001")).thenReturn(true);
        when(companies.tenantOf("D001")).thenReturn("T002");
        assertThatThrownBy(() -> service.start("T001", "D001", URI.create("http://localhost/cb")))
                .isInstanceOf(OidcClient.OidcException.class).extracting("code").isEqualTo("SSO_NO_MATCH");
        verify(oidc, never()).provider(any(), any());
    }

    @Test
    void 콜백은_세션의_state_와_고객사가_같고_만료_전이어야_한다() {
        SsoService.Pending p = new SsoService.Pending("T001", "C001", "st", "n", "v", "http://localhost/cb",
                Instant.parse("2026-12-04T00:00:00Z").getEpochSecond());
        assertThatThrownBy(() -> service.complete(p, "T001", "other", "code", "1.1.1.1"))
                .extracting("code").isEqualTo("SSO_STATE");
        assertThatThrownBy(() -> service.complete(p, "T002", "st", "code", "1.1.1.1"))
                .extracting("code").isEqualTo("SSO_STATE");
        assertThatThrownBy(() -> service.complete(null, "T001", "st", "code", "1.1.1.1"))
                .extracting("code").isEqualTo("SSO_STATE");
        SsoService.Pending old = new SsoService.Pending("T001", "C001", "st", "n", "v", "http://localhost/cb",
                Instant.parse("2026-12-03T23:49:00Z").getEpochSecond());
        assertThatThrownBy(() -> service.complete(old, "T001", "st", "code", "1.1.1.1"))
                .extracting("code").isEqualTo("SSO_STATE");
    }
}
