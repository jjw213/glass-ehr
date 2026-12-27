package com.glassehr.org;

import com.glassehr.org.CostCenterStore.CostCenter;
import com.glassehr.org.CostCenterStore.Site;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 코스트센터 관리(조직도, 2026-12-27). 부서에 붙여 4대보험 회사 부담·예수금을 코스트센터별로 모은다.
 * 부서 이력이 한 번이라도 쓴 코스트센터는 지우지 못한다(이력이 가리키므로) — 사용 안 함으로 바꾼다.
 */
@Service
public class CostCenterService {

    static final Pattern CODE = Pattern.compile("^[A-Z0-9][A-Z0-9_-]{0,19}$");
    static final int NAME_MAX = 100;
    static final int MEMO_MAX = 200;

    public record RefsView(List<Site> sites, List<CostCenter> costCenters) {
    }

    public record SaveRequest(String code, String name, Boolean use, Integer sortOrder, String memo) {
    }

    private final CostCenterStore store;
    private final OrgWriteLock lock;

    public CostCenterService(CostCenterStore store, OrgWriteLock lock) {
        this.store = store;
        this.lock = lock;
    }

    @Transactional(readOnly = true)
    public RefsView refs(String enterCd) {
        return new RefsView(store.sites(enterCd), store.list(enterCd));
    }

    @Transactional
    public CostCenter create(String enterCd, SaveRequest req, String actor) {
        lock.acquire();
        CostCenter c = valid(req, null);
        if (store.find(enterCd, c.code()).isPresent()) {
            throw OrgException.conflict("이미 있는 코스트센터 코드예요: " + c.code());
        }
        store.insert(enterCd, c, actor);
        return store.find(enterCd, c.code()).orElseThrow();
    }

    @Transactional
    public CostCenter update(String enterCd, String code, SaveRequest req, String actor) {
        lock.acquire();
        store.find(enterCd, code).orElseThrow(() -> OrgException.notFound("코스트센터를 찾을 수 없어요: " + code));
        store.update(enterCd, valid(req, code), actor);
        return store.find(enterCd, code).orElseThrow();
    }

    @Transactional
    public void delete(String enterCd, String code) {
        lock.acquire();
        store.find(enterCd, code).orElseThrow(() -> OrgException.notFound("코스트센터를 찾을 수 없어요: " + code));
        if (store.referenced(enterCd, code)) {
            throw OrgException.conflict("부서 이력이 쓰는 코스트센터는 지울 수 없어요. 사용 안 함으로 바꿔 주세요");
        }
        store.delete(enterCd, code);
    }

    private static CostCenter valid(SaveRequest req, String fixedCode) {
        if (req == null) {
            throw OrgException.badRequest("내용이 없어요");
        }
        String code = fixedCode != null ? fixedCode : req.code() == null ? "" : req.code().strip();
        if (!CODE.matcher(code).matches()) {
            throw OrgException.badRequest("코스트센터 코드는 영문 대문자·숫자·밑줄·하이픈 20자 이내로 써 주세요(첫 글자는 영문 대문자나 숫자)");
        }
        String name = req.name() == null ? "" : req.name().strip();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw OrgException.badRequest("코스트센터 이름은 1~" + NAME_MAX + "자로 써 주세요");
        }
        int sort = req.sortOrder() == null ? 0 : req.sortOrder();
        if (sort < 0 || sort > 99999) {
            throw OrgException.badRequest("정렬 순서는 0~99999 사이예요");
        }
        String memo = req.memo() == null || req.memo().isBlank() ? null : req.memo().strip();
        if (memo != null && memo.length() > MEMO_MAX) {
            throw OrgException.badRequest("메모는 " + MEMO_MAX + "자까지예요");
        }
        return new CostCenter(code, name, req.use() == null || req.use(), sort, memo, 0);
    }
}
