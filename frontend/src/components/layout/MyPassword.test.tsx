// 사용자 메뉴의 비밀번호 변경(#255): 메뉴 → 입력 검증 → 성공 안내, 막힌 세션은 메뉴 숨김
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { MyPasswordRule } from '../../api/myPassword';
import { ApiError } from '../../api/types';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const STORE = { page: 'home', go: vi.fn(), pendingCount: 0, unreadCount: 0, toast: vi.fn(), dept: () => undefined, menu: null };
const DATA = { me: { name: '김가짜', dept: '', loginId: 'fake01', role: 'EMPLOYEE' as const, permissions: [] as string[], modules: undefined } };
vi.mock('../../state/store', () => ({ useStore: () => STORE, useData: () => DATA }));
vi.mock('../../state/session', () => ({ useSession: () => ({ logout: vi.fn() }) }));
vi.mock('./EnterSwitcher', () => ({ EnterSwitcher: () => <span>가짜법인</span> }));
vi.mock('../ui', async (orig) => ({ ...(await orig<typeof import('../ui')>()), Avatar: () => <span /> }));

const RULE: MyPasswordRule = { available: true, minLength: 10, maxBytes: 72, text: '비밀번호는 10자 이상, 72바이트 이하' };
const api = { rule: vi.fn<() => Promise<MyPasswordRule>>(), change: vi.fn<(c: string, n: string) => Promise<void>>() };
vi.mock('../../api/myPassword', async (orig) => ({
  ...(await orig<typeof import('../../api/myPassword')>()),
  httpMyPasswordApi: { rule: () => api.rule(), change: (c: string, n: string) => api.change(c, n) },
}));

const { DesktopNav } = await import('./DesktopNav');
const { checkNewPassword } = await import('../../api/myPassword');

describe('내 비밀번호 변경', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    api.rule.mockResolvedValue(RULE);
    api.change.mockResolvedValue(undefined);
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.clearAllMocks(); });

  const render = async () => { await act(async () => { root.render(<DesktopNav />); }); };
  const openProfile = () => act(() => host.querySelector<HTMLButtonElement>('[aria-label="내 계정"]')!.click());
  const menuItem = () => [...host.querySelectorAll<HTMLButtonElement>('.profile__menu button')].find((b) => b.textContent?.includes('비밀번호 변경'));
  const type = (label: string, value: string) => act(() => {
    const el = host.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)!;
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true }));
  });
  const submit = async () => { await act(async () => { host.querySelector<HTMLButtonElement>('button[type="submit"]')!.click(); }); };
  const alertText = () => host.querySelector('[role="alert"]')?.textContent;

  it('메뉴에서 열고, 입력을 검증한 뒤, 성공하면 다른 기기 로그아웃을 안내한다', async () => {
    await render();
    openProfile();
    act(() => menuItem()!.click());
    expect(host.querySelector('[role="dialog"]')?.getAttribute('aria-label')).toBe('비밀번호 변경');
    expect(host.textContent).toContain('10자 이상');

    type('현재 비밀번호', 'old-pass-1234');
    type('새 비밀번호', 'short-9ch');
    type('새 비밀번호 확인', 'short-9ch');
    await submit();
    expect(alertText()).toBe('새 비밀번호는 10자 이상이어야 해요');

    type('새 비밀번호', 'new-pass-5678');
    type('새 비밀번호 확인', 'new-pass-0000');
    await submit();
    expect(alertText()).toBe('새 비밀번호 확인이 맞지 않아요');
    expect(api.change).not.toHaveBeenCalled();

    type('새 비밀번호 확인', 'new-pass-5678');
    await submit();
    expect(api.change).toHaveBeenCalledWith('old-pass-1234', 'new-pass-5678');
    expect(host.querySelector('[role="status"]')?.textContent).toContain('다른 기기에서는 로그아웃됐어요');
  });

  it('서버가 거절하면 그 문구를 보여 준다(현재 비밀번호 틀림 등)', async () => {
    api.change.mockRejectedValue(new ApiError(400, '현재 비밀번호가 맞지 않아요'));
    await render();
    openProfile();
    act(() => menuItem()!.click());
    type('현재 비밀번호', 'wrong-pass-1');
    type('새 비밀번호', 'new-pass-5678');
    type('새 비밀번호 확인', 'new-pass-5678');
    await submit();
    expect(alertText()).toBe('현재 비밀번호가 맞지 않아요');
    expect(host.querySelector('[role="status"]')).toBeNull();
  });

  it('바꿀 수 없는 세션(SSO 일반 사용자)이나 지원 전환(403)이면 메뉴를 숨긴다', async () => {
    api.rule.mockResolvedValue({ ...RULE, available: false });
    await render();
    openProfile();
    expect(menuItem()).toBeUndefined();
    act(() => root.unmount());
    root = createRoot(host);
    api.rule.mockRejectedValue(new ApiError(403, '지원 전환 중에는 할 수 없어요', 'SUPPORT_BLOCKED'));
    await render();
    openProfile();
    expect(menuItem()).toBeUndefined();
  });

  it('72바이트를 넘는 새 비밀번호(한글 섞음)는 화면에서 먼저 거른다', () => {
    const rule = { ...RULE, minLength: 8 };
    const long = '가'.repeat(24) + 'a'; // 24*3+1 = 73바이트
    expect(checkNewPassword(rule, 'old-pass-1', long, long)).toBe('새 비밀번호가 너무 길어요');
    const ok = '가'.repeat(24); // 72바이트
    expect(checkNewPassword(rule, 'old-pass-1', ok, ok)).toBeNull();
  });
});
