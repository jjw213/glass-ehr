package com.glassehr.ops;

import java.io.Console;
import java.io.PrintStream;
import java.util.List;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

/**
 * 운영자 계정 만들기 서버 명령(#176). 운영자 계정은 이 명령으로만 만든다(화면·API 없음).
 *
 * <pre>
 * GLASS_OPS_ADMIN_PASSWORD='12자 이상 비밀번호' java -jar glass-ehr.jar \
 *     --spring.main.web-application-type=none --ops-admin=아이디
 * </pre>
 * 운영 키트 {@code ./glass ops-admin 아이디} 가 위처럼 부른다. 비밀번호 환경변수가 없으면 터미널에서 (화면에 보이지 않게) 묻는다.
 * 성공하면 인증 앱 등록용 TOTP 비밀키와 otpauth URI 를 한 번만 출력하고 끝난다(종료 코드 0, 실패 1).
 * 비밀번호는 출력하지 않는다.
 */
@Component
public class OpsAdminCommand implements ApplicationRunner {

    static final String OPTION = "ops-admin";
    static final String PASSWORD_ENV = "GLASS_OPS_ADMIN_PASSWORD";

    private final OpsAccountService accounts;
    private final ApplicationContext ctx;

    public OpsAdminCommand(OpsAccountService accounts, ApplicationContext ctx) {
        this.accounts = accounts;
        this.ctx = ctx;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!args.containsOption(OPTION)) {
            return;
        }
        String password = System.getenv(PASSWORD_ENV);
        if (password == null || password.isEmpty()) {
            Console console = System.console();
            char[] typed = console == null ? null : console.readPassword("운영자 비밀번호(12자 이상): ");
            password = typed == null ? null : new String(typed);
        }
        int code = execute(args.getOptionValues(OPTION), password, System.out);
        System.exit(SpringApplication.exit(ctx, () -> code));
    }

    /** 계정을 만들고 결과를 출력한다. 종료 코드(0 성공, 1 실패)를 돌려준다. */
    int execute(List<String> ids, String password, PrintStream out) {
        if (ids == null || ids.size() != 1 || ids.get(0) == null || ids.get(0).isBlank()) {
            out.println("사용법: --ops-admin=아이디 (아이디 하나)");
            return 1;
        }
        try {
            OpsAccountService.Created c = accounts.create(ids.get(0), password);
            out.println("운영자 계정을 만들었어요: " + c.loginId());
            out.println("인증 앱에 아래 비밀키(또는 URI)를 등록하세요. 다시 보여 주지 않아요.");
            out.println("TOTP 비밀키: " + c.totpSecret());
            out.println("otpauth URI: " + c.otpauthUri());
            return 0;
        } catch (IllegalArgumentException | IllegalStateException e) {
            out.println("운영자 계정을 만들지 못했어요: " + e.getMessage());
            return 1;
        }
    }
}
