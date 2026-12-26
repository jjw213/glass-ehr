package com.glassehr.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.PrivacyAccessLog;
import com.glassehr.auth.PrivacyAudit;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

class AttendanceMonthCloseControllerAuditTest {

    @Test
    void 급여_연계_자료_다운로드는_거부_시도도_개인정보_로그_대상이다() throws Exception {
        // AuthInterceptor 는 @PrivacyAudit 가 붙은 메서드만 로그인 안 함·권한 없음 거부를 DENIED 로 남긴다(#427 리뷰).
        PrivacyAudit audit = AttendanceMonthCloseController.class
                .getMethod("payrollExport", String.class, String.class, boolean.class, AuthUser.class,
                        HttpServletRequest.class)
                .getAnnotation(PrivacyAudit.class);
        assertThat(audit).isNotNull();
        assertThat(audit.item()).isEqualTo(PrivacyAccessLog.Item.EMP_LIST);
        assertThat(audit.action()).isEqualTo(PrivacyAccessLog.Action.DOWNLOAD);
    }
}
