// 회사 계정 로그인(SSO) 설정 화면 (#205)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockSsoApi, httpSsoApi, parseDomains, validateSso, type SaveSso } from '../api/sso';
import { canManageEnterCompanies, navGroupsFor } from '../nav';
import { SsoSettingsForm } from './SsoSettingsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

const OK: SaveSso = {
  issuer: 'https://login.example.com', clientId: 'glass', clientSecret: 's3cret', matchBy: 'EMAIL', empNoClaim: null,
  allowedDomains: ['example.com'], enabled: true, enforced: false, breakGlassEnterCd: null, breakGlassLoginId: null,
};

describe('SSO 메뉴·입력 검사', () => {
  it('ENTER_COMPANY_MANAGE 권한(그룹 관리자)이 있을 때만 시스템관리 아래에 보인다', () => {
    expect(canManageEnterCompanies(['ENTER_COMPANY_MANAGE'])).toBe(true);
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'system')!.items.map((n) => n.id);
    expect(items(['ENTER_COMPANY_MANAGE'])).toContain('sso');
    expect(items(['EMP_WRITE'])).not.toContain('sso');
  });

  it('도메인 나누기와 검사 규칙', () => {
    expect(parseDomains('Example.com, a.example.com\nexample.com')).toEqual(['example.com', 'a.example.com']);
    expect(validateSso(OK, false)).toBeNull();
    expect(validateSso({ ...OK, clientSecret: null }, false)).toContain('client secret');
    expect(validateSso({ ...OK, clientSecret: null }, true)).toBeNull();
    expect(validateSso({ ...OK, allowedDomains: [] }, false)).toContain('도메인');
    expect(validateSso({ ...OK, matchBy: 'EMP_NO', allowedDomains: [], empNoClaim: '' }, false)).toContain('클레임');
    expect(validateSso({ ...OK, matchBy: 'EMP_NO', allowedDomains: [], empNoClaim: 'emp_no' }, false)).toBeNull();
    expect(validateSso({ ...OK, enforced: true }, false)).toContain('비상용');
    expect(validateSso({ ...OK, enforced: true, enabled: false, breakGlassEnterCd: 'C001', breakGlassLoginId: 'admin' }, false)).toContain('SSO 를 켜야');
    expect(validateSso({ ...OK, breakGlassEnterCd: 'C001' }, false)).toContain('함께');
  });

  afterEach(() => vi.unstubAllGlobals());
  it('httpSsoApi 경로 — 고객사는 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ config: null, redirectUri: '' }), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpSsoApi.get();
    await httpSsoApi.save(OK);
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => [c[1].method, c[0]])).toEqual([['GET', '/api/admin/sso'], ['PUT', '/api/admin/sso']]);
    expect(JSON.parse(String(calls[1][1].body))).not.toHaveProperty('tenantId');
  });
});

describe('SsoSettingsForm', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const q = <T extends Element>(sel: string) => host.querySelector<T>(sel)!;
  const input = (label: string) => q<HTMLInputElement>(`[aria-label="${label}"]`);
  const submit = async () => {
    await act(async () => { q<HTMLFormElement>('form').requestSubmit(); });
    await flush();
    await flush();
  };

  it('처음 저장 → secret 은 다시 보이지 않고, 비워 두고 다시 저장해도 유지된다', async () => {
    const api = createMockSsoApi('https://demo.example/api/auth/sso/callback');
    const toast = vi.fn();
    await act(async () => { root.render(<SsoSettingsForm api={api} toast={toast} />); });
    await flush();
    expect(host.textContent).toContain('https://demo.example/api/auth/sso/callback');

    await submit();
    expect(q('[role="alert"]').textContent).toContain('발급자');

    await act(async () => {
      type(input('발급자 주소'), 'https://login.example.com');
      type(input('client id'), 'glass');
      type(input('client secret'), 's3cret');
      type(input('허용 이메일 도메인'), 'Example.com');
    });
    await act(async () => { input('SSO 켜기').click(); });
    await submit();
    expect(toast).toHaveBeenCalledWith('SSO 설정을 저장했어요');
    expect(input('client secret').value).toBe('');
    expect(host.textContent).toContain('저장됨');
    const saved = (await api.get()).config!;
    expect(saved.allowedDomains).toEqual(['example.com']);
    expect(saved.enabled).toBe(true);

    await act(async () => { input('SSO 강제').click(); });
    await submit();
    expect(q('[role="alert"]').textContent).toContain('비상용');
    await act(async () => {
      type(input('비상용 법인 코드'), 'C001');
      type(input('비상용 아이디'), 'admin');
    });
    await submit();
    expect((await api.get()).config!.enforced).toBe(true);
    expect((await api.get()).config!.breakGlassLoginId).toBe('admin');
  });
});
