package com.glassehr.sso;

import com.glassehr.employee.RrnCrypto;
import java.util.Arrays;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 마스터 키 교체 뒤 SSO client secret 을 현재 마스터 키로 다시 암호화한다. */
@Service
public class SsoSecretKeyMigration {

    private static final Logger log = LoggerFactory.getLogger(SsoSecretKeyMigration.class);
    private final SsoConfigRepository configs;
    private final RrnCrypto crypto;

    public SsoSecretKeyMigration(SsoConfigRepository configs, RrnCrypto crypto) {
        this.configs = configs;
        this.crypto = crypto;
    }

    @Transactional
    public void migrateAll() {
        if (!crypto.configured()) {
            return;
        }
        for (SsoConfigRepository.Stored config : configs.allConfigs()) {
            byte[] plain = null;
            try {
                plain = crypto.openSecret(config.secretEnc(), config.secretKeyVersion(),
                        SsoService.secretContext(config.tenantId()));
                RrnCrypto.Sealed current = crypto.sealSecret(plain, SsoService.secretContext(config.tenantId()));
                if (current.keyVersion() != config.secretKeyVersion()) {
                    configs.updateSecret(config.tenantId(), current.cipherText(), current.keyVersion());
                }
            } catch (RuntimeException e) {
                log.warn("고객사 {} SSO 비밀값 키 이전을 건너뛰었어요: {}", config.tenantId(),
                        e.getClass().getSimpleName());
            } finally {
                if (plain != null) {
                    Arrays.fill(plain, (byte) 0);
                }
            }
        }
    }
}
