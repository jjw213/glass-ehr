package com.glassehr.tenant;

import java.time.LocalDate;
import java.util.List;

/**
 * 모듈 해지 예약(#429) 때 보여 줄 "진행 중 작업 건수". 각 모듈이 자기 테이블을 읽어 구현하고, 운영자 콘솔·고객사 안내는
 * 이 인터페이스로만 묻는다(모듈 내부를 직접 읽지 않음). 개인정보·금액 없이 고객사 전체(모든 법인) 건수만 돌려준다.
 */
public interface ModulePendingWork {

    /** 진행 중 작업 한 종류. key = 화면·테스트용 고정 키, label = 사람이 읽는 이름, count = 건수(0 이상). */
    record Item(String key, String label, long count) {
    }

    /** 이 구현이 답하는 모듈({@link TenantModules} 값). */
    String moduleId();

    /** 그 고객사의 진행 중 작업. today = 오늘(Asia/Seoul). 건수가 0인 항목도 돌려준다(화면에 "없음"으로 보임). */
    List<Item> pending(String tenantId, LocalDate today);
}
