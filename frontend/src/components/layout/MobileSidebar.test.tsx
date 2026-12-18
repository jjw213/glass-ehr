import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MyMenu } from '../../api/menus';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const go = vi.fn();
// 렌더마다 새 객체를 주면 메뉴 강조 측정이 끝없이 다시 돈다 — 값은 고정해 둔다
const STORE = { page: 'home', go, pendingCount: 3, unreadCount: 0, night: false, setNight: vi.fn(), menu: null as MyMenu | null };
const DATA = { me: { name: '김가짜', dept: undefined, loginId: 'fake01', role: 'EMPLOYEE' as const, permissions: [], modules: undefined } };
vi.mock('../../state/store', () => ({ useStore: () => STORE, useData: () => DATA }));
vi.mock('../../state/session', () => ({ useSession: () => ({ logout: vi.fn() }) }));
vi.mock('./EnterSwitcher', () => ({ EnterSwitcher: ({ className }: { className?: string }) => <span className={className}>가짜법인</span> }));

const { MobileSidebar } = await import('./MobileSidebar');
const { navGroupsFor } = await import('../../nav');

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

  it('서버 메뉴(#246)의 대메뉴·순서·이름으로 그리고, 숨긴(서버가 뺀) 화면은 없다', () => {
    STORE.menu = {
      groups: [
        { groupId: 1, name: '홈', iconKey: 'home', items: [{ screenId: 'home', label: '홈', shortLabel: '홈' }] },
        { groupId: 9, name: '자주 쓰는 화면', iconKey: null, items: [
          { screenId: 'leaves', label: '휴가', shortLabel: '휴가' },
          { screenId: 'org', label: '조직 보기', shortLabel: '조직' },
          // 권한 없는 화면은 서버가 줘도 navFor 규칙으로 뺀다
          { screenId: 'appointments', label: '인사발령', shortLabel: '발령' },
        ] },
        { groupId: 8, name: '설정', iconKey: 'settings', items: [{ screenId: 'settings', label: '설정', shortLabel: '설정' }] },
      ],
    };
    try {
      act(() => root.render(<MobileSidebar />));
      act(() => host.querySelector<HTMLButtonElement>('[aria-label="메뉴 열기"]')!.click());
      const sheet = host.querySelector('.sheet')!;
      expect(sheet.textContent).toContain('자주 쓰는 화면');
      act(() => [...sheet.querySelectorAll<HTMLButtonElement>('button')].find((b) => b.textContent?.includes('자주 쓰는 화면'))!.click());
      expect(sheet.textContent).toContain('조직 보기');
      expect(sheet.textContent).not.toContain('인사발령');
      expect(sheet.textContent).not.toContain('인사관리');
      expect(sheet.textContent!.indexOf('휴가')).toBeLessThan(sheet.textContent!.indexOf('조직 보기'));
    } finally {
      STORE.menu = null;
    }
  });
});

/**
 * #334 선택 강조 타원. jsdom 은 배치를 계산하지 않으므로 offsetTop 을 흉내 낸다:
 * 목록 안 항목을 위에서부터 40px 씩 쌓고, 접힌 대메뉴(.s-sub 에 open 없음)의 중메뉴는 높이 0 으로 본다.
 * `shift` 는 펼침 애니메이션 도중·끝의 배치 변화를 흉내 낸다.
 */
