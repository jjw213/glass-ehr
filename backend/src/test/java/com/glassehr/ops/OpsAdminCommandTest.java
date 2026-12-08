package com.glassehr.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 운영자 계정 만들기 서버 명령(#176). */
class OpsAdminCommandTest {

    private final OpsAccountService accounts = mock(OpsAccountService.class);
    private final OpsAdminCommand cmd = new OpsAdminCommand(accounts, null);
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private final PrintStream out = new PrintStream(buf, true, StandardCharsets.UTF_8);

    private String printed() {
        return buf.toString(StandardCharsets.UTF_8);
    }

    @Test
    void 계정을_만들고_TOTP_비밀키를_한_번_출력하며_비밀번호는_출력하지_않는다() {
        when(accounts.create("ops1", "long-password-1"))
                .thenReturn(new OpsAccountService.Created("ops1", "SECRETSECRET", "otpauth://totp/x"));
        assertThat(cmd.execute(List.of("ops1"), "long-password-1", out)).isZero();
        assertThat(printed()).contains("ops1").contains("SECRETSECRET").contains("otpauth://totp/x")
                .doesNotContain("long-password-1");
    }

    @Test
    void 실패하면_종료_코드_1() {
        when(accounts.create("ops1", "short")).thenThrow(new IllegalArgumentException("12자 이상"));
        assertThat(cmd.execute(List.of("ops1"), "short", out)).isEqualTo(1);
        assertThat(printed()).contains("12자 이상");
        when(accounts.create("dup", "long-password-1")).thenThrow(new IllegalStateException("이미 있는 운영자 아이디예요"));
        assertThat(cmd.execute(List.of("dup"), "long-password-1", out)).isEqualTo(1);
    }

    @Test
    void 아이디가_없거나_여러_개면_만들지_않는다() {
        OpsAdminCommand c = new OpsAdminCommand(mock(OpsAccountService.class), null);
        assertThat(c.execute(List.of(), "long-password-1", out)).isEqualTo(1);
        assertThat(c.execute(List.of("a", "b"), "long-password-1", out)).isEqualTo(1);
        assertThat(c.execute(null, "long-password-1", out)).isEqualTo(1);
        verifyNoInteractions(accounts);
    }

    @Test
    void 입력_검사() {
        assertThat(OpsAccountService.validate("ops1", "long-password-1")).isNull();
        assertThat(OpsAccountService.validate("Ops1", "long-password-1")).isNull(); // 소문자로 정규화
        assertThat(OpsAccountService.validate("o", "long-password-1")).contains("아이디");
        assertThat(OpsAccountService.validate("ops 1", "long-password-1")).contains("아이디");
        assertThat(OpsAccountService.validate("ops1", "a".repeat(11))).contains("12자");
        assertThat(OpsAccountService.validate("ops1", "a".repeat(72))).isNull();
        assertThat(OpsAccountService.validate("ops1", "a".repeat(73))).contains("72바이트");
        assertThat(OpsAccountService.validate("ops1", null)).contains("12자");
    }
}
