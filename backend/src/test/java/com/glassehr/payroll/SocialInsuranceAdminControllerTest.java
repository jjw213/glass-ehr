package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.payroll.InsuranceNoticeStore.Notice;
import com.glassehr.payroll.SocialInsuranceAdminService.NoticeView;
import jakarta.servlet.http.HttpServletRequest;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SocialInsuranceAdminControllerTest {
    @Test
    void 고지_조회는_사원마다_한번씩_기록하고_거부_감사를_지정한다() throws Exception {
        var service = mock(SocialInsuranceAdminService.class);
        var logger = mock(PrivacyAccessLogger.class);
        var controller = new SocialInsuranceAdminController(service, null, null, null, logger, null, null, null);
        var user = mock(AuthUser.class);
        var month = YearMonth.of(2026, 12);
        String uri = "/api/social-insurance/notices";
        var view = new NoticeView(month, 1, List.of(), List.of(
                new Notice(1, 7, "A", "예시갑", "HEALTH", 100, 100),
                new Notice(2, 7, "A", "예시갑", "EMPLOYMENT", 50, 50),
                new Notice(3, 8, "B", "예시을", "HEALTH", 200, 200)));
        when(service.notices(user, month)).thenReturn(view);
        assertThat(controller.notices(month, user, new MockHttpServletRequest("GET", uri)).getBody()).isSameAs(view);
        verify(logger).logEach(user, List.of(7L, 8L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, uri);
        var audit = SocialInsuranceAdminController.class.getMethod("notices", YearMonth.class, AuthUser.class,
                HttpServletRequest.class).getAnnotation(PrivacyAudit.class);
        assertThat(audit.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
        assertThat(audit.action()).isEqualTo(PrivacyAccessLog.Action.VIEW);
    }
}
