package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.GreenMailUtil;
import com.icegreen.greenmail.util.ServerSetupTest;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/** 재설정 메일(#257): 가짜 SMTP(GreenMail)로 실제 발송. 본문에 고객사·법인 이름, 링크, 30분, 무시 안내. 설정이 없으면 꺼짐. */
class PasswordResetMailerTest {

    @RegisterExtension
    static GreenMailExtension smtp = new GreenMailExtension(ServerSetupTest.SMTP);

    @SuppressWarnings("unchecked")
    private static PasswordResetMailer mailer(JavaMailSender sender, String host, String from, String url) {
        ObjectProvider<JavaMailSender> senders = mock(ObjectProvider.class);
        when(senders.getIfAvailable()).thenReturn(sender);
        PasswordResetMailer m = new PasswordResetMailer(senders, host, from, url);
        m.setExecutor(Runnable::run);
        return m;
    }

    @Test
    void 가짜_SMTP로_재설정_메일을_보낸다() throws Exception {
        JavaMailSenderImpl sender = new JavaMailSenderImpl();
        sender.setHost("localhost");
        sender.setPort(smtp.getSmtp().getPort());
        sender.setDefaultEncoding("UTF-8");
        PasswordResetMailer m = mailer(sender, "localhost", "noreply@example.com", "https://{slug}.hr.example.com/");
        assertThat(m.enabled()).isTrue();
        String link = m.link("demo-a", "AbC_-123");
        assertThat(link).isEqualTo("https://demo-a.hr.example.com/reset-password?token=AbC_-123");

        m.sendAsync(new PasswordResetMailer.Mail("emp1@example.com", "데모고객사", "데모법인", link, 30));

        assertThat(smtp.waitForIncomingEmail(5000, 1)).isTrue();
        MimeMessage msg = smtp.getReceivedMessages()[0];
        assertThat(msg.getAllRecipients()[0].toString()).isEqualTo("emp1@example.com");
        assertThat(msg.getSubject()).contains("데모고객사 · 데모법인").contains("비밀번호 재설정");
        String body = GreenMailUtil.getBody(msg);
        String text = msg.getContent().toString();
        assertThat(text).contains("데모고객사 · 데모법인").contains(link).contains("30분").contains("요청하지 않았다면");
        assertThat(body).isNotEmpty();
    }

    @Test
    void 설정이_하나라도_없으면_꺼진다() {
        JavaMailSender sender = mock(JavaMailSender.class);
        assertThat(mailer(sender, "", "a@example.com", "https://hr.example.com").enabled()).isFalse();
        assertThat(mailer(sender, "smtp", "", "https://hr.example.com").enabled()).isFalse();
        assertThat(mailer(sender, "smtp", "a@example.com", "").enabled()).isFalse();
        assertThat(mailer(null, "smtp", "a@example.com", "https://hr.example.com").enabled()).isFalse();
        assertThat(mailer(sender, "smtp", "a@example.com", "https://hr.example.com").link(null, "t"))
                .isEqualTo("https://hr.example.com/reset-password?token=t");
    }
}
