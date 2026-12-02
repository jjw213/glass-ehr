package com.glassehr.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.glassehr.org.OrgDeptService;
import com.glassehr.org.OrgDtos.DeptNode;
import com.glassehr.org.OrgDtos.OrgTree;
import com.glassehr.tenant.EnterCompanyGate;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DbAuthUserResolverTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 13);
    private static final String A = "C001";

    private final AppUserRepository users = mock(AppUserRepository.class);
    private final TenantRolePermissionRepository rolePerms = mock(TenantRolePermissionRepository.class);
    private final OrgDeptService org = mock(OrgDeptService.class);
    private final EnterCompanyGate gate = mock(EnterCompanyGate.class);
    private final DbAuthUserResolver resolver = new DbAuthUserResolver(users, rolePerms, org, gate);
    private final Map<String, Set<Permission>> matrix = TestAuthUsers.v011Matrix();

    private static DeptNode node(long id, Long parent, Long head, DeptNode... children) {
        return new DeptNode(id, "D" + id, "부서" + id, parent, head, 0, TODAY, null, List.of(children));
    }

    /**
     * 1 (부서장 7)
     * ├─ 2 (부서장 8)
     * │   └─ 3
     * └─ 4
     * 5 (부서장 없음)
     */
    private static final OrgTree TREE = new OrgTree(TODAY, List.of(
            node(1, null, 7L, node(2, 1L, 8L, node(3, 2L, null)), node(4, 1L, null)),
            node(5, null, null)));

    @BeforeEach
    void setUp() {
        when(gate.allows(A)).thenReturn(true);
        // C001·C002 는 이용 중인 고객사 T001 소속(#151).
        when(gate.tenantOf(A)).thenReturn("T001");
        when(gate.tenantOf("C002")).thenReturn("T001");
        when(gate.tenantUsable("T001")).thenReturn(true);
        when(org.today()).thenReturn(TODAY);
        // 부서장 범위는 계정 법인(A)의 조직도에서만 계산한다(#122). 다른 법인 조직도는 부르지 않는다.
        when(org.tree(A, TODAY)).thenReturn(TREE);
        // 역할 권한은 고객사별(#180). T001 은 기본 역할(마이그레이션 원본과 같음)을 갖는다.
        when(rolePerms.findPermCodes(eq("T001"), anyCollection())).thenAnswer(inv -> {
            Collection<String> roles = inv.getArgument(1);
            List<String> out = new ArrayList<>();
            for (String r : roles) {
                matrix.getOrDefault(r, Set.of()).forEach(p -> out.add(p.name()));
            }
            return out;
        });
    }

    @Test
    void 부서장_범위는_맡은_부서와_모든_하위부서() {
        assertThat(DeptScope.managedBy(TREE, 7)).containsExactlyInAnyOrder(1L, 2L, 3L, 4L);
        assertThat(DeptScope.managedBy(TREE, 8)).containsExactlyInAnyOrder(2L, 3L);
        assertThat(DeptScope.managedBy(TREE, 9)).isEmpty();
    }

    @Test
    void 조직도_부서장이면_DEPT_HEAD가_자동으로_붙는다() {
        when(users.find(A, "head")).thenReturn(Optional.of(new AppUser(A, "head", 8L, true, Set.of())));
        AuthUser u = resolver.resolve(A, "head", "10.0.0.1").orElseThrow();
        assertThat(u.roles()).containsExactlyInAnyOrder("DEPT_HEAD", "EMPLOYEE");
        assertThat(u.managedDeptIds()).containsExactlyInAnyOrder(2L, 3L);
        assertThat(u.permissions()).containsExactlyInAnyOrder(Permission.EMP_READ_DEPT, Permission.EMP_READ_SELF);
        assertThat(u.canSeeEmployee(99, 3L)).isTrue();
        assertThat(u.canSeeEmployee(99, 1L)).isFalse();
        assertThat(u.canSeeEmployee(99, null)).isFalse();
        assertThat(u.canSeePersonal(99)).isFalse();
        assertThat(u.clientIp()).isEqualTo("10.0.0.1");
    }

    @Test
    void 현재_법인과_주체_법인은_로그인한_법인이다() {
        when(users.find(A, "emp")).thenReturn(Optional.of(new AppUser(A, "emp", 50L, true, Set.of())));
        AuthUser u = resolver.resolve(A, "emp", null).orElseThrow();
        assertThat(u.tenantId()).isEqualTo("T001");
        assertThat(u.enterCd()).isEqualTo(A);
        assertThat(u.homeEnterCd()).isEqualTo(A);
    }

    @Test
    void 고객사가_이용_불가면_남은_세션도_거부하고_다른_고객사_법인으로는_전환되지_않는다() {
        when(users.find(A, "grp")).thenReturn(Optional.of(new AppUser(A, "grp", null, true, Set.of("GROUP_ADMIN"))));
        when(gate.allows("D001")).thenReturn(true);
        when(gate.tenantOf("D001")).thenReturn("T002");
        assertThat(resolver.resolve(A, "grp", "D001", null)).isEmpty();

        when(gate.tenantUsable("T001")).thenReturn(false);
        assertThatThrownBy(() -> resolver.resolve(A, "grp", null))
                .isInstanceOf(TenantUnavailableException.class);
    }

    @Test
    void 그룹_관리자는_다른_법인으로_전환되고_부서장_범위는_비운다() {
        when(gate.allows("C002")).thenReturn(true);
        // 사원 8 은 조직도 부서장이지만, 다른 법인에서는 부서장 범위를 쓰지 않는다.
        when(users.find(A, "grp")).thenReturn(Optional.of(new AppUser(A, "grp", 8L, true, Set.of("GROUP_ADMIN"))));
        AuthUser u = resolver.resolve(A, "grp", "C002", null).orElseThrow();
        assertThat(u.enterCd()).isEqualTo("C002");
        assertThat(u.homeEnterCd()).isEqualTo(A);
        assertThat(u.managedDeptIds()).isEmpty();
        assertThat(u.roles()).doesNotContain("DEPT_HEAD").contains("GROUP_ADMIN");
        assertThat(u.permissions()).contains(Permission.ENTER_SWITCH).doesNotContain(Permission.EMP_READ_DEPT);
        // 주체 법인으로 돌아오면 부서장 범위가 다시 붙는다.
        assertThat(resolver.resolve(A, "grp", A, null).orElseThrow().managedDeptIds()).containsExactlyInAnyOrder(2L, 3L);
    }

    @Test
    void 전환_권한이_없거나_대상_법인을_쓸_수_없으면_빈값() {
        when(gate.allows("C002")).thenReturn(true);
        when(gate.allows("C009")).thenReturn(false);
        when(users.find(A, "adm")).thenReturn(Optional.of(new AppUser(A, "adm", null, true, Set.of("ADMIN"))));
        when(users.find(A, "grp")).thenReturn(Optional.of(new AppUser(A, "grp", null, true, Set.of("GROUP_ADMIN"))));
        assertThat(resolver.resolve(A, "adm", "C002", null)).isEmpty();
        assertThat(resolver.resolve(A, "grp", "C009", null)).isEmpty();
        assertThat(resolver.resolve(A, "grp", null, null)).isEmpty();
    }

    @Test
    void 사용중지_법인이나_법인_없는_요청은_빈값() {
        when(gate.allows("C002")).thenReturn(false);
        when(users.find("C002", "emp")).thenReturn(Optional.of(new AppUser("C002", "emp", 50L, true, Set.of())));
        assertThat(resolver.resolve("C002", "emp", null)).isEmpty();
        assertThat(resolver.resolve(null, "emp", null)).isEmpty();
        verify(users, never()).find("C002", "emp");
    }

    @Test
    void DB에_DEPT_HEAD가_들어있어도_조직도_부서장이_아니면_무시한다() {
        when(users.find(A, "fake")).thenReturn(Optional.of(new AppUser(A, "fake", 50L, true, Set.of("DEPT_HEAD"))));
        AuthUser u = resolver.resolve(A, "fake", null).orElseThrow();
        assertThat(u.roles()).containsExactly("EMPLOYEE");
        assertThat(u.has(Permission.EMP_READ_DEPT)).isFalse();
        assertThat(u.managedDeptIds()).isEmpty();
    }

    @Test
    void 사원_연결이_없는_관리자_계정() {
        when(users.find(A, "admin")).thenReturn(Optional.of(new AppUser(A, "admin", null, true, Set.of("ADMIN"))));
        AuthUser u = resolver.resolve(A, " admin ", null).orElseThrow();
        assertThat(u.roles()).containsExactlyInAnyOrder("ADMIN", "EMPLOYEE");
        assertThat(u.has(Permission.PRIVACY_LOG_READ)).isTrue();
        assertThat(u.has(Permission.RRN_REVEAL)).isFalse();
        assertThat(u.isSelf(1)).isFalse();
        verify(org, never()).tree(any(), any());
    }

    @Test
    void 사용중지_없는_사용자_빈_ID는_빈값() {
        when(users.find(A, "off")).thenReturn(Optional.of(new AppUser(A, "off", 3L, false, Set.of("HR"))));
        when(users.find(A, "none")).thenReturn(Optional.empty());
        assertThat(resolver.resolve(A, "off", null)).isEmpty();
        assertThat(resolver.resolve(A, "none", null)).isEmpty();
        assertThat(resolver.resolve(A, null, null)).isEmpty();
        assertThat(resolver.resolve(A, " ", null)).isEmpty();
    }

    @Test
    void 모르는_권한_코드는_주지_않는다() {
        when(users.find(A, "hr")).thenReturn(Optional.of(new AppUser(A, "hr", null, true, Set.of("HR"))));
        when(rolePerms.findPermCodes(eq("T001"), anyCollection())).thenReturn(List.of("EMP_READ_ALL", "SUPER_POWER"));
        AuthUser u = resolver.resolve(A, "hr", null).orElseThrow();
        assertThat(u.permissions()).containsExactly(Permission.EMP_READ_ALL);
    }

    @Test
    void 역할_권한은_주체_법인_고객사의_역할_정의에서만_읽는다() {
        // 고객사 T002 의 법인 D001. T002 는 "ADMIN" 역할에 사원 조회만 남겼다(#180).
        when(gate.allows("D001")).thenReturn(true);
        when(gate.tenantOf("D001")).thenReturn("T002");
        when(gate.tenantUsable("T002")).thenReturn(true);
        when(users.find("D001", "adm")).thenReturn(Optional.of(new AppUser("D001", "adm", null, true, Set.of("ADMIN"))));
        when(rolePerms.findPermCodes(eq("T002"), anyCollection())).thenReturn(List.of("EMP_READ_ALL"));
        AuthUser u = resolver.resolve("D001", "adm", null).orElseThrow();
        assertThat(u.tenantId()).isEqualTo("T002");
        assertThat(u.permissions()).containsExactly(Permission.EMP_READ_ALL);
        verify(rolePerms, never()).findPermCodes(eq("T001"), anyCollection());
    }

    @Test
    void 여러_역할이면_권한은_합이고_요청자_역할은_원문권한_역할을_고른다() {
        when(users.find(A, "both")).thenReturn(Optional.of(new AppUser(A, "both", null, true, Set.of("ADMIN", "HR"))));
        AuthUser u = resolver.resolve(A, "both", "1.1.1.1").orElseThrow();
        assertThat(u.has(Permission.PRIVACY_LOG_READ)).isTrue();
        assertThat(u.has(Permission.RRN_REVEAL)).isTrue();
        assertThat(u.toActor().role()).isEqualTo(com.glassehr.employee.RequestActor.Role.HR);
        assertThat(u.toActor().actorId()).isEqualTo("both");
        assertThat(u.rolesText()).isEqualTo("ADMIN,EMPLOYEE,HR");
    }

    @Test
    void 사용자_정의_역할의_원문조회_권한도_요청자에_반영한다() {
        when(users.find(A, "rrn-reader"))
                .thenReturn(Optional.of(new AppUser(A, "rrn-reader", null, true, Set.of("CUSTOM_001"))));
        when(rolePerms.findPermCodes(eq("T001"), anyCollection())).thenReturn(List.of("RRN_REVEAL"));

        AuthUser u = resolver.resolve(A, "rrn-reader", null).orElseThrow();

        assertThat(u.has(Permission.RRN_REVEAL)).isTrue();
        assertThat(u.toActor().role()).isEqualTo(com.glassehr.employee.RequestActor.Role.HR);
    }
}
