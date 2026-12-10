import { act, useEffect } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, ApiError } from '../api';
import { call, setExpectedEnter, SUPPORT_ENDED } from '../api/http';
import { DEMO_TENANT_CODE, mockApi } from '../api/mock';
import { shouldRestoreServerSession, StoreProvider, useStore } from './store';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe('StoreProvider 법인 전환', () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    host = document.createElement('div');
    root = createRoot(host);
  });

  afterEach(() => {
    act(() => root.unmount());
    setExpectedEnter(null);
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
  });

  function Probe({ onLost }: { onLost: () => void }) {
    const { data, enterSwitching, login, restoreSession, switchEnter, refreshSession, onSessionLost } = useStore();
    useEffect(() => onSessionLost(onLost), [onLost, onSessionLost]);
    return (
      <>
        <p>{data?.me.enterCd ?? 'blocked'}|{enterSwitching ? 'switching' : 'idle'}</p>
        <output>{data?.me.loginId ?? 'none'}</output>
        <button onClick={() => void login('C001', 'hr', '1234')}>login</button>
        <button onClick={() => void switchEnter('C002')}>switch</button>
        <button onClick={() => void refreshSession()}>refresh session</button>
        <button onClick={() => void restoreSession()}>restore session</button>
      </>
    );
  }

  it('데모 모드 첫 방문에서는 샘플 데이터를 세션으로 자동 복원하지 않는다', () => {
    expect(shouldRestoreServerSession('mock')).toBe(false);
    expect(shouldRestoreServerSession('http')).toBe(true);
  });

  it('서버 전환 뒤 재조회가 실패하면 이전 법인 화면을 막고 세션을 종료한다', async () => {
    await mockApi.enterTenantCode(DEMO_TENANT_CODE);
    await mockApi.login('C001', 'hr', '1234');
    const initial = await mockApi.bootstrap();
    let rejectBootstrap: (reason: Error) => void = () => {};

    vi.spyOn(api, 'login').mockResolvedValue();
    vi.spyOn(api, 'bootstrap')
      .mockResolvedValueOnce(initial)
      .mockImplementationOnce(() => new Promise((_, reject) => { rejectBootstrap = reject; }));
    vi.spyOn(api, 'switchEnter').mockResolvedValue();
    const logout = vi.spyOn(api, 'logout').mockResolvedValue();
    const onLost = vi.fn();

    await act(async () => { root.render(<StoreProvider><Probe onLost={onLost} /></StoreProvider>); });
    await act(async () => { host.querySelectorAll('button')[0].click(); });
    expect(host.querySelector('p')?.textContent).toBe('C001|idle');

    await act(async () => { host.querySelectorAll('button')[1].click(); });
    expect(host.querySelector('p')?.textContent).toBe('blocked|switching');

    await act(async () => { rejectBootstrap(new Error('bootstrap 실패')); });
    expect(host.querySelector('p')?.textContent).toBe('blocked|idle');
    expect(logout).toHaveBeenCalledOnce();
    expect(onLost).toHaveBeenCalledOnce();
  });

  it('다른 탭의 법인 전환 알림을 받으면 이전 화면을 막고 새 법인 데이터를 다시 받는다', async () => {
    let receive: (() => void) | null = null;
    class FakeBroadcastChannel {
      onmessage: ((event: MessageEvent) => void) | null = null;
      constructor(name: string) {
        expect(name).toBe('glass-ehr-session-change');
        receive = () => this.onmessage?.(new MessageEvent('message', { data: { source: 'other-tab' } }));
      }
      postMessage() {}
      close() {}
    }
    vi.stubGlobal('BroadcastChannel', FakeBroadcastChannel);
    await mockApi.enterTenantCode(DEMO_TENANT_CODE);
    await mockApi.login('C001', 'hr', '1234');
    const initial = await mockApi.bootstrap();
    await mockApi.switchEnter('C002');
    const switched = await mockApi.bootstrap();
    let resolveBootstrap: (boot: typeof switched) => void = () => {};
    vi.spyOn(api, 'login').mockResolvedValue();
    vi.spyOn(api, 'bootstrap')
      .mockResolvedValueOnce(initial)
      .mockImplementationOnce(() => new Promise((resolve) => { resolveBootstrap = resolve; }));

    await act(async () => { root.render(<StoreProvider><Probe onLost={vi.fn()} /></StoreProvider>); });
    await act(async () => { host.querySelectorAll('button')[0].click(); });
    expect(host.querySelector('p')?.textContent).toBe('C001|idle');

    await act(async () => { receive?.(); });
    expect(host.querySelector('p')?.textContent).toBe('blocked|switching');
    await act(async () => { resolveBootstrap(switched); });
    expect(host.querySelector('p')?.textContent).toBe('C002|idle');
  });

  it('지원 전환 후 페이지를 이동하지 않고 바뀐 세션의 데이터를 다시 받는다', async () => {
    const posted: unknown[] = [];
    class FakeBroadcastChannel {
      onmessage: ((event: MessageEvent) => void) | null = null;
      constructor(name: string) { expect(name).toBe('glass-ehr-session-change'); }
      postMessage(message: unknown) { posted.push(message); }
      close() {}
    }
    vi.stubGlobal('BroadcastChannel', FakeBroadcastChannel);
    await mockApi.enterTenantCode(DEMO_TENANT_CODE);
    await mockApi.login('C001', 'hr', '1234');
    const initial = await mockApi.bootstrap();
    const switched = {
      ...initial,
      me: {
        ...initial.me,
        loginId: 'support-subject',
        support: {
          actorLoginId: 'hr', actorName: '가짜관리자', subjectLoginId: 'support-subject', subjectName: '가짜대상자',
          expiresAt: '2099-03-02T10:00:00+09:00', remainingSeconds: 600,
        },
      },
    };
    let resolveBootstrap: (boot: typeof switched) => void = () => {};
    vi.spyOn(api, 'login').mockResolvedValue();
    vi.spyOn(api, 'bootstrap')
      .mockResolvedValueOnce(initial)
      .mockImplementationOnce(() => new Promise((resolve) => { resolveBootstrap = resolve; }));

    await act(async () => { root.render(<StoreProvider><Probe onLost={vi.fn()} /></StoreProvider>); });
    await act(async () => { host.querySelectorAll('button')[0].click(); });
    await act(async () => { host.querySelectorAll('button')[2].click(); });
    expect(host.querySelector('p')?.textContent).toBe('blocked|switching');
    expect(posted).toHaveLength(1);

    await act(async () => { resolveBootstrap(switched); });
    expect(host.querySelector('p')?.textContent).toBe('C001|idle');
    expect(host.querySelector('output')?.textContent).toBe('support-subject');
    expect(api.bootstrap).toHaveBeenCalledTimes(2);
  });

  it('서버가 지원 전환을 끝내면 다른 탭에 알리고 관리자 세션 데이터를 다시 받는다', async () => {
    const posted: unknown[] = [];
    class FakeBroadcastChannel {
      onmessage: ((event: MessageEvent) => void) | null = null;
      constructor(name: string) { expect(name).toBe('glass-ehr-session-change'); }
      postMessage(message: unknown) { posted.push(message); }
      close() {}
    }
    vi.stubGlobal('BroadcastChannel', FakeBroadcastChannel);
    // 결재 대기(#79)는 로그인 뒤 GET /api/approvals/inbox 를 부르므로 빈 목록을 주고, 지원 종료 응답은 punch 에만 준다.
    vi.stubGlobal('fetch', vi.fn(async (url: string) => (url === '/api/attendance/punch'
      ? new Response(JSON.stringify({ error: '지원 전환이 종료됐어요', code: SUPPORT_ENDED }),
        { status: 409, headers: { 'Content-Type': 'application/json' } })
      : new Response('[]', { status: 200, headers: { 'Content-Type': 'application/json' } }))));
    await mockApi.enterTenantCode(DEMO_TENANT_CODE);
    await mockApi.login('C001', 'hr', '1234');
    const initial = await mockApi.bootstrap();
    const administrator = { ...initial, me: { ...initial.me, loginId: 'hr' } };
    vi.spyOn(api, 'login').mockResolvedValue();
    vi.spyOn(api, 'bootstrap').mockResolvedValueOnce(initial).mockResolvedValueOnce(administrator);

    await act(async () => { root.render(<StoreProvider><Probe onLost={vi.fn()} /></StoreProvider>); });
    await act(async () => { host.querySelectorAll('button')[0].click(); });

    await act(async () => {
      await expect(call('POST', '/attendance/punch', {})).rejects.toMatchObject({ status: 409, code: SUPPORT_ENDED });
    });

    expect(posted).toHaveLength(1);
    expect(api.bootstrap).toHaveBeenCalledTimes(2);
    expect(host.querySelector('output')?.textContent).toBe('hr');
    expect(host.querySelector('p')?.textContent).toBe('C001|idle');
  });

  it('세션 복원 중 지원 전환 종료 응답을 받으면 관리자 세션 재조회까지 기다린다', async () => {
    await mockApi.enterTenantCode(DEMO_TENANT_CODE);
    await mockApi.login('C001', 'hr', '1234');
    const administrator = await mockApi.bootstrap();
    const supportEnded = new ApiError(409, '지원 전환이 종료됐어요', SUPPORT_ENDED);
    vi.spyOn(api, 'bootstrap').mockRejectedValueOnce(supportEnded).mockResolvedValueOnce(administrator);

    await act(async () => { root.render(<StoreProvider><Probe onLost={vi.fn()} /></StoreProvider>); });
    await act(async () => { host.querySelectorAll('button')[3].click(); });

    expect(api.bootstrap).toHaveBeenCalledTimes(2);
    expect(host.querySelector('output')?.textContent).toBe('hr');
    expect(host.querySelector('p')?.textContent).toBe('C001|idle');
  });
});
