package com.glassehr.setting;

import com.glassehr.code.CodeDtos.UsagePage;
import com.glassehr.code.CodeDtos.UsageSummary;
import com.glassehr.code.CodeDtos.UsageTable;
import com.glassehr.code.CodeReferences.Ref;
import com.glassehr.code.CodeUsageRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/**
 * 설정 대상 공통 규칙(docs/common-parts-design.md 7.1·7.3, #223): 삭제 대신 숨김, 사용처 보기.
 * 공통코드의 사용처 조회({@link CodeUsageRepository})와 응답 모양을 그대로 쓴다. 설정 ID 는 문자열로 넘겨
 * NUMBER 컬럼과 비교한다(Oracle 이 숫자로 바꿔 비교). 존재·권한 검사와 오류 형식은 각 설정 서비스가 맡는다.
 */
@Service
public class SettingUsageService {

    /** 공통코드와 같은 문구(7.1). */
    public static final String IN_USE_MESSAGE = "사용 중이라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요";

    public static final int PAGE_SIZE = 20;

    private final CodeUsageRepository usages;

    public SettingUsageService(CodeUsageRepository usages) {
        this.usages = usages;
    }

    /** 이 설정을 참조하는 테이블별 건수. 건수가 0인 테이블은 뺀다. */
    public List<UsageTable> usedBy(String enterCd, String kind, long id) {
        List<UsageTable> result = new ArrayList<>();
        for (Ref ref : SettingReferences.of(kind)) {
            long n = usages.count(enterCd, ref, Long.toString(id));
            if (n > 0) {
                result.add(new UsageTable(ref.table(), ref.label(), n));
            }
        }
        return result;
    }

    /** 참조 중이면 409 에 쓸 문구, 아니면 빈 값. 예: "사용 중이라 ... (휴가 원장 3건)". */
    public Optional<String> inUseMessage(String enterCd, String kind, long id) {
        List<UsageTable> used = usedBy(enterCd, kind, id);
        if (used.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(IN_USE_MESSAGE + " ("
                + used.stream().map(u -> u.label() + " " + u.count() + "건").collect(Collectors.joining(", ")) + ")");
    }

    /** 사용처 요약(공통코드와 같은 모양, groupCode 자리에 설정 종류, code 자리에 설정 ID). */
    public UsageSummary summary(String enterCd, String kind, long id, boolean rowsVisible) {
        List<UsageTable> tables = usedBy(enterCd, kind, id);
        long total = tables.stream().mapToLong(UsageTable::count).sum();
        return new UsageSummary(kind, Long.toString(id), total, tables, rowsVisible);
    }

    /**
     * 사용처 행 목록(사번·이름·일자). 호출하는 쪽이 존재·조회 권한을 확인한다.
     * 이 설정을 참조하지 않는 테이블이면 빈 값, page 가 음수면 IllegalArgumentException.
     */
    public Optional<UsagePage> rows(String enterCd, String kind, long id, String table, int page) {
        if (page < 0) {
            throw new IllegalArgumentException("페이지는 0 이상이어야 해요");
        }
        return SettingReferences.find(kind, table).map(ref -> {
            String code = Long.toString(id);
            long total = usages.count(enterCd, ref, code);
            long offset = (long) page * PAGE_SIZE;
            var rows = offset >= total ? List.<CodeUsageRepository.UsageRow>of()
                    : usages.rows(enterCd, ref, code, (int) offset, PAGE_SIZE);
            return new UsagePage(ref.table(), ref.label(), ref.dateLabel(), total, page, PAGE_SIZE, rows);
        });
    }
}
