package com.glassehr.auth;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * 비밀번호 재설정 메일(#257). SMTP 는 환경변수(MAIL_HOST·MAIL_PORT·MAIL_USERNAME·MAIL_PASSWORD·MAIL_FROM)로만 받고,
 * 링크 주소는 APP_PUBLIC_URL 로 만든다. 셋(MAIL_HOST·MAIL_FROM·APP_PUBLIC_URL) 중 하나라도 비면 발송 기능이 꺼진다.
 * <p>
 * 링크는 고객사별 주소 기준이다. APP_PUBLIC_URL 에 {@code {slug}} 가 있으면 고객사 slug 로 바꾼다
 * (예: {@code https://{slug}.hr.example.com} → {@code https://demo-a.hr.example.com/reset-password?token=…}).
 * 요청 Host 헤더로 링크를 만들지 않는다(가짜 Host 로 남의 토큰을 빼 가지 못하게).
 * <p>
 * 발송은 응답과 따로(별도 스레드) 한다. 메일 서버가 느려도 응답 시간이 계정 존재 여부를 드러내지 않게 하려는 것이다.
 * 메일 본문에는 고객사·법인 이름, 링크, 만료 시간, 무시 안내만 넣는다. 로그에는 받는 주소·토큰을 남기지 않는다.
 */
@Component
public class PasswordResetMailer {

    private static final Logger log = LoggerFactory.getLogger(PasswordResetMailer.class);
    static final String SLUG = "{slug}";

    /**
     * 보낼 메일 한 통. 링크에 토큰이 있어 toString 을 가린다. firstSetup = 관리자가 계정을 새로 만들어 보내는
     * 첫 비밀번호 설정 안내(#444). 링크·토큰·만료 규칙은 비밀번호 찾기와 같고 문구만 다르다.
     */
    public record Mail(String to, String tenantName, String enterName, String link, long validMinutes, boolean firstSetup) {
        public Mail(String to, String tenantName, String enterName, String link, long validMinutes) {
            this(to, tenantName, enterName, link, validMinutes, false);
        }

        @Override
        public String toString() {
            return "Mail[****]";
        }
    }

    private final ObjectProvider<JavaMailSender> senders;
    private final String host;
    private final String from;
    private final String publicUrl;
    private Executor executor = Executors.newVirtualThreadPerTaskExecutor();

    @Autowired
    public PasswordResetMailer(ObjectProvider<JavaMailSender> senders, @Value("${spring.mail.host:}") String host,
            @Value("${glassehr.mail.from:}") String from,
            @Value("${glassehr.password-reset.public-url:}") String publicUrl) {
        this.senders = senders;
        this.host = host == null ? "" : host.strip();
        this.from = from == null ? "" : from.strip();
        String u = publicUrl == null ? "" : publicUrl.strip();
        this.publicUrl = u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    /** 테스트용: 발송을 같은 스레드에서 한다. */
    void setExecutor(Executor executor) {
        this.executor = executor;
    }

    /** 발송 기능이 켜져 있나. 꺼져 있으면 화면은 "회사 관리자에게 초기화를 요청해 주세요" 를 보여 준다. */
    public boolean enabled() {
        return !host.isEmpty() && !from.isEmpty() && !publicUrl.isEmpty() && senders.getIfAvailable() != null;
    }

    /** 고객사 주소 기준 재설정 링크. 토큰은 URL 에 그대로 넣을 수 있는 base64url 이다. */
    public String link(String tenantSlug, String token) {
        String base = publicUrl.replace(SLUG, tenantSlug == null ? "" : tenantSlug);
        return base + "/reset-password?token=" + token;
    }

    /** 별도 스레드로 보낸다. 실패하면 받는 주소·토큰 없이 로그만 남긴다(화면 응답은 이미 같은 문구로 나갔다). */
    public void sendAsync(Mail mail) {
        JavaMailSender sender = senders.getIfAvailable();
        if (sender == null || !enabled()) {
            return;
        }
        executor.execute(() -> {
            try {
                sender.send(message(mail));
            } catch (RuntimeException e) {
                log.warn("비밀번호 재설정 메일 발송 실패: {}", e.getClass().getSimpleName());
            }
        });
    }

    SimpleMailMessage message(Mail mail) {
        String company = mail.tenantName().equals(mail.enterName()) ? mail.tenantName()
                : mail.tenantName() + " · " + mail.enterName();
        SimpleMailMessage m = new SimpleMailMessage();
        m.setFrom(from);
        m.setTo(mail.to());
        if (mail.firstSetup()) {
            m.setSubject("[" + company + "] Glass HR 계정 비밀번호 설정 안내");
            m.setText(company + " Glass HR 로그인 계정이 만들어졌어요.\n\n"
                    + "아래 링크에서 비밀번호를 정해 주세요. 링크는 " + mail.validMinutes() + "분 동안 한 번만 쓸 수 있어요.\n"
                    + mail.link() + "\n\n"
                    + "링크가 만료됐으면 로그인 화면의 비밀번호 찾기를 쓰거나 회사 관리자에게 초기화를 요청해 주세요.\n");
            return m;
        }
        m.setSubject("[" + company + "] 비밀번호 재설정 안내");
        m.setText(company + " Glass HR 비밀번호 재설정을 요청하셨어요.\n\n"
                + "아래 링크에서 새 비밀번호를 정해 주세요. 링크는 " + mail.validMinutes() + "분 동안 한 번만 쓸 수 있어요.\n"
                + mail.link() + "\n\n"
                + "요청하지 않았다면 이 메일은 무시해 주세요. 비밀번호는 바뀌지 않아요.\n");
        return m;
    }
}
