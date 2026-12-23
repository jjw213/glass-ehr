package com.glassehr.attendance;

import static org.mockito.Mockito.mock;

import com.glassehr.tenant.EnterSettingTestSupport;
import java.util.Map;

/** 단위 테스트용 주 시작 요일 서비스(#355): 법인 값 없음 = 기본 월요일 시작, 근무유형 덮어쓰기 없음. */
public final class WeekStartTestSupport {

    private WeekStartTestSupport() {
    }

    public static WeekStartService mondayStart() {
        return new WeekStartService(EnterSettingTestSupport.defaults(Map.of()), mock(EmpWorkPatternRepository.class),
                mock(WorkPatternRepository.class));
    }
}
