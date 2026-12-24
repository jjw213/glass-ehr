import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useSession } from './state/session';
import type { MyPasswordRule } from './api/myPassword';

const signOut = vi.fn<() => Promise<void>>();
const restoreSession = vi.fn<() => Promise<boolean>>();
const refreshSession = vi.fn<() => Promise<boolean>>();
const toast = vi.fn();
const DATA: { me: { loginId: string; passwordMustChange?: boolean } } = { me: { loginId: 'fake01' } };

vi.mock('./state/store', () => ({
  StoreProvider: ({ children }: { children: React.ReactNode }) => children,
  useStore: () => ({
    scene: 'default',
    night: false,
    theme: { accent: '#ff7a2f', glass: 'normal', fontSize: 'normal' },
    themePreview: null,
    photo: null,
    data: DATA,
    enterSwitching: false,
    signOut,
    restoreSession,
    refreshSession,
    toast,
    onSessionLost: () => () => undefined,
  }),
}));

const RULE: MyPasswordRule = { available: true, minLength: 10, maxBytes: 72, text: '비밀번호는 10자 이상, 72바이트 이하' };
const change = vi.fn<(c: string, n: string) => Promise<void>>();
vi.mock('./api/myPassword', async (orig) => ({
  ...(await orig<typeof import('./api/myPassword')>()),
  httpMyPasswordApi: { rule: async () => RULE, change: (c: string, n: string) => change(c, n) },
}));

vi.mock('./components/Scene', () => ({ Scene: () => null }));
vi.mock('./components/auth/LoginScreen', () => ({
  LoginScreen: ({ onLogin }: { onLogin: () => void }) => <button onClick={onLogin}>login</button>,
}));
vi.mock('./components/layout/AppShell', () => ({
  AppShell: () => {
    const { logout } = useSession();
    return <button onClick={() => logout()}>logout</button>;
  },
}));

import App from './App';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe('App 로그아웃', () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    host = document.createElement('div');
    root = createRoot(host);
    signOut.mockReset();
    restoreSession.mockReset();
    restoreSession.mockResolvedValue(true);
    DATA.me = { loginId: 'fake01' };
  });

  afterEach(() => {
    act(() => root.unmount());
  });

  it('로그아웃 요청이 끝난 뒤 로그인 화면을 마운트한다', async () => {
    let finishSignOut: () => void = () => undefined;
    signOut.mockImplementation(() => new Promise((resolve) => { finishSignOut = resolve; }));

    await act(async () => { root.render(<App />); });
    expect(host.textContent).toBe('logout');

    await act(async () => { host.querySelector('button')?.click(); });
    expect(signOut).toHaveBeenCalledOnce();
    expect(host.textContent).toBe('logout');

    await act(async () => { finishSignOut(); });
    expect(host.textContent).toBe('login');
  });

  it('기존 서버 세션을 복원해 로그인 화면 없이 앱을 연다', async () => {
    await act(async () => { root.render(<App />); });

    expect(restoreSession).toHaveBeenCalledOnce();
    expect(host.textContent).toBe('logout');
  });

  describe('첫 로그인 비밀번호 변경 강제(#256)', () => {
    const type = (label: string, value: string) => act(() => {
      const el = host.querySelector<HTMLInputElement>(`[aria-label="${label}"]`)!;
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
      el.dispatchEvent(new Event('input', { bubbles: true }));
    });

    it('변경 화면만 보이고 메뉴(앱 화면)로 갈 수 없다 — 주소를 바꿔도 같다', async () => {
      DATA.me = { loginId: 'fake01', passwordMustChange: true };
      await act(async () => { root.render(<App />); });
      expect(host.querySelector('[aria-label="첫 로그인 비밀번호 변경"]')).not.toBeNull();
      expect(host.textContent).toContain('비밀번호를 바꿔 주세요');
      expect(host.textContent).not.toContain('logout');

      await act(async () => { window.location.hash = 'people'; window.dispatchEvent(new HashChangeEvent('hashchange')); });
      expect(host.querySelector('[aria-label="첫 로그인 비밀번호 변경"]')).not.toBeNull();
      expect(host.textContent).not.toContain('logout');
      expect(host.querySelector('nav')).toBeNull();
    });

    it('바꾸면 화면 데이터를 다시 받는다(평소 화면으로)', async () => {
      DATA.me = { loginId: 'fake01', passwordMustChange: true };
      change.mockResolvedValue(undefined);
      refreshSession.mockResolvedValue(true);
      await act(async () => { root.render(<App />); });
      await type('현재 비밀번호', 'Temp-Pass-2345');
      await type('새 비밀번호', 'NewPass-9876x');
      await type('새 비밀번호 확인', 'NewPass-9876x');
      await act(async () => { host.querySelector<HTMLFormElement>('form')!.requestSubmit(); });
      expect(change).toHaveBeenCalledWith('Temp-Pass-2345', 'NewPass-9876x');
      expect(refreshSession).toHaveBeenCalledOnce();
      expect(toast).toHaveBeenCalledWith('비밀번호를 바꿨어요');
    });

    it('로그아웃할 수 있다', async () => {
      DATA.me = { loginId: 'fake01', passwordMustChange: true };
      signOut.mockResolvedValue(undefined);
      await act(async () => { root.render(<App />); });
      const btn = [...host.querySelectorAll('button')].find((b) => b.textContent === '로그아웃')!;
      await act(async () => { btn.click(); });
      expect(signOut).toHaveBeenCalledOnce();
      expect(host.textContent).toBe('login');
    });
  });
});
