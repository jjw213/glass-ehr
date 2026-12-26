package com.glassehr.tenant;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.function.Predicate;
import org.springframework.stereotype.Component;

/**
 * 법인 기준으로 본 모듈 사용 기간(#430: 근태만 중간 해지). 법인 → 고객사({@link EnterCompanyGate#tenantOf})로 바꿔
 * {@link TenantModuleResolver}를 읽는다. 고객사를 모르는 법인(테스트 데이터 등)은 늘 켜진 것으로 본다 — 지금까지와 같다.
 * <ul>
 *   <li>배치(연차 부여·사용촉진·근무 집계)는 {@link #enabled}가 false 면 새로 만들지 않는다(읽기 전용 기간 포함).</li>
 *   <li>근태 집계는 {@link #offDays}(종료일 뒤·재구독 전 빈 기간)를 집계하지 않는다 — 결근으로 만들지 않는다.</li>
 *   <li>읽기 전용 기간에는 종료일이 속한 달까지만 마지막 달 마감을 허용한다({@link #finalCloseAllowed}).</li>
 * </ul>
 */
@Component
public class ModuleWindow {

    private final EnterCompanyGate companies;
    private final TenantModuleResolver modules;

    public ModuleWindow(EnterCompanyGate companies, TenantModuleResolver modules) {
        this.companies = companies;
        this.modules = modules;
    }

    /** 오늘 켜져 있는가(읽기 전용은 꺼진 것). 고객사를 모르면 켜진 것. */
    public boolean enabled(String enterCd, String moduleId) {
        String tenantId = companies.tenantOf(enterCd);
        return tenantId == null || modules.enabledModules(tenantId).contains(moduleId);
    }

    /** 오늘 읽기 전용(해지 뒤 정책 기간)인가. */
    public boolean readOnly(String enterCd, String moduleId) {
        String tenantId = companies.tenantOf(enterCd);
        return tenantId != null && !modules.enabledModules(tenantId).contains(moduleId)
                && modules.readOnlyModules(tenantId).containsKey(moduleId);
    }

    /** 마지막으로 켜져 있던(종료 예약이면 켜져 있을) 날. 끝이 없으면 null. */
    public LocalDate lastOnDay(String enterCd, String moduleId) {
        String tenantId = companies.tenantOf(enterCd);
        return tenantId == null ? null : modules.lastOnDay(tenantId, moduleId);
    }

    /** 모듈을 쓰지 않는 날 = 마지막 켜진 날 뒤 또는 재구독 전 빈 기간. 고객사를 모르면 늘 false. */
    public Predicate<LocalDate> offDays(String enterCd, String moduleId) {
        String tenantId = companies.tenantOf(enterCd);
        if (tenantId == null) {
            return d -> false;
        }
        LocalDate lastOn = modules.lastOnDay(tenantId, moduleId);
        List<ModuleGap> gaps = modules.gaps(tenantId, moduleId);
        if (lastOn == null && gaps.isEmpty()) {
            return d -> false;
        }
        return d -> (lastOn != null && d.isAfter(lastOn)) || gaps.stream().anyMatch(g -> g.contains(d));
    }

    /**
     * 그 달을 고칠(마지막 달 마감·담당자 수정) 수 있는가(#430). 켜져 있으면 늘 true. 꺼졌으면(읽기 전용 — 아주 꺼진 것은
     * AuthInterceptor 가 먼저 막는다) 종료일이 속한 달까지만 true. 거부 문구는 {@link #FINAL_CLOSE_REFUSAL}.
     */
    public boolean finalCloseAllowed(String enterCd, String moduleId, YearMonth month) {
        if (enabled(enterCd, moduleId)) {
            return true;
        }
        LocalDate lastOn = lastOnDay(enterCd, moduleId);
        return lastOn != null && !month.isAfter(YearMonth.from(lastOn));
    }

    public static final String FINAL_CLOSE_REFUSAL =
            "모듈 사용이 끝나 조회만 할 수 있어요. 읽기 전용 기간에는 종료일이 속한 달까지만 마감·수정할 수 있어요";
}