describe('MobileSidebar 선택 강조 타원', () => {
  const ROW = 40;
  let shift = 0;
  let host: HTMLDivElement;
  let root: Root;
  const origTop = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'offsetTop')!;
  const origHeight = Object.getOwnPropertyDescriptor(HTMLElement.prototype, 'offsetHeight')!;
  const multi = navGroupsFor(DATA.me.role, DATA.me.permissions, DATA.me.modules).filter((g) => g.items.length > 1);
  const first = multi[0];
  const last = multi[multi.length - 1];
  const origPage = STORE.page;

  beforeEach(() => {
    shift = 0;
    Object.defineProperty(HTMLElement.prototype, 'offsetTop', {
      configurable: true,
      get(this: HTMLElement) {
        const list = this.closest('.sheet__list');
        if (!list || !this.dataset.key) return 0;
        let top = shift;
        for (const el of list.querySelectorAll<HTMLElement>('[data-key]')) {
          if (el === this) return top;
          const sub = el.closest('.s-sub');
          if (!sub || sub.classList.contains('open')) top += ROW;
        }
        return top;
      },
    });
    Object.defineProperty(HTMLElement.prototype, 'offsetHeight', { configurable: true, get: () => ROW });
    // 마지막 대메뉴의 둘째 중메뉴를 지금 화면으로 둔다 (그 대메뉴만 펼쳐져 열린다)
    STORE.page = last.items[1].id;
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
  });
  afterEach(() => {
    act(() => root.unmount()); host.remove();
    Object.defineProperty(HTMLElement.prototype, 'offsetTop', origTop);
    Object.defineProperty(HTMLElement.prototype, 'offsetHeight', origHeight);
    STORE.page = origPage;
  });

  const pill = () => host.querySelector<HTMLElement>('.s-hl')!;
  const pillTop = () => Number(/translateY\((-?[\d.]+)px\)/.exec(pill().style.transform)![1]);
  const item = (key: string) => host.querySelector<HTMLElement>(`.sheet__list [data-key="${key}"]`)!;
  const pointer = (el: Element, type: string, pointerType: string) => {
    const ev = new MouseEvent(type, { bubbles: true });
    Object.defineProperty(ev, 'pointerType', { value: pointerType });
    el.dispatchEvent(ev);
  };
  const openSheet = () => act(() => host.querySelector<HTMLButtonElement>('[aria-label="메뉴 열기"]')!.click());

  it('터치로 다른 메뉴를 누르면 강조는 손가락이 닿은 곳으로 튀지 않고 선택한 메뉴에만 있다', () => {
    act(() => root.render(<MobileSidebar />));
    openSheet();
    const active = item(STORE.page);
    expect(pillTop()).toBe(active.offsetTop);

    const other = item(last.items[0].id);
    act(() => { pointer(other, 'pointerover', 'touch'); pointer(other, 'pointerdown', 'touch'); });
    expect(pillTop()).toBe(active.offsetTop);

    act(() => other.click());
    expect(go).toHaveBeenCalledWith(last.items[0].id);
    // 화면이 바뀌면(page) 그 메뉴로만 움직인다
    STORE.page = last.items[0].id;
    act(() => root.render(<MobileSidebar />));
    expect(pillTop()).toBe(item(last.items[0].id).offsetTop);
  });

  it('데스크톱 마우스 hover 강조는 그대로다', () => {
    act(() => root.render(<MobileSidebar />));
    openSheet();
    const other = item(last.items[0].id);
    act(() => pointer(other, 'pointerover', 'mouse'));
    expect(pillTop()).toBe(other.offsetTop);
  });

  it('위 대메뉴를 펼친 뒤와 펼침 애니메이션이 끝난 뒤 강조 위치가 선택 항목과 같다', () => {
    expect(first.module.id).not.toBe(last.module.id);
    act(() => root.render(<MobileSidebar />));
    openSheet();
    const before = pillTop();
    expect(before).toBe(item(STORE.page).offsetTop);

    act(() => item(`mod:${first.module.id}`).click());
    expect(item(`mod:${first.module.id}`).getAttribute('aria-expanded')).toBe('true');
    expect(pillTop()).toBe(item(STORE.page).offsetTop);
    expect(pillTop()).toBe(before + first.items.length * ROW);

    // 애니메이션 도중 잰 값과 끝난 뒤 배치가 다르면, transitionend 에서 다시 잰다(고정 타이머 아님)
    shift = 17;
    act(() => { host.querySelector('.s-sub.open')!.dispatchEvent(new Event('transitionend', { bubbles: true })); });
    expect(pillTop()).toBe(item(STORE.page).offsetTop);
  });
});
