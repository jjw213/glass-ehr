package com.glassehr.support;

import com.glassehr.support.SupportLoginSessionRepository.Key;
import java.time.Clock;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 지원 전환 자동 종료(#200, docs/support-login-design.md 6장). 매분(기본, 서울) 요청 없이 만료 시각이 지난 전환을 EXPIRED 로
 * 끝내고 종료 알림을 보낸다. 관리자 세션의 다음 요청(인터셉터)과 이 작업 중 먼저 오는 쪽이 끝내고, 끝낸 쪽만 알린다.
 * 알림이 빠진 최근 종료 전환({@link #RETRY_HOURS}시간 안)도 다시 알린다.
 */
@Component
public class SupportLoginExpiryJob {

    private static final Logger log = LoggerFactory.getLogger(SupportLoginExpiryJob.class);

    /** 한 주기에 처리할 최대 건수. 남으면 다음 주기에 한다. */
    static final int BATCH = 200;
    /** 알림 재시도 대상 기간(시간). 운영값, 법정 수치 아님 — 이 기능 배포 전에 끝난 전환에 뒤늦게 알리지 않게 한다. */
    static final int RETRY_HOURS = 24;

    private final SupportLoginService service;
    private final SupportLoginSessionRepository sessions;
    private final Clock clock;

    @Autowired
    public SupportLoginExpiryJob(SupportLoginService service, SupportLoginSessionRepository sessions) {
        this(service, sessions, Clock.system(SupportLoginService.SEOUL));
    }

    SupportLoginExpiryJob(SupportLoginService service, SupportLoginSessionRepository sessions, Clock clock) {
        this.service = service;
        this.sessions = sessions;
        this.clock = clock;
    }

    @Scheduled(cron = "${glassehr.support-login.expiry-cron:0 * * * * *}", zone = "Asia/Seoul")
    public void scheduled() {
        try {
            run();
        } catch (RuntimeException e) {
            log.warn("지원 전환 자동 종료 작업 실패: {}: {}", e.getClass().getSimpleName(), e.getMessage());
        }
    }

    /** @return 이번에 끝낸 전환 수 */
    int run() {
        LocalDateTime now = LocalDateTime.now(clock);
        int ended = 0;
        for (Key k : sessions.findExpiredOpen(now, BATCH)) {
            if (service.expire(k.enterCd(), k.supportId())) {
                ended++;
            }
        }
        for (Key k : sessions.findUnnoticed(now.minusHours(RETRY_HOURS), BATCH)) {
            service.retryNotice(k.enterCd(), k.supportId());
        }
        return ended;
    }
}
