package com.glassehr.org;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.glassehr.org.OrgDtos.DeptCloseRequest;
import com.glassehr.org.OrgDtos.DeptCreateRequest;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

/** Oracle 실DB: 코스트센터 저장과 부서 이력의 사업장·코스트센터(V148, FK). 실행 조건 ORACLE_IT=true. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "ORACLE_IT", matches = "true")
class CostCenterOracleTest {

    @Autowired
    private CostCenterService costCenters;

    @Autowired
    private CostCenterStore store;

    @Autowired
    private OrgDeptService org;

    @Test
    void 코스트센터를_만들어_부서에_붙이고_쓰는_동안은_지우지_못한다() {
        String site = store.sites("C001").get(0).siteCode();
        costCenters.create("C001", new CostCenterService.SaveRequest("IT-CC1", "IT 코스트센터", true, 10, null), "it");
        LocalDate d = org.today();
        long dept = org.create("C001", new DeptCreateRequest("ITCC_DEPT", "IT 부서", null, null, 0, d, null, site, "IT-CC1"))
                .deptId();
        var node = org.tree("C001", d).roots().stream().filter(n -> n.deptId() == dept).findFirst().orElseThrow();
        assertThat(node.siteCode()).isEqualTo(site);
        assertThat(node.costCenterCode()).isEqualTo("IT-CC1");
        assertThat(store.find("C001", "IT-CC1").orElseThrow().deptCount()).isEqualTo(1);
        assertThatThrownBy(() -> costCenters.delete("C001", "IT-CC1")).isInstanceOf(OrgException.class);
    }

    @Test
    void 내일_폐지할_부서는_오늘도_세고_내일_신설할_부서는_제외한다() {
        LocalDate today = org.today();
        LocalDate tomorrow = today.plusDays(1);
        costCenters.create("C001", new CostCenterService.SaveRequest("IT-CC2", "예약 예시", true, 10, null), "it");
        org.create("C001", new DeptCreateRequest("ITCC_NEXT", "신설 예시", null, null, 0, tomorrow, null, null, "IT-CC2"));
        assertThat(store.find("C001", "IT-CC2").orElseThrow().deptCount()).isZero();

        long dept = org.create("C001", new DeptCreateRequest("ITCC_NOW", "폐지 예시", null, null, 0, today, null, null, "IT-CC2"))
                .deptId();
        org.close("C001", dept, new DeptCloseRequest(tomorrow, null));
        assertThat(store.find("C001", "IT-CC2").orElseThrow().deptCount()).isEqualTo(1);
    }
}
