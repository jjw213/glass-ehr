import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { PageId } from '../../state/store';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #154 고객사가 끈 대메뉴의 화면에 주소로 들어오면 그 화면 대신 안내 화면을 보여 준다. */
let page: PageId = 'attendance';
let modules: string[] | undefined;
vi.mock('../../state/store', () => ({
  useStore: () => ({ page, data: { me: { enterCd: 'C001', modules } } }),
}));
vi.mock('../../hooks/useMediaQuery', () => ({ useIsMobile: () => false }));
vi.mock('./DesktopNav', () => ({ DesktopNav: () => null }));
vi.mock('./MobileSidebar', () => ({ MobileSidebar: () => null }));
vi.mock('../ui', async (orig) => ({ ...(await orig<typeof import('../ui')>()), Toasts: () => null }));
vi.mock('../../pages/AttendancePage', () => ({ AttendancePage: () => <p>근태 화면</p> }));
vi.mock('../../pages/PeoplePage', () => ({ PeoplePage: () => <p>사원 화면</p> }));

const { AppShell } = await import('./AppShell');

describe('AppShell 모듈 구독', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('근태 모듈을 끈 고객사가 근태 화면 주소로 들어오면 안내 화면', () => {
    page = 'attendance';
    modules = ['home', 'hr', 'payroll', 'approval', 'messages', 'system', 'settings'];
    act(() => root.render(<AppShell />));
    expect(host.textContent).toContain('구독하지 않은 기능이에요');
    expect(host.textContent).not.toContain('근태 화면');
  });

  it('켠 모듈과 목록이 없을 때(데모)는 화면을 그대로 보여 준다', () => {
    page = 'people';
    act(() => root.render(<AppShell />));
    expect(host.textContent).toContain('사원 화면');
    page = 'attendance';
    modules = undefined;
    act(() => root.render(<AppShell key="2" />));
    expect(host.textContent).toContain('근태 화면');
  });
});
