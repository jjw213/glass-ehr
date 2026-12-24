package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.AuthUser;
import com.glassehr.display.DisplayPrefService;
import com.glassehr.display.DisplayPrefService.DisplayView;
import com.glassehr.display.DisplayPrefService.SaveRequest;
import com.glassehr.tenant.EnterSettingService.UpdateRequest;
import java.math.BigDecimal;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/**
 * V118(#390): 내 화면 설정 저장·다시 읽기(새로 고침·다른 기기와 같은 경로)와 법인 격리를 Oracle 실DB에서 본다.
 * 법인 A(C001)·B(ZZIT1, 다른 고객사), 가짜 아이디만 쓴다. 실행 조건: {@code ORACLE_IT=true}. 각 테스트는 롤백한다.
 */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class DisplayPrefOracleTest {

    private static final String A = "C001";
    private static final String B = "ZZIT1";
    private static final String ID = "zz-display-it";

    @Autowired
    private DisplayPrefService service;

    @Autowired
    private EnterSettingService settings;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void 사용자를_넣는다() {
        TenantIsolationTest.insertT002Company(jdbc, B, "IT 법인 가(예시)", "0000000094");
        // 같은 로그인 ID 가 두 법인에 있어도 서로의 설정이 섞이지 않아야 한다.
        jdbc.update("INSERT INTO app_user (enter_cd, login_id) VALUES (?, ?)", A, ID);
        jdbc.update("INSERT INTO app_user (enter_cd, login_id) VALUES (?, ?)", B, ID);
    }

    private static AuthUser user(String enterCd) {
        return new AuthUser("T001", enterCd, enterCd, ID, null, Set.of(), Set.of(), Set.of(), "127.0.0.1");
    }

    private void setting(String enterCd, String key, int value) {
        settings.update(enterCd, key, new UpdateRequest(settings.today(), BigDecimal.valueOf(value)), "zz-it");
    }

    @Test
    void 저장한_값을_다시_읽고_다른_법인의_같은_아이디와_섞이지_않는다() {
        service.save(user(A), new SaveRequest("dawn", true));
        assertThat(service.view(user(A))).isEqualTo(new DisplayView("dawn", true, false, true));
        assertThat(service.view(user(B))).isEqualTo(new DisplayView("sunset", false, false, true));

        service.save(user(A), new SaveRequest("night", false));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_display_pref WHERE login_id = ?", Integer.class, ID))
                .isEqualTo(1);
        assertThat(service.view(user(A)).scene()).isEqualTo("night");
    }

    @Test
    void 법인_B가_고정해도_법인_A_사용자는_내_값_B_고정을_풀면_B_사용자_값이_살아난다() {
        service.save(user(A), new SaveRequest("dawn", false));
        service.save(user(B), new SaveRequest("dawn", true));
        setting(B, "DESIGN_SCENE", 2);
        setting(B, "DESIGN_PERSONAL_ALLOWED", 0);

        assertThat(service.view(user(B))).isEqualTo(new DisplayView("night", false, true, false));
        assertThat(service.view(user(A))).isEqualTo(new DisplayView("dawn", false, false, true));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_display_pref WHERE enter_cd = ? AND login_id = ?",
                Integer.class, B, ID)).as("고정해도 개인 값은 지우지 않는다").isEqualTo(1);

        setting(B, "DESIGN_PERSONAL_ALLOWED", 1);
        assertThat(service.view(user(B))).isEqualTo(new DisplayView("dawn", true, false, true));
    }
}
