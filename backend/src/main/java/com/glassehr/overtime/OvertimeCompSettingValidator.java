package com.glassehr.overtime;

import com.glassehr.attendance.AgreementType;
import com.glassehr.attendance.LaborAgreementDtos;
import com.glassehr.attendance.LaborAgreementGuard;
import com.glassehr.legalrate.LegalScope;
import com.glassehr.legalrate.LegalScopeKey;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import com.glassehr.tenant.EnterSettingValidator;
import java.time.LocalDate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 법인 기본 보상 방식을 보상휴가(1)로 저장하기 전 검사(#161).
 * 근로기준법 제57조: 보상휴가제는 근로자대표와의 서면합의가 있어야 하고, 제56조 임금 지급을 갈음하므로 제56조가 적용되는
 * 규모(legal_scope OVERTIME_PREMIUM)여야 한다. 법인 전체 기본값이라 적용시작일에 회사 전체(ALL) 합의서가 유효해야 한다.
 * 합의가 끝난 뒤의 신청은 {@link OvertimeCompensationService#decide}가 가산수당으로 돌린다.
 */
@Component
public class OvertimeCompSettingValidator implements EnterSettingValidator {

    private final LaborAgreementGuard guard;
    private final LegalScope scope;

    public OvertimeCompSettingValidator(LaborAgreementGuard guard, LegalScope scope) {
        this.guard = guard;
        this.scope = scope;
    }

    @Override
    public void validate(String enterCd, EnterSettingKey key, LocalDate effectiveFrom, int value) {
        if (key != EnterSettingKey.OVERTIME_COMP_DEFAULT_METHOD || value != 1) {
            return;
        }
        if (!scope.applies(LegalScopeKey.OVERTIME_PREMIUM, enterCd, effectiveFrom)) {
            throw new EnterSettingService.SettingException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "상시근로자 수 기준으로 가산임금(근로기준법 제56조)이 적용되지 않아 보상휴가를 기본 방식으로 쓸 수 없어요");
        }
        LaborAgreementDtos.CheckResult c = guard.check(enterCd, AgreementType.COMPENSATORY_LEAVE, effectiveFrom,
                effectiveFrom, null);
        if (!c.ok()) {
            throw new EnterSettingService.SettingException(HttpStatus.UNPROCESSABLE_ENTITY, c.message());
        }
    }
}
