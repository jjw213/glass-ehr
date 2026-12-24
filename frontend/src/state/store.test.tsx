import { act, useEffect } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { api, ApiError } from '../api';
import { call, setExpectedEnter, SUPPORT_ENDED } from '../api/http';
import { DEMO_TENANT_CODE, mockApi } from '../api/mock';
import { DEFAULT_THEME, displayApi, type DisplayPref } from '../api/display';

const T = { theme: DEFAULT_THEME, companyTheme: DEFAULT_THEME };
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

describe('StoreProvider 화면 설정(#390)', () => {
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
  });

  function Probe() {
    const { data, login, signOut, scene, night, displayLocked, setDisplay, setNight, toasts, theme, themePreview, setThemePreview, saveTheme } = useStore();
    const blue = { accent: '#3b82f6', glass: 'strong', fontSize: 'large' } as const;
    return (
      <>
        <p>{data ? 'in' : 'out'}|{scene}|{night ? 'night' : 'day'}|{displayLocked ? 'locked' : 'free'}</p>
        <i>{(themePreview ?? theme).accent}|{theme.accent}</i>
        <output>{toasts.map((t) => t.text).join(',')}</output>
        <button onClick={() => void login('C001', 'hr', '1234')}>login</button>
        <button onClick={() => setDisplay({ scene: 'dawn', night: false })}>dawn</button>
        <button onClick={() => setNight(true)}>night</button>
        <button onClick={() => void signOut()}>logout</button>
        <button onClick={() => setNight(false)}>day</button>
        <button onClick={() => setThemePreview(blue)}>preview</button>
        <button onClick={() => void saveTheme(blue)}>saveTheme</button>
      </>
    );
  }

  async function signIn(display: DisplayPref) {
    await mockApi.enterTenantCode(DEMO_TENANT_CODE);
    await mockApi.login('C001', 'hr', '1234');
    const boot = { ...(await mockApi.bootstrap()), display };
    vi.spyOn(api, 'login').mockResolvedValue();
    vi.spyOn(api, 'bootstrap').mockResolvedValue(boot);
    await act(async () => { root.render(<StoreProvider><Probe /></StoreProvider>); });
    expect(host.querySelector('p')?.textContent).toBe('out|sunset|day|free');
    await act(async () => { host.querySelectorAll('button')[0].click(); });
  }

  it('로그인 초기 데이터의 저장된 장면·야간 모드를 화면 데이터와 함께 적용한다', async () => {
    await signIn({ scene: 'dawn', night: true, locked: false, editable: true, ...T });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|night|free');
  });

  it('바꾸면 서버에 저장하고, 연달아 바꿔도 앞 값을 덮어쓰지 않는다', async () => {
    const save = vi.spyOn(displayApi, 'save').mockImplementation(async (p) => ({ ...p, locked: false, editable: true, ...T }));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, ...T });
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    await act(async () => { host.querySelectorAll('button')[2].click(); });
    expect(save).toHaveBeenNthCalledWith(1, { scene: 'dawn', night: false });
    expect(save).toHaveBeenNthCalledWith(2, { scene: 'dawn', night: true });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|night|free');
  });

  it('앞 저장이 끝나기 전에 또 바꾸면 앞 요청이 끝난 뒤에 보내 마지막 선택이 서버에 남는다', async () => {
    const pending: Array<() => void> = [];
    let stored: { scene: string; night: boolean } | null = null;
    const save = vi.spyOn(displayApi, 'save').mockImplementation((p) => new Promise((resolve) => {
      pending.push(() => { stored = p; resolve({ ...p, locked: false, editable: true, ...T }); });
    }));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, ...T });
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    await act(async () => { host.querySelectorAll('button')[2].click(); });
    // 첫 요청이 끝나기 전에는 두 번째 요청을 보내지 않는다.
    expect(save).toHaveBeenCalledTimes(1);
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|night|free');
    await act(async () => { pending[0](); });
    expect(save).toHaveBeenCalledTimes(2);
    expect(save).toHaveBeenNthCalledWith(2, { scene: 'dawn', night: true });
    await act(async () => { pending[1](); });
    expect(stored).toEqual({ scene: 'dawn', night: true });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|night|free');
  });

  it('저장에 실패하면 이전 값으로 되돌리고 알린다', async () => {
    vi.spyOn(displayApi, 'save').mockRejectedValue(new ApiError(409, '회사에서 정한 디자인을 쓰고 있어요'));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, ...T });
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    expect(host.querySelector('p')?.textContent).toBe('in|sunset|day|free');
    expect(host.querySelector('output')?.textContent).toContain('회사에서 정한 디자인을 쓰고 있어요');
  });

  it('앞 저장이 끝나기 전에 연달아 바꾼 두 요청이 모두 실패하면 마지막으로 서버에서 확인한 값으로 되돌린다', async () => {
    const pending: Array<() => void> = [];
    const save = vi.spyOn(displayApi, 'save').mockImplementation(() => new Promise((_, reject) => {
      pending.push(() => reject(new ApiError(500, '저장 실패')));
    }));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, ...T });
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    await act(async () => { host.querySelectorAll('button')[2].click(); });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|night|free');
    await act(async () => { pending[0](); });
    expect(save).toHaveBeenCalledTimes(2);
    await act(async () => { pending[1](); });
    expect(host.querySelector('p')?.textContent).toBe('in|sunset|day|free');
  });

  it('앞 저장이 성공하고 뒤 저장이 실패하면 성공한 값으로 되돌린다', async () => {
    const pending: Array<(ok: boolean) => void> = [];
    vi.spyOn(displayApi, 'save').mockImplementation((p) => new Promise((resolve, reject) => {
      pending.push((ok) => (ok ? resolve({ ...p, locked: false, editable: true, ...T }) : reject(new ApiError(500, '저장 실패'))));
    }));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, ...T });
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    await act(async () => { host.querySelectorAll('button')[2].click(); });
    await act(async () => { pending[0](true); });
    await act(async () => { pending[1](false); });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|day|free');
  });

  it('같은 값으로 돌아오는 동안 앞 요청만 실패해도 마지막 선택을 되돌리지 않는다', async () => {
    const pending: Array<(ok: boolean) => void> = [];
    let stored: { scene: string; night: boolean } | null = null;
    vi.spyOn(displayApi, 'save').mockImplementation((p) => new Promise((resolve, reject) => {
      pending.push((ok) => {
        if (!ok) { reject(new ApiError(500, '저장 실패')); return; }
        stored = p;
        resolve({ ...p, locked: false, editable: true, ...T });
      });
    }));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, ...T });
    // 새벽 → 야간 켜기 → 야간 끄기(첫 요청과 같은 값으로 돌아옴)
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    await act(async () => { host.querySelectorAll('button')[2].click(); });
    await act(async () => { host.querySelectorAll('button')[4].click(); });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|day|free');
    await act(async () => { pending[0](false); });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|day|free');
    await act(async () => { pending[1](true); });
    await act(async () => { pending[2](true); });
    expect(stored).toEqual({ scene: 'dawn', night: false });
    expect(host.querySelector('p')?.textContent).toBe('in|dawn|day|free');
  });

  it('로그아웃하면 앞 세션에서 대기 중인 저장을 보내지 않고 이전 응답도 적용하지 않는다', async () => {
    const pending: Array<() => void> = [];
    vi.spyOn(api, 'logout').mockResolvedValue();
    const save = vi.spyOn(displayApi, 'save').mockImplementation((p) => new Promise((resolve) => {
      pending.push(() => resolve({ ...p, locked: false, editable: true, ...T }));
    }));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, ...T });
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    await act(async () => { host.querySelectorAll('button')[2].click(); });
    await act(async () => { host.querySelectorAll('button')[3].click(); });
    expect(host.querySelector('p')?.textContent).toBe('out|sunset|day|free');
    // 다른 계정으로 다시 로그인한 뒤 앞 세션의 첫 응답이 늦게 도착한다.
    await act(async () => { host.querySelectorAll('button')[0].click(); });
    expect(host.querySelector('p')?.textContent).toBe('in|sunset|day|free');
    await act(async () => { pending[0](); });
    expect(save).toHaveBeenCalledTimes(1);
    expect(host.querySelector('p')?.textContent).toBe('in|sunset|day|free');
  });

  it('회사가 고정하면 회사 값을 쓰고 바꾸지 않는다', async () => {
    const save = vi.spyOn(displayApi, 'save');
    await signIn({ scene: 'night', night: false, locked: true, editable: false, ...T });
    expect(host.querySelector('p')?.textContent).toBe('in|night|day|locked');
    await act(async () => { host.querySelectorAll('button')[1].click(); });
    expect(save).not.toHaveBeenCalled();
    expect(host.querySelector('p')?.textContent).toBe('in|night|day|locked');
    expect(host.querySelector('output')?.textContent).toContain('회사에서 정한 디자인을 쓰고 있어요');
  });

  it('테마(#392)는 고르면 미리 보이기만 하고, 저장하면 회사 값과 같은 항목을 null 로 보내 남긴다', async () => {
    const company = { accent: '#ff7a2f', glass: 'strong', fontSize: 'normal' } as const;
    const saveTheme = vi.spyOn(displayApi, 'saveTheme').mockImplementation(async (t) => ({
      scene: 'sunset', night: false, locked: false, editable: true, companyTheme: company,
      theme: { accent: t.accent ?? company.accent, glass: t.glass ?? company.glass, fontSize: t.fontSize ?? company.fontSize },
    }));
    await signIn({ scene: 'sunset', night: false, locked: false, editable: true, theme: company, companyTheme: company });
    const btn = (name: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === name)!;
    await act(async () => { btn('preview').click(); });
    expect(host.querySelector('i')?.textContent).toBe('#3b82f6|#ff7a2f');
    expect(saveTheme).not.toHaveBeenCalled();
    await act(async () => { btn('saveTheme').click(); });
    expect(saveTheme).toHaveBeenCalledWith({ accent: '#3b82f6', glass: null, fontSize: 'large' });
    expect(host.querySelector('i')?.textContent).toBe('#3b82f6|#3b82f6');
  });

  it('회사가 고정하면 테마도 저장하지 않는다', async () => {
    const saveTheme = vi.spyOn(displayApi, 'saveTheme');
    await signIn({ scene: 'night', night: false, locked: true, editable: false, ...T });
    await act(async () => { [...host.querySelectorAll('button')].find((b) => b.textContent === 'saveTheme')!.click(); });
    expect(saveTheme).not.toHaveBeenCalled();
    expect(host.querySelector('i')?.textContent).toBe('#ff7a2f|#ff7a2f');
  });
});

describe('로그인 뒤 첫 화면', () => {
  it('로그인 화면에서 들어오면 주소에 남은 이전 화면이 아니라 홈에서 시작한다', async () => {
    window.location.hash = 'people';
    await mockApi.enterTenantCode(DEMO_TENANT_CODE);
    await mockApi.login('C001', 'hr', '1234');
    const boot = await mockApi.bootstrap();
    vi.spyOn(api, 'login').mockResolvedValue();
    vi.spyOn(api, 'bootstrap').mockResolvedValue(boot);
    const host = document.createElement('div');
    const root = createRoot(host);
    function Probe() {
      const { page, login } = useStore();
      return (<><output>{page}</output><button onClick={() => void login('C001', 'hr', '1234')}>login</button></>);
    }
    await act(async () => { root.render(<StoreProvider><Probe /></StoreProvider>); });
    expect(host.querySelector('output')?.textContent).toBe('people');
    await act(async () => { host.querySelector('button')!.click(); });
    expect(host.querySelector('output')?.textContent).toBe('home');
    expect(window.location.hash).toBe('#home');
    act(() => root.unmount());
    vi.restoreAllMocks();
    window.location.hash = '';
  });
});
