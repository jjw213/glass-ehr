// 데스크톱 상단 메뉴·독이 서버 메뉴(#246)로 그려지는지
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MyMenu } from '../../api/menus';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const go = vi.fn();
const STORE = { page: 'home', go, pendingCount: 0, unreadCount: 0, toast: vi.fn(), dept: () => undefined, menu: null as MyMenu | null };
const DATA = { me: { name: '김가짜', dept: '', loginId: 'fake01', role: 'EMPLOYEE' as const, permissions: [] as string[], modules: undefined } };
vi.mock('../../state/store', () => ({ useStore: () => STORE, useData: () => DATA }));
vi.mock('../../state/session', () => ({ useSession: () => ({ logout: vi.fn() }) }));
vi.mock('./EnterSwitcher', () => ({ EnterSwitcher: () => <span>가짜법인</span> }));
vi.mock('../ui', async (orig) => ({ ...(await orig<typeof import('../ui')>()), Avatar: () => <span /> }));

const { DesktopNav } = await import('./DesktopNav');

describe('DesktopNav 서버 메뉴', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); STORE.menu = null; });

  const pills = () => [...host.querySelectorAll('.topbar__pills button')].map((b) => b.textContent?.trim());
  const dock = () => [...host.querySelectorAll('.dock__btn')].map((b) => b.getAttribute('aria-label'));

  it('서버 응답 전에는 nav.ts 기본값', () => {
    act(() => root.render(<DesktopNav />));
    expect(pills()).toEqual(['홈', '근태', '급여', '결재', '설정']);
    expect(dock()).toContain('인사관리');
  });

  it('서버 대메뉴 이름·순서로 독을 그리고, pill 은 대메뉴의 첫 보이는 화면이다', () => {
    STORE.menu = {
      groups: [
        { groupId: 1, name: '홈', iconKey: 'home', items: [{ screenId: 'home', label: '홈', shortLabel: '홈' }] },
        { groupId: 3, name: '근무', iconKey: 'attendance', items: [
          { screenId: 'leaves', label: '휴가 신청', shortLabel: '휴가' },
          { screenId: 'attendance', label: '오늘 근무', shortLabel: '근태' },
        ] },
        { groupId: 9, name: '자주 쓰는 화면', iconKey: null, items: [{ screenId: 'org', label: '조직 보기', shortLabel: '조직' }] },
        { groupId: 8, name: '설정', iconKey: 'settings', items: [{ screenId: 'settings', label: '설정', shortLabel: '설정' }] },
      ],
    };
    act(() => root.render(<DesktopNav />));
    expect(dock()).toEqual(['홈', '근무', '자주 쓰는 화면', '설정']);
    expect(pills()).toEqual(['홈', '휴가', '설정']);
    act(() => host.querySelector<HTMLButtonElement>('[aria-label="자주 쓰는 화면"]')!.click());
    expect(go).toHaveBeenCalledWith('org');
  });
});
