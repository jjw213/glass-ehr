package com.glassehr.webhook;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 웹훅 전송 잡(#204). 매분 보낼 때가 된 전송 기록을 보낸다({@link WebhookService#dispatchDue}).
 * 실패해도 다음 주기에 다시 돈다(전송 기록은 지수 백오프로 다시 잡혀 있다).
 */
@Component
public class WebhookDispatchJob {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatchJob.class);

    private final WebhookService service;
    private final SlackService slack;

    public WebhookDispatchJob(WebhookService service, SlackService slack) {
        this.service = service;
        this.slack = slack;
    }

    /** 웹훅과 슬랙 알림(#208)을 보낸다. 한쪽이 실패해도 다른 쪽은 보낸다. */
    @Scheduled(cron = "${glassehr.webhook.dispatch-cron:0 * * * * *}", zone = "Asia/Seoul")
    public void scheduled() {
        try {
            int sent = service.dispatchDue();
            if (sent > 0) {
                log.info("웹훅 전송 시도 {}건", sent);
            }
        } catch (RuntimeException e) {
            log.warn("웹훅 전송 잡 실패: {}: {}", e.getClass().getSimpleName(), e.getMessage());
        }
        try {
            int sent = slack.dispatchDue();
            if (sent > 0) {
                log.info("슬랙 알림 전송 시도 {}건", sent);
            }
        } catch (RuntimeException e) {
            log.warn("슬랙 알림 전송 실패: {}", e.getClass().getSimpleName());
        }
    }
}
