package com.glassehr.employee;

import com.glassehr.sso.SsoSecretKeyMigration;
import com.glassehr.webhook.SlackService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * 서비스 기동 시 1회 주민등록번호 키 이전(#179): 마스터 키 교체분 다시 감싸기, 기존(T001 등) SERVER 행을 고객사 DEK 로
 * 옮기기, 끝나지 않은 DEK 교체 재암호화 이어 하기. {@code glassehr.rrn.migrate-on-startup=false} 면 하지 않는다.
 * 실패해도 기동은 계속한다(옮기지 못한 행은 원래 키로 읽힌다).
 */
@Component
public class RrnKeyStartupMigration implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RrnKeyStartupMigration.class);

    private final RrnKeyMigration migration;
    private final SsoSecretKeyMigration ssoMigration;
    private final SlackService slack;
    private final boolean enabled;

    public RrnKeyStartupMigration(RrnKeyMigration migration, SsoSecretKeyMigration ssoMigration, SlackService slack,
            @Value("${glassehr.rrn.migrate-on-startup:true}") boolean enabled) {
        this.migration = migration;
        this.ssoMigration = ssoMigration;
        this.slack = slack;
        this.enabled = enabled;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled || args.containsOption("ops-admin")) {
            return;
        }
        try {
            migration.migrateAll();
            ssoMigration.migrateAll();
            // #208 슬랙 Incoming Webhook 주소도 같은 마스터 키로 암호화해 두었다.
            slack.migrateKeys();
        } catch (RuntimeException e) {
            log.warn("주민등록번호 키 이전을 하지 못했어요(다음 기동 때 다시 해요): {}", e.getClass().getSimpleName());
        }
    }
}
