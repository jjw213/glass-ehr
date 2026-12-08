package com.glassehr.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.glassehr.approval.ApprovalDtos.RequestTypeView;
import com.glassehr.employee.EmployeeRepository;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 사용자 신청서 "CUSTOM:<양식 키>" 유형을 접두사 핸들러 하나가 맡는다(#217, common-parts-design 4.3). */
class ApprovalPrefixTypeTest {

    static class Fixed implements ApprovalCompletionHandler {
        public String requestType() {
            return "OVERTIME";
        }

        public String label() {
            return "연장";
        }

        public void onApproved(String e, long r) {
        }

        public void onRejected(String e, long r) {
        }

        public void onWithdrawn(String e, long r) {
        }
    }

    static class Custom extends Fixed {
        @Override
        public String requestType() {
            return "CUSTOM:";
        }

        @Override
        public boolean prefixType() {
            return true;
        }

        @Override
        public List<RequestTypeView> requestTypes(String enterCd) {
            return "C001".equals(enterCd) ? List.of(new RequestTypeView("CUSTOM:GIFT", "경조금")) : List.of();
        }
    }

    final ApprovalService service = new ApprovalService(mock(ApprovalTemplateRepository.class),
            mock(ApprovalDocRepository.class), mock(ApprovalActionLogRepository.class), mock(EmployeeRepository.class),
            new ApproverResolverTest.FakeDirectory(), List.of(new Fixed(), new Custom()), ApprovalServiceTest.CLOCK);

    @Test
    void 결재선_유형_목록은_법인의_양식_유형으로_펼친다() {
        assertThat(service.requestTypes("C001")).extracting(RequestTypeView::requestType)
                .containsExactly("OVERTIME", "CUSTOM:GIFT");
        assertThat(service.requestTypes("C002")).extracting(RequestTypeView::requestType)
                .containsExactly("OVERTIME");
    }

    @Test
    void 양식_유형은_그_법인에_양식이_있을_때만_결재선을_붙일_수_있다() {
        assertThat(service.isKnownType("C001", "CUSTOM:GIFT")).isTrue();
        assertThat(service.isKnownType("C002", "CUSTOM:GIFT")).isFalse();
        assertThat(service.isKnownType("C001", "CUSTOM:")).isFalse();
        assertThat(service.isKnownType("C001", "CUSTOM:NONE")).isFalse();
        assertThat(service.isKnownType("C001", "OVERTIME")).isTrue();
    }
}
