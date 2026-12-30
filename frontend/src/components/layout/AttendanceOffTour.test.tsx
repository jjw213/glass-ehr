import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData } from '../../api';
import { NAV, navGroupsFor, offModuleOf } from '../../nav';
import { PAGE_IDS, type PageId } from '../../state/store';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

// #287·#433 실제 세션처럼 읽기 전용 모듈도 표시 목록에 넣는다.
const BASE = ['home', 'hr', 'approval', 'messages', 'system', 'settings'];
const PAYROLL_API = /^\/api\/(pay-|payroll-inputs|social-insurance|me\/payslips|forms\/pay-items)/;
const ATTENDANCE_API = /^\/api\/(attendance(\/|-codes)|work-periods|overtime-requests)/;

let page: PageId = 'home';
const toasts: string[] = [];
const data: AppData = {
  me: {
    loginId: 'admin1', empId: 1, name: '가짜관리자', dept: '', role: 'ADMIN', roles: ['ADMIN'],
    screens: Object.fromEntries(NAV.map((n) => [n.id, ['VIEW', 'WRITE', 'DELETE']])),
    permissions: [...new Set(NAV.flatMap((n) => [n.permission ?? []].flat()))],
    enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001', modules: BASE,
  },
  companies: [], depts: [], dashboard: null, payslips: null, threads: [],
};
// 함수·배열이 렌더마다 바뀌면 화면의 useEffect 가 끝없이 다시 돌아서 한 객체를 계속 쓴다.
const stable = {
  data, go: vi.fn(), toast: (t: string) => { toasts.push(t); }, dept: () => undefined,
  pendingApprovals: [], pendingCount: 0, unreadCount: 0, refreshApprovals: vi.fn(), refreshThreads: vi.fn(async () => undefined),
  send: vi.fn(async () => undefined), loadMessages: vi.fn(async () => undefined), markRead: vi.fn(),
  menu: null, refreshMenu: vi.fn(), toasts: [], night: false, setNight: vi.fn(), scene: 'aurora', setScene: vi.fn(),
  enterSwitching: false, switchEnter: vi.fn(async () => true), refreshSession: vi.fn(async () => true), signOut: vi.fn(async () => undefined),
  onSessionLost: vi.fn(),
  theme: { accent: '#ff7a2f', glass: 'normal', fontSize: 'normal' },
  companyTheme: { accent: '#ff7a2f', glass: 'normal', fontSize: 'normal' },
  themePreview: null, setThemePreview: vi.fn(), saveTheme: vi.fn(async () => true),
  displayLocked: false, displayEditable: true, setDisplay: vi.fn(), photo: null, refreshDisplay: vi.fn(async () => undefined),
};
let current: typeof stable & { page: PageId } = { ...stable, page };
const store = () => (current.page === page ? current : (current = { ...stable, page }));
vi.mock('../../state/store', async (orig) => ({
  ...(await orig<typeof import('../../state/store')>()),
  useStore: () => store(),
  useData: () => data,
}));
vi.mock('../../hooks/useMediaQuery', () => ({ useIsMobile: () => false, usePhoneScreen: () => false }));
vi.mock('./DesktopNav', () => ({ DesktopNav: () => null }));
vi.mock('./MobileSidebar', () => ({ MobileSidebar: () => null }));
vi.mock('../ui', async (orig) => ({ ...(await orig<typeof import('../ui')>()), Toasts: () => null }));

const { AppShell } = await import('./AppShell');

