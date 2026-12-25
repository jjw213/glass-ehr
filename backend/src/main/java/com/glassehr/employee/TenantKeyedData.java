package com.glassehr.employee;

/**
 * 고객사 데이터 키(tenant_key DEK)로 암호화한 주민등록번호 밖의 표(예: 급여 지급 계좌, #415).
 * {@link RrnKeyMigration}이 키 교체 때 이 표도 지금 키로 옮기고, 남은 행이 없을 때만 옛 키를 파기한다
 * (옮기지 않고 파기하면 그 행을 영영 풀 수 없다). 구현은 다른 모듈에 두고 인사 모듈은 이 인터페이스만 안다.
 */
public interface TenantKeyedData {

    /** 한 묶음 결과. lastId = 이번 묶음 마지막 행 id(다음 묶음은 그 뒤부터), rows = 읽은 행 수, failed = 못 옮긴 행 수. */
    record Batch(long lastId, int rows, int failed) {
    }

    /** 고객사의 전체 행 수. */
    long countForTenant(String tenantId);

    /** 지금 키 버전이 아닌 행 수. */
    long countPendingForTenant(String tenantId, int activeVersion);

    /**
     * id 가 after 보다 큰 옮길 행을 limit 개까지 지금 키로 다시 암호화한다. 풀지 못한 행은 그대로 두고 failed 로 센다
     * (로그에 원문·키를 남기지 않는다). 호출자가 트랜잭션과 고객사 잠금을 잡는다.
     */
    Batch reencrypt(String tenantId, TenantRrnKeys keys, TenantRrnKeys.DataKey current, long after, int limit);
}
