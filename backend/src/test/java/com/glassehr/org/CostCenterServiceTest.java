package com.glassehr.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.org.CostCenterStore.CostCenter;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** 코스트센터 관리(2026-12-27): 코드·이름 검사, 중복, 이력이 쓰면 지우지 못함. */
class CostCenterServiceTest {

    private final CostCenterStore store = mock(CostCenterStore.class);
    private final CostCenterService service = new CostCenterService(store, mock(OrgWriteLock.class));

    @Test
    void 코스트센터를_넣고_기본은_사용_정렬_0() {
        when(store.find("C001", "CC-100")).thenReturn(Optional.empty(), Optional.of(new CostCenter("CC-100", "본사 관리", true, 0,
                null, 0)));
        assertThat(service.create("C001", new CostCenterService.SaveRequest(" CC-100 ", " 본사 관리 ", null, null, " "), "hr")
                .name()).isEqualTo("본사 관리");
        verify(store).insert("C001", new CostCenter("CC-100", "본사 관리", true, 0, null, 0), "hr");
    }

    @Test
    void 잘못된_코드_이름_정렬과_중복은_거부한다() {
        for (var bad : List.of(new CostCenterService.SaveRequest("cc100", "x", null, null, null),
                new CostCenterService.SaveRequest("-CC", "x", null, null, null),
                new CostCenterService.SaveRequest("CC1", " ", null, null, null),
                new CostCenterService.SaveRequest("CC1", "x", null, 100000, null))) {
            assertThatThrownBy(() -> service.create("C001", bad, "hr")).isInstanceOfSatisfying(OrgException.class,
                    e -> assertThat(e.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        when(store.find("C001", "CC1")).thenReturn(Optional.of(new CostCenter("CC1", "x", true, 0, null, 0)));
        assertThatThrownBy(() -> service.create("C001", new CostCenterService.SaveRequest("CC1", "y", null, null, null), "hr"))
                .isInstanceOfSatisfying(OrgException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT));
        verify(store, never()).insert(any(), any(), any());
    }

    @Test
    void 부서_이력이_쓰면_지우지_못하고_사용_안_함으로_바꾼다() {
        when(store.find("C001", "CC1")).thenReturn(Optional.of(new CostCenter("CC1", "x", true, 0, null, 1)));
        when(store.referenced("C001", "CC1")).thenReturn(true);
        assertThatThrownBy(() -> service.delete("C001", "CC1")).isInstanceOfSatisfying(OrgException.class, e -> {
            assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(e.getMessage()).contains("사용 안 함");
        });
        service.update("C001", "CC1", new CostCenterService.SaveRequest("무시", "x", false, 5, null), "hr");
        verify(store).update(eq("C001"), eq(new CostCenter("CC1", "x", false, 5, null, 0)), eq("hr"));
        when(store.referenced("C001", "CC1")).thenReturn(false);
        service.delete("C001", "CC1");
        verify(store).delete("C001", "CC1");
    }
}
