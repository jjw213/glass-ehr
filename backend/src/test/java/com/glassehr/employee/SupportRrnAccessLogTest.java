package com.glassehr.employee;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 주민등록번호 열람 로그의 지원 전환 열(#198, docs/support-login-design.md 4.3). */
class SupportRrnAccessLogTest {

    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 3, 10, 0);

    @Test
    void 전환_중_열람은_실제로_본_관리자와_대상자를_남긴다() {
        RequestActor a = new RequestActor("emp1", RequestActor.Role.EMPLOYEE, "127.0.0.1", "C001", 77L, "boss");
        RrnAccessLog l = new RrnAccessLog("C001", a, 5L, RrnAccessLog.Purpose.VIEW, RrnAccessLog.Result.SUCCESS, AT);
        assertThat(l.getAccessorId()).isEqualTo("boss");
        assertThat(l.getSubjectLoginId()).isEqualTo("emp1");
        assertThat(l.getSupportId()).isEqualTo(77L);
    }

    @Test
    void 전환이_아니면_지원_전환_열은_비어_있다() {
        RequestActor a = new RequestActor("emp1", RequestActor.Role.EMPLOYEE, "127.0.0.1", "C001");
        RrnAccessLog l = new RrnAccessLog("C001", a, 5L, RrnAccessLog.Purpose.VIEW, RrnAccessLog.Result.SUCCESS, AT);
        assertThat(l.getAccessorId()).isEqualTo("emp1");
        assertThat(l.getSupportId()).isNull();
        assertThat(l.getSubjectLoginId()).isNull();
    }
}
