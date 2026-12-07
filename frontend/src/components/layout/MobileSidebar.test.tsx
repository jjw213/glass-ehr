import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const go = vi.fn();
// 렌더마다 새 객체를 주면 메뉴 강조 측정이 끝없이 다시 돈다 — 값은 고정해 둔다
const STORE = { page: 'home', go, pendingCount: 3, unreadCount: 0, night: false, setNight: vi.fn() };
const DATA = { me: { name: '김가짜', dept: undefined, loginId: 'fake01', role: 'EMPLOYEE', permissions: [], modules: undefined } };
vi.mock('../../state/store', () => ({ useStore: () => STORE, useData: () => DATA }));
vi.mock('../../state/session', () => ({ useSession: () => ({ logout: vi.fn() }) }));
vi.mock('./EnterSwitcher', () => ({ EnterSwitcher: ({ className }: { className?: string }) => <span className={className}>가짜법인</span> }));

const { MobileSidebar } = await import('./MobileSidebar');

/** #260 휴대폰(≤640px)은 레일 대신 상단 띠의 메뉴 버튼으로 덮개 메뉴를 연다(레일·띠 전환은 CSS). */
describe('MobileSidebar 상단 띠', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('메뉴 버튼으로 덮개 메뉴를 열고, 법인·알림·아바타가 띠에 있다', () => {
    act(() => root.render(<MobileSidebar />));
    const bar = host.querySelector('.m-bar')!;
    expect(bar).not.toBeNull();
    expect(bar.querySelector('.m-bar__enter')?.textContent).toBe('가짜법인');
    expect(bar.querySelector('[aria-label="알림"]')?.textContent).toContain('3');
    expect(bar.querySelector('.m-bar__me .avatar')).not.toBeNull();

    const sheet = host.querySelector('.sheet')!;
    expect(sheet.classList.contains('open')).toBe(false);
    act(() => bar.querySelector<HTMLButtonElement>('[aria-label="메뉴 열기"]')!.click());
    expect(sheet.classList.contains('open')).toBe(true);
  });

  it('알림은 결재함으로 간다', () => {
    act(() => root.render(<MobileSidebar />));
    act(() => host.querySelector<HTMLButtonElement>('.m-bar [aria-label="알림"]')!.click());
    expect(go).toHaveBeenCalledWith('approvals');
  });
});
