package com.glassehr.appointment;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.glassehr.code.AppointmentTypeRule;
import com.glassehr.code.AppointmentTypeRuleRepository;
import com.glassehr.code.AppointmentTypeRules;
import com.glassehr.code.CodeGroups;
import com.glassehr.code.CodeSysTypes.ReasonRule;
import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeId;
import com.glassehr.code.CommonCodeRepository;
import com.glassehr.tenant.EnterSettingKey;
import com.glassehr.tenant.EnterSettingService;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 발령 서비스 테스트용 공통코드 가짜(#142). 발령유형 코드는 처리방식(process_type)을 갖고,
 * 시드(V014·V053)와 같은 코드·이름·처리방식·순서다. 규칙 행 저장소도 메모리로 둔다.
 */
final class ApptTypeTestCodes {

    /** 시드 발령유형: 코드 → {이름, 처리방식}. 순서는 시드 sort_order 순서. */
    static final Map<String, String[]> SEED = new LinkedHashMap<>();

    static {
        SEED.put("HIRE", new String[] {"입사", "HIRE"});
        SEED.put("TRANSFER", new String[] {"전보", "TRANSFER"});
        SEED.put("PROMOTION", new String[] {"승진", "GRADE_CHANGE"});
        SEED.put("TITLE_CHANGE", new String[] {"직책", "TITLE_CHANGE"});
        SEED.put("LEAVE", new String[] {"휴직", "LEAVE"});
        SEED.put("RETURN", new String[] {"복직", "RETURN"});
        SEED.put("RETIREMENT", new String[] {"퇴직", "RETIREMENT"});
    }

    final Map<CommonCodeId, CommonCode> store;
    final Map<String, AppointmentTypeRule> ruleStore = new HashMap<>();
    final AppointmentTypeRuleRepository ruleRepo = mock(AppointmentTypeRuleRepository.class);
    private int nextSort = 1000;

    ApptTypeTestCodes(CommonCodeRepository codes, Map<CommonCodeId, CommonCode> store) {
        this.store = store;
        when(codes.findByEnterCdAndGroupCodeAndCode(any(), any(), any())).thenAnswer(inv -> Optional.ofNullable(store.get(
                new CommonCodeId(inv.<String>getArgument(0), inv.<String>getArgument(1), inv.<String>getArgument(2)))));
        when(codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(any(), any())).thenAnswer(inv -> store.values()
                .stream()
                .filter(c -> c.getEnterCd().equals(inv.getArgument(0)) && c.getGroupCode().equals(inv.getArgument(1)))
                .sorted(Comparator.comparingInt(CommonCode::getSortOrder).thenComparing(CommonCode::getCode))
                .toList());
        when(ruleRepo.findByEnterCdAndCode(any(), any()))
                .thenAnswer(inv -> Optional.ofNullable(ruleStore.get(inv.<String>getArgument(1))));
        int sort = 10;
        for (Map.Entry<String, String[]> s : SEED.entrySet()) {
            put("C001", CodeGroups.APPOINTMENT_TYPE, s.getKey(), s.getValue()[0], s.getValue()[1], sort, true, true);
            sort += 10;
        }
        // 휴직 유형 기본 코드 4개(V078, #115): 코드값 = 처리방식
        int loaSort = 10;
        for (String t : List.of("WORK_INJURY", "PARENTAL_LEAVE", "PERSONAL", "OTHER")) {
            put("C001", CodeGroups.LEAVE_OF_ABSENCE_TYPE, t, t, t, loaSort, true, true);
            loaSort += 10;
        }
    }

    /** 코드 하나(가짜). 발령유형 시드 코드면 시드 이름·처리방식을 쓴다. */
    CommonCode code(String group, String code, boolean active) {
        String[] seed = CodeGroups.APPOINTMENT_TYPE.equals(group) ? SEED.get(code) : null;
        return put("C001", group, code, seed == null ? code : seed[0], seed == null ? null : seed[1], nextSort++,
                active, seed != null);
    }

    /** 정렬 순서를 정해 넣는다(직급 상향·하향 판단용). */
    CommonCode code(String group, String code, int sortOrder) {
        return put("C001", group, code, code, null, sortOrder, true, false);
    }

    /** 관리자가 추가한 발령코드(기본 코드 아님). */
    CommonCode adminApptType(String code, String name, String sysType) {
        return put("C001", CodeGroups.APPOINTMENT_TYPE, code, name, sysType, nextSort++, true, false);
    }

    /** 퇴직사유 코드(처리방식 포함). */
    CommonCode retireReason(String code, String sysType) {
        return put("C001", CodeGroups.RETIREMENT_REASON, code, code, sysType, nextSort++, true, false);
    }

    /** 발령코드의 사유 규칙 행을 저장한다(PUT /api/appointment-type-rules/{code} 와 같은 결과). */
    void rule(String code, ReasonRule rule, String lawRef) {
        AppointmentTypeRule r = mock(AppointmentTypeRule.class);
        when(r.getEnterCd()).thenReturn("C001");
        when(r.getCode()).thenReturn(code);
        when(r.getReasonRule()).thenReturn(rule);
        when(r.getLawRef()).thenReturn(lawRef);
        ruleStore.put(code, r);
    }

    AppointmentTypeRules rules(CommonCodeRepository codes) {
        return new AppointmentTypeRules(ruleRepo, codes);
    }

    /** 취소 사유 필수(기본값 1). */
    static EnterSettingService settings(int cancelReasonRequired) {
        EnterSettingService s = mock(EnterSettingService.class);
        when(s.valueToday(any(), any())).thenReturn(0);
        when(s.valueToday(any(), org.mockito.ArgumentMatchers.eq(EnterSettingKey.APPOINTMENT_CANCEL_REASON_REQUIRED)))
                .thenReturn(cancelReasonRequired);
        return s;
    }

    private CommonCode put(String enterCd, String group, String code, String name, String sysType, int sortOrder,
            boolean active, boolean system) {
        CommonCode c = mock(CommonCode.class);
        when(c.getEnterCd()).thenReturn(enterCd);
        when(c.getGroupCode()).thenReturn(group);
        when(c.getCode()).thenReturn(code);
        when(c.getCodeName()).thenReturn(name);
        when(c.getProcessType()).thenReturn(sysType);
        when(c.getSortOrder()).thenReturn(sortOrder);
        when(c.isActive()).thenReturn(active);
        when(c.isSystem()).thenReturn(system);
        store.put(new CommonCodeId(enterCd, group, code), c);
        return c;
    }
}
