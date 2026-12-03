package com.glassehr.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.support.SupportLoginSessionRepository.Key;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 지원 전환 자동 종료 작업(#200, 설계 6장). 요청 없이 만료된 전환을 끝내고 알림이 빠진 전환은 다시 알린다. */
class SupportLoginExpiryJobTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 3, 10, 31);

    @Test
    void 만료된_전환은_끝내고_이미_끝난_것은_세지_않으며_알림_빠진_전환은_다시_알린다() {
        SupportLoginService service = mock(SupportLoginService.class);
        SupportLoginSessionRepository sessions = mock(SupportLoginSessionRepository.class);
        when(sessions.findExpiredOpen(NOW, SupportLoginExpiryJob.BATCH))
                .thenReturn(List.of(new Key("C001", 1L), new Key("C001", 2L)));
        // 2번은 관리자 다음 요청이 먼저 끝냈다
        when(service.expire("C001", 1L)).thenReturn(true);
        when(service.expire("C001", 2L)).thenReturn(false);
        when(sessions.findUnnoticed(NOW.minusHours(SupportLoginExpiryJob.RETRY_HOURS), SupportLoginExpiryJob.BATCH))
                .thenReturn(List.of(new Key("C002", 9L)));

        SupportLoginExpiryJob job = new SupportLoginExpiryJob(service, sessions,
                Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL));
        assertThat(job.run()).isEqualTo(1);
        verify(service).retryNotice("C002", 9L);
    }
}
