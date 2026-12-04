package com.glassehr.dataimport;

import com.glassehr.code.CommonCode;
import com.glassehr.code.CommonCodeRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 공통코드 칸을 코드 또는 이름으로 받아 코드로 바꾼다(#206). 없는 값은 행 오류로 남기고 코드를 만들지 않는다.
 * 사용 여부(사용 안 함 코드)는 대상의 저장 검사가 본다. 한 번 검사하는 동안 그룹별 코드 목록을 한 번만 읽는다.
 */
public final class ImportCodes {

    private final CommonCodeRepository codes;
    private final String enterCd;
    private final Map<String, List<CommonCode>> cache = new HashMap<>();

    public ImportCodes(CommonCodeRepository codes, String enterCd) {
        this.codes = codes;
        this.enterCd = enterCd;
    }

    /**
     * 칸 값이 코드(대소문자 무시)면 그 코드, 아니면 이름이 같은 코드. 이름이 같은 코드가 여럿이면 사용 중인 것 하나만 받고,
     * 그래도 여럿이면 오류(코드를 새로 만들지 않는다). 빈 칸은 null. 오류면 row 에 오류를 넣고 칸 값을 그대로 돌려준다.
     */
    public String resolve(ImportRow row, ImportColumn col, String group, String label) {
        String v = row.text(col);
        if (v == null) {
            return null;
        }
        List<CommonCode> list = cache.computeIfAbsent(group,
                g -> codes.findByEnterCdAndGroupCodeOrderBySortOrderAscCodeAsc(enterCd, g));
        String upper = v.toUpperCase(Locale.ROOT);
        for (CommonCode c : list) {
            if (c.getCode().equals(upper)) {
                return c.getCode();
            }
        }
        List<CommonCode> byName = list.stream()
                .filter(c -> c.getCodeName() != null && c.getCodeName().strip().equals(v)).toList();
        if (byName.size() > 1) {
            byName = byName.stream().filter(CommonCode::isActive).toList();
        }
        if (byName.size() == 1) {
            return byName.get(0).getCode();
        }
        if (byName.size() > 1) {
            row.error("이름이 같은 " + label + " 코드가 여러 개예요. 코드로 써 주세요: " + v);
        } else {
            row.error("없는 " + label + " 코드예요: " + v);
        }
        // 이 행은 이미 오류라 저장하지 않는다. 칸 값을 그대로 돌려줘 필수 칸 검사가 "선택해 주세요"를 한 번 더 붙이지 않게 한다.
        return v;
    }
}
