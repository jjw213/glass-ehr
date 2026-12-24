import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData } from '../../api';
import { NAV, offModuleOf } from '../../nav';
import { PAGE_IDS, type PageId } from '../../state/store';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/**
 * #287 근태 모듈을 끈 데모 고객사로 모든 화면을 둘러본다.
 * 화면이 실제로 그려지고(빈 화면·안내 화면 아님), 근태 API(/attendance·/attendance-codes·/work-periods·/overtime-requests)를 한 번도 부르지 않아야 한다.
 */
const MODULES = ['home', 'hr', 'payroll', 'approval', 'messages', 'system', 'settings'];
const ATTENDANCE_API = /^\/api\/(attendance(\/|-codes)|work-periods|overtime-requests)/;

let page: PageId = 'home';
const toasts: string[] = [];
const data: AppData = {
  me: {
    loginId: 'admin1', empId: 1, name: '가짜관리자', dept: '', role: 'ADMIN', roles: ['ADMIN'],
    permissions: [...new Set(NAV.flatMap((n) => [n.permission ?? []].flat()))],
    enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001', modules: MODULES,
  },
  companies: [], depts: [], dashboard: null, payslips: [], threads: [],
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
vi.mock('../../hooks/useMediaQuery', () => ({ useIsMobile: () => false }));
vi.mock('./DesktopNav', () => ({ DesktopNav: () => null }));
vi.mock('./MobileSidebar', () => ({ MobileSidebar: () => null }));
vi.mock('../ui', async (orig) => ({ ...(await orig<typeof import('../ui')>()), Toasts: () => null }));

const { AppShell } = await import('./AppShell');

describe('근태 모듈을 끈 고객사 화면 둘러보기 (#287)', () => {
  let host: HTMLDivElement;
  let root: Root;
  const urls: string[] = [];
  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    urls.length = 0; toasts.length = 0;
    // 모든 요청은 "없음"으로 답한다. 화면이 근태 API 를 부르는지만 본다.
    vi.stubGlobal('fetch', vi.fn(async (url: string) => {
      urls.push(url);
      return new Response(JSON.stringify({ message: '없음' }), { status: 404, headers: { 'Content-Type': 'application/json' } });
    }));
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.unstubAllGlobals(); });

  const visible = PAGE_IDS.filter((p) => offModuleOf(p, MODULES) === null);

  it('근태 화면과 근태 API 를 부르는 시스템 화면은 메뉴·주소에서 막힌다', () => {
    for (const p of ['attendance', 'leaves', 'overtime', 'attendanceClosing', 'attendanceRecordPolicies', 'workSiteGeofences'] as PageId[]) {
      expect(visible).not.toContain(p);
    }
    expect(visible).toEqual(expect.arrayContaining(['home', 'people', 'org', 'payroll', 'payrollInputs', 'approvals', 'messages', 'codes']));
  });

  it('둘러보는 화면은 실제로 서버를 부른다(호출 기록이 비어서 통과하는 게 아님)', async () => {
    page = 'people';
    await act(async () => { root.render(<AppShell />); });
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    expect(urls.some((u) => u.startsWith('/api/employees'))).toBe(true);
  });

  it.each(visible)('%s 화면을 열어도 근태 API 를 부르지 않고 화면이 그려진다', async (p) => {
    page = p;
    await act(async () => { root.render(<AppShell />); });
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    expect(urls.filter((u) => ATTENDANCE_API.test(u))).toEqual([]);
    const main = host.querySelector('main');
    expect(main?.textContent?.trim()).not.toBe('');
    expect(main?.textContent).not.toContain('구독하지 않은 기능이에요');
    expect(toasts.filter((t) => t.includes('구독'))).toEqual([]);
  });
});
