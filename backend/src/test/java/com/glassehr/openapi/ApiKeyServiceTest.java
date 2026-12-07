package com.glassehr.openapi;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.glassehr.auth.AuthUser;
import com.glassehr.openapi.ApiKeyService.ApiKeyException;
import com.glassehr.openapi.ApiKeyService.IssueRequest;
import com.glassehr.tenant.EnterCompanyGate;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;

/** API 키 발급 입력 검사·키 형식·범위 저장 형식(#203). DB 가 필요한 발급·폐기·격리는 TenantIsolationTest(Oracle). */
class ApiKeyServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    /** 2026-12-03 09:00 서울 */
    private final ApiKeyService service = new ApiKeyService(jdbc, mock(EnterCompanyGate.class),
            Clock.fixed(Instant.parse("2026-12-03T00:00:00Z"), ZoneId.of("Asia/Seoul")));
    private final AuthUser admin = new AuthUser("T001", "C001", "C001", "admin", null, Set.of("GROUP_ADMIN"),
            Set.of(), Set.of(), "127.0.0.1");

    private void rejects(IssueRequest req, String message) {
        assertThatThrownBy(() -> service.issue(admin, req)).isInstanceOf(ApiKeyException.class)
                .hasMessageContaining(message)
                .satisfies(e -> assertThat(((ApiKeyException) e).status()).isEqualTo(HttpStatus.BAD_REQUEST));
    }

    @Test
    void 발급_입력을_검사한다() {
        LocalDate tomorrow = LocalDate.of(2026, 12, 4);
        rejects(new IssueRequest(" ", List.of("ORG_READ"), tomorrow, null), "키 이름");
        rejects(new IssueRequest("x".repeat(51), List.of("ORG_READ"), tomorrow, null), "키 이름");
        rejects(new IssueRequest("연동", List.of(), tomorrow, null), "권한 범위");
        rejects(new IssueRequest("연동", List.of("RRN_READ"), tomorrow, null), "모르는 권한 범위");
        // 만료일: 내일 ~ 오늘 + 365일
        rejects(new IssueRequest("연동", List.of("ORG_READ"), LocalDate.of(2026, 12, 3), null), "만료일");
        rejects(new IssueRequest("연동", List.of("ORG_READ"), LocalDate.of(2027, 12, 4), null), "만료일");
        rejects(new IssueRequest("연동", List.of("ORG_READ"), null, null), "만료일");
        rejects(new IssueRequest("연동", List.of("ORG_READ"), tomorrow, 0), "호출 한도");
        rejects(new IssueRequest("연동", List.of("ORG_READ"), tomorrow, 601), "호출 한도");
        verifyNoInteractions(jdbc);
    }

    @Test
    void 형식이_틀린_키는_DB를_보지_않고_모르는_키로_본다() {
        assertThat(service.authenticate(null).principal()).isNull();
        assertThat(service.authenticate("gk_short").keyId()).isNull();
        assertThat(service.authenticate("xx_abcdefghijkl_" + "x".repeat(43)).keyId()).isNull();
        verifyNoInteractions(jdbc);
    }

    @Test
    void 해시는_SHA256_16진수_64자다() {
        assertThat(ApiKeyService.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void 범위는_enum_순서로_저장하고_모르는_코드는_버린다() {
        assertThat(ApiKeyScope.join(EnumSet.of(ApiKeyScope.ATTENDANCE_READ, ApiKeyScope.EMPLOYEE_READ)))
                .isEqualTo("EMPLOYEE_READ,ATTENDANCE_READ");
        assertThat(ApiKeyScope.parse("ORG_READ,GONE")).containsExactly(ApiKeyScope.ORG_READ);
    }
}
