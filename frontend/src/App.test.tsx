import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useSession } from './state/session';

const signOut = vi.fn<() => Promise<void>>();
const restoreSession = vi.fn<() => Promise<boolean>>();

vi.mock('./state/store', () => ({
  StoreProvider: ({ children }: { children: React.ReactNode }) => children,
  useStore: () => ({
    scene: 'default',
    night: false,
    data: {},
    enterSwitching: false,
    signOut,
    restoreSession,
    onSessionLost: () => () => undefined,
  }),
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
});
