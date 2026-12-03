package com.glassehr.support;

import java.util.List;
import org.springframework.data.repository.Repository;

/**
 * 지원 전환 작업 기록(V068). 추가와 조회만 있다 — 수정·삭제 메서드를 두지 않는다(CrudRepository 가 아닌 Repository).
 * 보관 기간이 지난 기록의 파기는 legal_rate 항목을 받은 뒤 별도 파기 작업에서 한다(docs/support-login-design.md 4.4).
 */
public interface SupportLoginActionRepository extends Repository<SupportLoginAction, Long> {

    SupportLoginAction save(SupportLoginAction action);

    /** 전환 한 번의 기록(시간순). */
    List<SupportLoginAction> findByEnterCdAndSupportIdOrderByActionIdAsc(String enterCd, Long supportId);
}
