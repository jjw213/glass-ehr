/**
 * 로그인 직후 화면 데이터(#77). 사용자(/api/auth/me + 사원 목록의 본인 행)·부서(/api/org/tree)·홈 요약(/api/dashboard/summary)·
 * 메시지 대화방(/api/threads, #80)은 Spring 에서 받는다. Node /api/bootstrap 은 더 부르지 않는다(결재·휴가는 #79에서 Spring 으로 옮김).
 * 급여명세는 급여 모듈 전까지 쓰지 않는다(#81: payslips=null → 급여 화면 '준비 중').
 */
import type { DisplayPref } from './display';
import { flattenDepts, seoulToday, type DeptNode, type EmployeeSummary, type OrgTree } from './employees';
import {
  canSeeDashboard, canSwitchEnter, DEPT_COLORS, menuRole,
  type AppData, type AuthMe, type DashboardSummary, type Dept, type EnterCompany, type MessageThread,
  type SessionUser,
} from './types';

type Get = <T>(path: string) => Promise<T>;

/** Spring 조직 트리 → 화면 부서 목록(정렬 순서대로, 색은 순서대로 돌려 쓴다). desc 는 상위 경로. */
export function toDepts(roots: DeptNode[]): Dept[] {
  return flattenDepts(roots).map((d, i) => ({
    id: String(d.deptId), name: d.name, color: DEPT_COLORS[i % DEPT_COLORS.length], desc: d.path, lead: '',
  }));
}

/**
 * 화면에 보이는 모듈 = 켜짐 + 읽기 전용(#428, 해지 뒤 조회만). 서버 modules 가 없으면(이전 서버) 없음 = 모두 켠 것.
 * 쓰기 차단은 서버(403)가 하고 화면은 저장·추가 버튼만 숨긴다.
 */
export function visibleModules(auth: Pick<AuthMe, 'modules' | 'readOnlyModules'>): string[] | undefined {
  if (auth.modules == null) return undefined;
  const ro = Object.keys(auth.readOnlyModules ?? {}).filter((m) => !auth.modules!.includes(m));
  return ro.length > 0 ? [...auth.modules, ...ro] : auth.modules;
}

/**
 * 로그인 사용자. 사원과 연결되지 않은 계정(관리자 등)이거나 목록에 본인이 없으면 이름 대신 로그인 아이디.
 * 법인 이름은 사용 중 법인 목록에서 찾고, 없으면 코드를 보여 준다(#120).
 */
export function toSessionUser(auth: AuthMe, self: EmployeeSummary | undefined, companies: EnterCompany[] = []): SessionUser {
  return {
    loginId: auth.loginId, empId: auth.empId,
    name: self?.name ?? auth.loginId,
    dept: self?.currentDeptId != null ? String(self.currentDeptId) : '',
    role: menuRole(auth.roles), roles: auth.roles, permissions: auth.permissions,
    enterCd: auth.enterCd,
    enterName: companies.find((c) => c.enterCd === auth.enterCd)?.enterName ?? auth.enterCd,
    homeEnterCd: auth.homeEnterCd,
    modules: visibleModules(auth),
    options: auth.options,
    ...(auth.readOnlyModules && Object.keys(auth.readOnlyModules).length > 0
      ? { readOnlyModules: auth.readOnlyModules } : {}),
    ...(auth.sensitivePurges && Object.keys(auth.sensitivePurges).length > 0
      ? { sensitivePurges: auth.sensitivePurges } : {}),
    ...(auth.moduleEndings && auth.moduleEndings.length > 0 ? { moduleEndings: auth.moduleEndings } : {}),
    trialEndsAt: auth.trialEndsAt,
    screens: auth.screens,
    support: auth.support,
    ...(auth.passwordMustChange ? { passwordMustChange: true } : {}),
  };
}

export async function loadAppData(get: Get): Promise<AppData> {
  // 모듈별 API를 부르기 전에 구독 목록을 먼저 확인한다. 꺼진 모듈의 403 때문에 로그인 전체가 실패하면 안 된다(#154).
  const auth = await get<AuthMe>('/auth/me');
  // 비밀번호를 먼저 바꿔야 하는 세션(#256)은 서버가 다른 API 를 403 으로 막는다 → 내 정보만 들고 변경 화면으로 간다.
  if (auth.passwordMustChange) {
    return { me: toSessionUser(auth, undefined), depts: [], dashboard: null, payslips: null, threads: [], companies: [] };
  }
  // 사원·부서·요약·메시지는 서버가 세션의 현재 법인(#120 전환 포함) 조건으로 거른다. 화면은 법인 코드를 보내지 않는다.
  const [tree, threads] = await Promise.all([
    get<OrgTree>(`/org/tree?date=${encodeURIComponent(seoulToday())}`),
    // 지원 전환 중에는 메신저 전체를 서버가 막는다(#197, 403) → 부르지 않는다. 메시지 화면 조회 권한이 없어도(#250) 부르지 않는다.
    !auth.support && (auth.modules == null || (visibleModules(auth) ?? []).includes('messages'))
      && (auth.screens == null || (auth.screens.messages ?? []).includes('VIEW'))
      ? get<MessageThread[]>('/threads') : Promise.resolve([]),
  ]);
  // 사원 목록은 권한에 맞게 서버가 거른다(일반 사원은 본인만). 요약은 볼 권한이 있을 때만 부른다(없으면 403).
  // 그룹 관리자의 전환 목록은 세션 고객사의 법인만 주는 /auth/switch-enters 에서 받는다(#152).
  // 화면 설정(#390)은 첫 화면부터 저장한 배경으로 그리도록 함께 받는다. 실패해도 로그인은 이어 가고 제품 기본값을 쓴다.
  const [list, dashboard, companies, display] = await Promise.all([
    auth.empId == null ? Promise.resolve<EmployeeSummary[]>([]) : get<EmployeeSummary[]>('/employees'),
    canSeeDashboard(auth.permissions) ? get<DashboardSummary>('/dashboard/summary') : Promise.resolve(null),
    get<EnterCompany[]>(canSwitchEnter(auth.permissions) ? '/auth/switch-enters' : '/enter-companies'),
    get<DisplayPref>('/me/display').catch(() => undefined),
  ]);
  const self = list.find((e) => e.empId === auth.empId);
  // 급여명세서는 급여 모듈에서 새로 만든다(#81). 휴가·결재는 화면이 Spring API를 직접 부른다(#79).
  return {
    me: toSessionUser(auth, self, companies),
    depts: toDepts(tree.roots),
    dashboard,
    payslips: null, threads, companies,
    ...(display ? { display } : {}),
  };
}
