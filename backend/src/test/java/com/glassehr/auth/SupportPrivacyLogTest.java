package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.glassehr.employee.RequestActor;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * 지원 전환 중 민감정보 열람 기록(#198, docs/support-login-design.md 4.3). 전환 중이면 accessor = 실제로 본 관리자,
 * subject = 화면의 대상자, support_id 가 남고, 평소에는 둘 다 비어 있다. 호출처(PrivacyAccessLogger.log)는 그대로다.
 */
class SupportPrivacyLogTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-03T01:00:00Z"), ZoneId.of("Asia/Seoul"));

    private final AuthUser plain = new AuthUser("T001", "C001", "C001", "emp1", 5L, Set.of("EMPLOYEE"),
            EnumSet.of(Permission.EMP_READ_SELF), Set.of(), "127.0.0.1");
    private final AuthUser subject = plain.withSupport(new SupportContext(77L, "boss", 1L, "관리자예시", "사원예시",
            LocalDateTime.of(2026, 12, 3, 10, 30)));

    private final PrivacyAccessLogRepository repo = mock(PrivacyAccessLogRepository.class);
    private final PrivacyAccessLogger logger = new PrivacyAccessLogger(repo,
            mock(com.glassehr.tenant.EnterCompanyRepository.class), CLOCK);

    private List<PrivacyAccessLog> saved(int n) {
        ArgumentCaptor<PrivacyAccessLog> c = ArgumentCaptor.forClass(PrivacyAccessLog.class);
        verify(repo, org.mockito.Mockito.times(n)).save(c.capture());
        return c.getAllValues();
    }

    @Test
    void 전환_중_열람은_관리자와_대상자를_함께_남긴다() {
        logger.log(subject, 5L, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, "/api/employees/5");
        logger.logEach(subject, List.of(5L, 6L), PrivacyAccessLog.Item.EMP_LIST, PrivacyAccessLog.Action.DOWNLOAD,
                "/api/employees/export");
        for (PrivacyAccessLog l : saved(3)) {
            assertThat(l.getAccessorId()).isEqualTo("boss");
            assertThat(l.getSubjectLoginId()).isEqualTo("emp1");
            assertThat(l.getSupportId()).isEqualTo(77L);
        }
        assertThat(PrivacyLogService.supportNote(77L, "emp1")).isEqualTo("지원 전환 중(대상자 emp1)");
    }

    @Test
    void 전환이_아니면_지원_전환_열은_비어_있다() {
        logger.log(plain, 5L, PrivacyAccessLog.Item.EMP_PERSONAL, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, "/api/employees/5");
        PrivacyAccessLog l = saved(1).get(0);
        assertThat(l.getAccessorId()).isEqualTo("emp1");
        assertThat(l.getSupportId()).isNull();
        assertThat(l.getSubjectLoginId()).isNull();
        assertThat(PrivacyLogService.supportNote(null, null)).isNull();
    }

    @Test
    void 주민등록번호_열람_요청자도_전환_중이면_관리자와_전환_id_를_싣는다() {
        RequestActor a = subject.toActor();
        assertThat(a.actorId()).isEqualTo("emp1");
        assertThat(a.supportActorId()).isEqualTo("boss");
        assertThat(a.supportId()).isEqualTo(77L);
        RequestActor p = plain.toActor();
        assertThat(p.supportId()).isNull();
        assertThat(p.supportActorId()).isNull();
    }
}
