// 운영자 콘솔 (#176)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { httpOpsApi, isOpsPath, validateOpsLogin, type OpsApi } from '../api/ops';
import { ApiError } from '../api/types';
import { OpsApp } from './OpsConsole';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

function fakeApi(loggedIn: boolean): OpsApi & { login: ReturnType<typeof vi.fn> } {
  let session = loggedIn;
  return {
    me: vi.fn(async () => { if (!session) throw new ApiError(401, '운영자 로그인이 필요해요'); return { loginId: 'ops1' }; }),
    login: vi.fn(async (id: string, _pw: string, code: string) => {
      if (code !== '123456') throw new ApiError(401, '아이디, 비밀번호 또는 인증 코드가 맞지 않아요');
      session = true;
      return { loginId: id };
    }),
    logout: vi.fn(async () => { session = false; }),
    tenants: vi.fn(async () => [
      { tenantId: 'T001', tenantName: '예시고객사 A', status: 'ACTIVE' as const, enterCount: 2, employeeCount: 15, trialEndsAt: null },
      { tenantId: 'T009', tenantName: '체험고객사(예시)', status: 'TRIAL' as const, enterCount: 1, employeeCount: 3, trialEndsAt: '2026-12-31T23:59:59' },
    ]),
    auditLogs: vi.fn(async () => [
      { logId: 1, opsLoginId: 'ops1', tenantId: null, action: 'TENANT_LIST_VIEW', detail: '2건', clientIp: '127.0.0.1', occurredAt: '2026-12-02T10:00:00' },
    ]),
  };
}

describe('운영자 콘솔 주소·입력 검사·API 경로', () => {
  it('/ops 와 그 아래만 운영자 콘솔이다', () => {
    expect(isOpsPath('/ops')).toBe(true);
    expect(isOpsPath('/ops/tenants')).toBe(true);
    expect(isOpsPath('/')).toBe(false);
    expect(isOpsPath('/opsx')).toBe(false);
  });

  it('TOTP 코드 없이는 로그인 요청을 보내지 않는다', () => {
    expect(validateOpsLogin('ops1', 'pw', '')).toContain('6자리');
    expect(validateOpsLogin('ops1', 'pw', '12345')).toContain('6자리');
    expect(validateOpsLogin('', 'pw', '123456')).toContain('아이디');
    expect(validateOpsLogin('ops1', 'pw', '123456')).toBeNull();
  });

  afterEach(() => vi.unstubAllGlobals());
  it('운영자 API 는 /api/ops 아래를 쓴다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ loginId: 'ops1' }), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpOpsApi.login('ops1', 'pw', '123456');
    await httpOpsApi.tenants();
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls[0][0]).toBe('/api/ops/auth/login');
    expect(JSON.parse(String(calls[0][1].body))).toEqual({ loginId: 'ops1', password: 'pw', totpCode: '123456' });
    expect(calls[1][0]).toBe('/api/ops/tenants');
  });
});

describe('OpsApp', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });
  const q = <T extends Element>(sel: string) => host.querySelector<T>(sel)!;

  async function mount(api: OpsApi) {
    await act(async () => { root.render(<OpsApp api={api} />); });
    await flush();
    await flush();
  }

  it('세션이 없으면 로그인 화면 → 코드 없이 거부 → 비밀번호+코드로 로그인하면 고객사 목록', async () => {
    const api = fakeApi(false);
    await mount(api);
    expect(q('[aria-label="운영자 로그인"]')).not.toBeNull();
    await act(async () => {
      type(q<HTMLInputElement>('[aria-label="운영자 아이디"]'), 'ops1');
      type(q<HTMLInputElement>('[aria-label="비밀번호"]'), 'long-password-1');
    });
    await act(async () => { q<HTMLFormElement>('form').requestSubmit(); });
    expect(q('[role="alert"]').textContent).toContain('6자리');
    expect(api.login).not.toHaveBeenCalled();

    await act(async () => { type(q<HTMLInputElement>('[aria-label="인증 코드"]'), '000000'); });
    await act(async () => { q<HTMLFormElement>('form').requestSubmit(); });
    await flush();
    expect(q('[role="alert"]').textContent).toContain('인증 코드가 맞지 않아요');

    await act(async () => { type(q<HTMLInputElement>('[aria-label="인증 코드"]'), '123456'); });
    await act(async () => { q<HTMLFormElement>('form').requestSubmit(); });
    await flush();
    await flush();
    const table = q('[aria-label="고객사 목록"]');
    expect(table.textContent).toContain('예시고객사 A');
    expect(table.textContent).toContain('계약 중');
    expect(table.textContent).toContain('2026-12-31');
    expect(table.textContent).toContain('15');
  });

  it('감사 기록 탭과 로그아웃', async () => {
    const api = fakeApi(true);
    await mount(api);
    const tabs = host.querySelectorAll<HTMLButtonElement>('[role="tab"]');
    await act(async () => { tabs[1].click(); });
    await flush();
    expect(q('[aria-label="감사 기록"]').textContent).toContain('고객사 목록 조회');
    const logout = Array.from(host.querySelectorAll('button')).find((b) => b.textContent === '로그아웃')!;
    await act(async () => { logout.click(); });
    await flush();
    expect(api.logout).toHaveBeenCalled();
    expect(q('[aria-label="운영자 로그인"]')).not.toBeNull();
  });
});
