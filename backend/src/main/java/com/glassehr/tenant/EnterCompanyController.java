package com.glassehr.tenant;

import com.glassehr.auth.PublicApi;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 로그인 화면 회사 선택용 법인 목록(#118, docs/tenant-design.md 4.1).
 * 로그인 전에 불러야 하므로 {@link PublicApi}다. 사용 중인(use_yn='Y') 법인의 코드·이름만 돌려주고
 * 사업자등록번호 등 다른 열은 내보내지 않는다.
 * 식별된 고객사(서브도메인·로그인 세션·회사 코드, {@link TenantIdentifier})의 법인만 준다(#153, docs/saas-design.md 2.3).
 * 고객사가 정해지지 않으면 빈 목록이 아니라 400 이다(전체 법인 목록을 내보내지 않는다).
 * <ul>
 *   <li>GET /api/enter-companies — 200 [{enterCd, enterName}] (정렬 순서·코드 순), 고객사 미식별 400</li>
 * </ul>
 */
@RestController
public class EnterCompanyController {

    private final EnterCompanyRepository repository;
    private final TenantIdentifier identifier;

    public EnterCompanyController(EnterCompanyRepository repository, TenantIdentifier identifier) {
        this.repository = repository;
        this.identifier = identifier;
    }

    public record EnterCompanyView(String enterCd, String enterName) {
    }

    @GetMapping("/api/enter-companies")
    @PublicApi
    public ResponseEntity<?> list(HttpServletRequest req) {
        String tenantId = identifier.tenantIdOf(req);
        if (tenantId == null) {
            return ResponseEntity.badRequest().body(Map.of("error", "회사 코드를 먼저 입력해 주세요"));
        }
        List<EnterCompanyView> list = repository.findByTenantIdAndActiveTrueOrderBySortOrderAscEnterCdAsc(tenantId)
                .stream()
                .map(c -> new EnterCompanyView(c.getEnterCd(), c.getEnterName()))
                .toList();
        return ResponseEntity.status(HttpStatus.OK).body(list);
    }
}
