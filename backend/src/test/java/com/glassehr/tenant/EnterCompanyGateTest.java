package com.glassehr.tenant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 전환 목록은 세션 고객사의 법인 중 로그인 규칙(다법인 배포 잠금 포함)을 통과하는 것만(#152). */
class EnterCompanyGateTest {

    private final EnterCompanyRepository companies = mock(EnterCompanyRepository.class);
    private final TenantRepository tenants = mock(TenantRepository.class);

    private static EnterCompany company(String enterCd) {
        EnterCompany c = mock(EnterCompany.class);
        when(c.getEnterCd()).thenReturn(enterCd);
        return c;
    }

    @Test
    void 같은_고객사_법인만_고객사_조건으로_찾는다() {
        EnterCompany c1 = company("C001");
        EnterCompany c2 = company("C002");
        when(companies.findByTenantIdAndActiveTrueOrderBySortOrderAscEnterCdAsc("T001")).thenReturn(List.of(c1, c2));
        when(companies.existsByEnterCdAndActiveTrue(any())).thenReturn(true);
        assertThat(new EnterCompanyGate(companies, tenants, true).switchTargets("T001")).containsExactly(c1, c2);
        verify(companies, never()).findByActiveTrueOrderBySortOrderAscEnterCdAsc();
    }

    @Test
    void 다법인_잠금이면_C001만_고객사가_없으면_빈_목록() {
        EnterCompany c1 = company("C001");
        EnterCompany c2 = company("C002");
        when(companies.findByTenantIdAndActiveTrueOrderBySortOrderAscEnterCdAsc("T001")).thenReturn(List.of(c1, c2));
        when(companies.existsByEnterCdAndActiveTrue(any())).thenReturn(true);
        EnterCompanyGate locked = new EnterCompanyGate(companies, tenants, false);
        assertThat(locked.switchTargets("T001")).containsExactly(c1);
        assertThat(locked.switchTargets(null)).isEmpty();
    }
}
