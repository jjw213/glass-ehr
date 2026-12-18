package com.glassehr.menu;

import com.glassehr.auth.AuthUser;
import com.glassehr.auth.RequiresModule;
import com.glassehr.auth.RequiresPermission;
import com.glassehr.auth.ScreenExempt;
import com.glassehr.menu.MenuService.MyMenu;
import com.glassehr.tenant.TenantModules;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 내 메뉴(#245). GET /api/menu — 세션의 현재 법인 메뉴에서 숨긴 화면·꺼진 모듈의 화면을 뺀 대메뉴·화면·이름.
 * 로그인만 필요하다. 역할별 화면 권한은 메뉴권한 후속 이슈에서 반영한다(docs/menu-permission-design.md 3.3).
 */
@RestController
public class MenuController {

    private final MenuService service;

    public MenuController(MenuService service) {
        this.service = service;
    }

    // 홈(필수 모듈)과 같이 항상 켜져 있다. 꺼진 모듈의 화면은 결과에서 뺀다.
    @RequiresModule(TenantModules.HOME)
    @RequiresPermission
    @GetMapping("/api/menu")
    @ScreenExempt("내 메뉴(부트스트랩·법인 전환)")
    public MyMenu myMenu(AuthUser user) {
        return service.myMenu(user);
    }
}
