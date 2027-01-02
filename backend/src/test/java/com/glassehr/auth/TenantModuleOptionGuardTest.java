package com.glassehr.auth;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.glassehr.tenant.TenantModuleOptions;
import com.glassehr.tenant.TenantModules;
import java.util.Map;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 모듈 하위 옵션 가드(#283). 시험용 옵션(attendance.demo_option)을 쓰는 시험 API 로, 옵션을 끄거나 부모 모듈(근태)을 끄면
 * 403 {@code {"error":"구독하지 않은 기능이에요"}} 이고 /api/auth/me 의 options 에서 빠진다.
 * DB 행(기간 만료 포함)으로 확인하는 것은 TenantModuleOptionOracleTest.
 */
@WebMvcTest(controllers = {TenantModuleOptionGuardTest.DemoOptionController.class, AuthController.class})
@Import({TestAuth.class, TenantModuleOptionGuardTest.DemoOptionController.class})
public class TenantModuleOptionGuardTest {

    /** 시험용 옵션 API(테스트 전용, 운영 코드에는 없다). */
    @RestController
    @RequiresModule(TenantModules.ATTENDANCE)
    @ScreenExempt("모듈 옵션 검사 시험용 컨트롤러(화면 없음)")
    public static class DemoOptionController {

        @GetMapping("/api/test/demo-option")
        @RequiresModuleOption(TenantModuleOptions.ATTENDANCE_DEMO_OPTION)
        @RequiresPermission
        public Map<String, String> demo() {
            return Map.of("ok", "Y");
        }

        @GetMapping("/api/test/demo-module")
        @RequiresPermission
        public Map<String, String> module() {
            return Map.of("ok", "Y");
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private TestAuthUsers.TestTenantModules modules;

    @MockitoBean
    private PrivacyLogService logs;

    @org.junit.jupiter.api.BeforeEach
    void 근태_시험용_옵션만_구독() {
        modules.disableOption(TenantModuleOptions.BANK_TRANSFER);
        modules.disableOption(TenantModuleOptions.WITHHOLDING_TAX);
        modules.disableOption(TenantModuleOptions.SIMPLE_PAY_STMT);
        modules.disableOption(TenantModuleOptions.YEAR_END_SETTLEMENT);
        modules.disableOption(TenantModuleOptions.FILING_FILE);
    }

    @AfterEach
    void reset() {
        modules.reset();
    }

    @Test
    void 옵션이_켜져_있으면_옵션_API_를_쓰고_options_에_있다() throws Exception {
        mvc.perform(get("/api/test/demo-option")).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me")).andExpect(status().isOk())
                .andExpect(jsonPath("$.options").value(Matchers.contains(TenantModuleOptions.ATTENDANCE_DEMO_OPTION)));
    }

    @Test
    void 옵션을_끄면_옵션_API_만_403이고_options_에서_빠진다() throws Exception {
        modules.disableOption(TenantModuleOptions.ATTENDANCE_DEMO_OPTION);
        mvc.perform(get("/api/test/demo-option"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        // 부모 모듈의 다른 API 는 그대로
        mvc.perform(get("/api/test/demo-module")).andExpect(status().isOk());
        mvc.perform(get("/api/auth/me")).andExpect(status().isOk()).andExpect(jsonPath("$.options").isEmpty());
    }

    @Test
    void 부모_모듈을_끄면_옵션_행이_켜져_있어도_403이다() throws Exception {
        modules.disable(TenantModules.ATTENDANCE);
        mvc.perform(get("/api/test/demo-option"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("구독하지 않은 기능이에요"));
        mvc.perform(get("/api/auth/me")).andExpect(status().isOk()).andExpect(jsonPath("$.options").isEmpty());
    }

    @Test
    void 로그인하지_않으면_옵션과_상관없이_401() throws Exception {
        modules.disableOption(TenantModuleOptions.ATTENDANCE_DEMO_OPTION);
        mvc.perform(get("/api/test/demo-option").header(AuthInterceptor.ACTOR_ID_HEADER, "nobody"))
                .andExpect(status().isUnauthorized());
    }
}
