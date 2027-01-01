package com.glassehr.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.Screen;
import com.glassehr.auth.ScreenAction;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAccessLogger;
import com.glassehr.auth.PrivacyAudit;
import com.glassehr.dataimport.DataImportService;
import com.glassehr.payroll.InsuranceNoticeStore.Notice;
import com.glassehr.payroll.SocialInsuranceAdminService.NoticeView;
import jakarta.servlet.http.HttpServletRequest;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class SocialInsuranceAdminControllerTest {
    @Test
    void 휴직_가져오기_되돌리기는_삭제_권한을_요구한다() throws Exception {
        var screen = SocialInsuranceAdminController.class.getMethod("undoLeaveImport", long.class, AuthUser.class)
                .getAnnotation(Screen.class);
        assertThat(screen.value()).containsExactly("socialInsurance");
        assertThat(screen.action()).containsExactly(ScreenAction.DELETE);
    }

    @Test
    void 고지_조회는_사원마다_한번씩_기록하고_거부_감사를_지정한다() throws Exception {
        var service = mock(SocialInsuranceAdminService.class);
        var logger = mock(PrivacyAccessLogger.class);
        var controller = new SocialInsuranceAdminController(service, null, null, null, logger, null, null, null, null);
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

    @Test
    void 휴직_목록과_개인별_조회에_성공과_거부_감사를_적용한다() throws Exception {
        var leaves = mock(InsuranceLeaveService.class);
        var logger = mock(PrivacyAccessLogger.class);
        var user = mock(AuthUser.class);
        var row = mock(InsuranceLeaveStore.Row.class);
        when(row.empId()).thenReturn(7L);
        var item = new InsuranceLeaveService.ReportItem(row, null, false);
        when(leaves.reportList(user, true)).thenReturn(List.of(item, item));
        var admin = new SocialInsuranceAdminController(null, null, null, null, logger, null, leaves, null, null);
        String uri = "/api/social-insurance/leaves";
        admin.leaves(true, user, new MockHttpServletRequest("GET", uri));
        verify(logger).logEach(user, List.of(7L), PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW, uri);

        var employee = new PayEmpInfoController(null, null, logger, null, null, leaves);
        String detail = "/api/pay-emp-info/7/insurance-leaves";
        employee.insuranceLeaves(7L, user, new MockHttpServletRequest("GET", detail));
        verify(logger).log(user, 7L, PrivacyAccessLog.Item.PAY_INFO, PrivacyAccessLog.Action.VIEW,
                PrivacyAccessLog.Result.SUCCESS, detail);
        for (var method : List.of(SocialInsuranceAdminController.class.getMethod("leaves", boolean.class,
                AuthUser.class, HttpServletRequest.class), PayEmpInfoController.class.getMethod("insuranceLeaves",
                long.class, AuthUser.class, HttpServletRequest.class))) {
            var audit = method.getAnnotation(PrivacyAudit.class);
            assertThat(audit.item()).isEqualTo(PrivacyAccessLog.Item.PAY_INFO);
            assertThat(audit.action()).isEqualTo(PrivacyAccessLog.Action.VIEW);
        }
    }

    @Test
    void 휴직_가져오기_되돌리기는_현재_법인의_휴직_묶음에_위임한다() {
        var imports = mock(DataImportService.class);
        var target = mock(PayInsuranceLeaveImportTarget.class);
        var user = mock(AuthUser.class);
        when(user.enterCd()).thenReturn("C001");
        var admin = new SocialInsuranceAdminController(null, imports, null, null, null, null, null, target, null);
        admin.undoLeaveImport(12L, user);
        verify(imports).undo(target, "C001", 12L, user.toActor());
    }
}