describe.each([
  { name: '근태 꺼짐·급여 켜짐', modules: [...BASE, 'payroll'], readOnly: false },
  { name: '근태 켜짐·급여 꺼짐', modules: [...BASE, 'attendance'], readOnly: false },
  { name: '둘 다 꺼짐', modules: BASE, readOnly: false },
  { name: '급여 읽기 전용', modules: [...BASE, 'attendance', 'payroll'], readOnly: true },
])('$name 화면 둘러보기', ({ modules, readOnly }) => {
  const payroll = modules.includes('payroll');
  const attendance = modules.includes('attendance');
  let host: HTMLDivElement;
  let root: Root;
  const urls: string[] = [];
  const writes: string[] = [];
  beforeEach(() => {
    data.me.modules = modules;
    data.me.readOnlyModules = readOnly ? { payroll: '2099-12-31' } : {};
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    writes.length = 0; urls.length = 0; toasts.length = 0;
    // 모든 요청은 "없음"으로 답한다. 꺼진 모듈의 요청은 실패해도 기록한다.
    vi.stubGlobal('fetch', vi.fn(async (url: string, init?: RequestInit) => {
      if (readOnly && PAYROLL_API.test(url) && (init?.method ?? "GET") !== "GET") writes.push(url);
      urls.push(url);
      return new Response(JSON.stringify({ message: '없음' }), { status: 404, headers: { 'Content-Type': 'application/json' } });
    }));
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.unstubAllGlobals(); });

  const visible = PAGE_IDS.filter((p) => offModuleOf(p, modules) === null);
  const payPages = NAV.filter((n) => n.module === 'payroll').map((n) => n.id);

  it('메뉴와 주소에 구독한 화면만 허용한다', () => {
    const menu = navGroupsFor('ADMIN', data.me.permissions, modules, null, data.me.screens, data.me.readOnlyModules).flatMap((g) => g.items.map((n) => n.id));
    for (const p of ['attendance', 'leaves', 'overtime', 'attendanceClosing', 'attendanceRecordPolicies', 'workSiteGeofences'] as PageId[]) {
      expect(visible.includes(p)).toBe(attendance);
    }
    for (const p of payPages) {
      expect(visible.includes(p)).toBe(payroll);
      expect(menu.includes(p)).toBe(payroll && (!readOnly || p === 'payroll' || p === 'payRuns'));
    }
    expect(visible).toEqual(expect.arrayContaining(['home', 'people', 'org', 'approvals', 'messages', 'codes']));
  });

  if (!payroll) it.each(payPages)('%s 주소로 직접 들어가도 급여 요청 없이 안내한다', async (p) => {
    page = p;
    await act(async () => { root.render(<AppShell />); });
    expect(host.querySelector('main')?.textContent).toContain('구독하지 않은 기능이에요');
    expect(urls.filter((u) => PAYROLL_API.test(u))).toEqual([]);
  });

  it('둘러보는 화면은 실제로 서버를 부른다(호출 기록이 비어서 통과하는 게 아님)', async () => {
    page = 'people';
    await act(async () => { root.render(<AppShell />); });
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    expect(urls.some((u) => u.startsWith('/api/employees'))).toBe(true);
  });

  it.each(visible)('%s 화면을 열어도 꺼진 모듈 호출 없이 화면이 그려진다', async (p) => {
    page = p;
    await act(async () => { root.render(<AppShell />); });
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    if (!attendance) expect(urls.filter((u) => ATTENDANCE_API.test(u))).toEqual([]);
    const main = host.querySelector('main');
    expect(main?.textContent?.trim()).toBeTruthy();
    if (!payroll) expect(urls.filter((u) => PAYROLL_API.test(u))).toEqual([]);
    if (!payroll && (p === 'home' || p === 'retirements')) expect(main?.textContent).not.toContain('급여');
    if (readOnly && payPages.includes(p)) expect(main?.classList.contains('page--readonly')).toBe(true);
    if (readOnly) {
      expect(urls.filter((u) => PAYROLL_API.test(u) && !/^\/api\/(me\/payslips|pay-runs)(\?|$)/.test(u))).toEqual([]);
      if (payPages.includes(p) && p !== 'payroll' && p !== 'payRuns') {
        expect(main?.textContent).toContain('확정된 급여대장만');
        expect(urls.filter((u) => PAYROLL_API.test(u))).toEqual([]);
      }
    }
    expect(writes).toEqual([]);
    expect(main?.textContent).not.toContain('구독하지 않은 기능이에요');
    expect(toasts.filter((t) => t.includes('구독'))).toEqual([]);
  });
});
