package com.glassehr.sso;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.employee.RrnCrypto;
import com.glassehr.sso.SsoConfigRepository.MatchBy;
import com.glassehr.sso.SsoConfigRepository.Stored;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class SsoSecretKeyMigrationTest {

    @Test
    void 옛_마스터_키의_SSO_비밀값을_현재_키로_옮긴다() {
        SsoConfigRepository configs = mock(SsoConfigRepository.class);
        RrnCrypto oldCrypto = new RrnCrypto("1:" + key(1), "1", key(9));
        RrnCrypto.Sealed old = oldCrypto.sealSecret("secret".getBytes(StandardCharsets.UTF_8),
                SsoService.secretContext("T001"));
        when(configs.allConfigs()).thenReturn(List.of(new Stored("T001", "https://idp.example", "client",
                old.cipherText(), old.keyVersion(), MatchBy.EMAIL, null, List.of("example.com"), true, false,
                null, null)));
        RrnCrypto rotated = new RrnCrypto("1:" + key(1) + ",2:" + key(2), "2", key(9));

        new SsoSecretKeyMigration(configs, rotated).migrateAll();

        verify(configs).updateSecret(eq("T001"), any(byte[].class), eq(2));
    }

    private static String key(int fill) {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) fill);
        return Base64.getEncoder().encodeToString(key);
    }
}
