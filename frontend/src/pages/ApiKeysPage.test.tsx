// API 키 화면 (#203)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { addDays, createMockApiKeyApi, httpApiKeyApi, validateIssue } from '../api/apiKeys';
import { canManageApiKeys, navGroupsFor } from '../nav';
import { ApiKeyManager } from './ApiKeysPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TODAY = '2026-12-03';
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('API 키 메뉴·입력 검사', () => {
  it('API_KEY_MANAGE 권한(그룹 관리자)이 있을 때만 시스템관리 아래에 보인다', () => {
    expect(canManageApiKeys(['API_KEY_MANAGE'])).toBe(true);
    expect(canManageApiKeys(['ROLE_MANAGE'])).toBe(false);
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'system')!.items.map((n) => n.id);
    expect(items(['API_KEY_MANAGE'])).toContain('apiKeys');
    expect(items(['EMP_WRITE'])).not.toContain('apiKeys');
  });

  it('이름 1~50자, 범위 1개 이상, 만료일 내일~최대 일수, 한도 1~최대', () => {
    const ok = { name: '급여 연동', scopes: ['EMPLOYEE_READ'], expiresOn: addDays(TODAY, 1), rateLimitPerMin: 60 };
    expect(validateIssue(ok, TODAY, 365, 600)).toBeNull();
    expect(validateIssue({ ...ok, expiresOn: addDays(TODAY, 365) }, TODAY, 365, 600)).toBeNull();
    expect(validateIssue({ ...ok, name: ' ' }, TODAY, 365, 600)).toContain('1~50자');
    expect(validateIssue({ ...ok, scopes: [] }, TODAY, 365, 600)).toContain('권한 범위');
    expect(validateIssue({ ...ok, expiresOn: TODAY }, TODAY, 365, 600)).toContain('만료일');
    expect(validateIssue({ ...ok, expiresOn: addDays(TODAY, 366) }, TODAY, 365, 600)).toContain('만료일');
    expect(validateIssue({ ...ok, rateLimitPerMin: 0 }, TODAY, 365, 600)).toContain('호출 한도');
    expect(validateIssue({ ...ok, rateLimitPerMin: 601 }, TODAY, 365, 600)).toContain('호출 한도');
  });

  it('윤년 2월 말을 넘는 날짜 더하기', () => {
    expect(addDays('2028-02-28', 1)).toBe('2028-02-29');
    expect(addDays('2028-02-29', 1)).toBe('2028-03-01');
    expect(addDays('2026-12-31', 1)).toBe('2027-01-01');
  });
});

describe('httpApiKeyApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('경로와 본문 — 고객사·법인은 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpApiKeyApi.list();
    await httpApiKeyApi.issue({ name: '연동', scopes: ['ORG_READ'], expiresOn: '2027-01-01', rateLimitPerMin: 60 });
    await httpApiKeyApi.revoke(7);
    await httpApiKeyApi.calls(7);
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => [c[1].method, c[0]])).toEqual([
      ['GET', '/api/admin/api-keys'], ['POST', '/api/admin/api-keys'],
      ['DELETE', '/api/admin/api-keys/7'], ['GET', '/api/admin/api-keys/7/calls'],
    ]);
    expect(JSON.parse(String(calls[1][1].body))).toEqual({ name: '연동', scopes: ['ORG_READ'], expiresOn: '2027-01-01', rateLimitPerMin: 60 });
  });
});

describe('ApiKeyManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.restoreAllMocks(); });

  async function mount() {
    const api = createMockApiKeyApi('C001', TODAY);
    const toast = vi.fn();
    await act(async () => { root.render(<ApiKeyManager api={api} toast={toast} today={TODAY} />); });
    await flush();
    await flush();
    return { api, toast };
  }
  const q = <T extends Element>(sel: string) => host.querySelector<T>(sel)!;
  const button = (label: string) => q<HTMLButtonElement>(`[aria-label="${label}"]`);
  const click = async (el: HTMLElement) => { await act(async () => { el.click(); }); await flush(); await flush(); };
  const submitModal = async () => {
    await act(async () => { q<HTMLFormElement>('.modal form').requestSubmit(); });
    await flush();
    await flush();
  };

  it('만료일이 범위를 벗어나면 발급을 막고 수정한 날짜로만 발급한다', async () => {
    const { api } = await mount();
    const issue = vi.spyOn(api, 'issue');
    await click(button('키 발급'));
    act(() => type(q<HTMLInputElement>('[aria-label="키 이름"]'), '급여 연동'));
    await click(button('범위 EMPLOYEE_READ'));
    const expiry = q<HTMLInputElement>('input[aria-label="만료일"]');
    for (const date of [TODAY, addDays(TODAY, -1), addDays(TODAY, 366)]) {
      act(() => type(expiry, date));
      await submitModal();
      expect(issue).not.toHaveBeenCalled();
    }

    const tomorrow = addDays(TODAY, 1);
    act(() => type(expiry, tomorrow));
    await submitModal();
    expect(issue).toHaveBeenCalledTimes(1);
    expect(issue).toHaveBeenCalledWith(expect.objectContaining({ expiresOn: tomorrow }));
  });

  it('발급 → 원문은 한 번만 보이고 목록에는 접두부만, 폐기하면 상태가 바뀐다', async () => {
    const { api, toast } = await mount();
    expect(host.textContent).toContain('발급한 키가 없어요');
    await click(button('키 발급'));
    await submitModal();
    expect(q('[role="alert"]').textContent).toContain('1~50자');

    await act(async () => { type(q<HTMLInputElement>('[aria-label="키 이름"]'), '급여 연동'); });
    await click(button('범위 EMPLOYEE_READ'));
    await submitModal();
    const raw = q<HTMLInputElement>('input[aria-label="발급한 키"]').value;
    expect(raw).toMatch(/^gk_demo\d{7}_/);
    await click(Array.from(host.querySelectorAll<HTMLButtonElement>('button')).find((b) => b.textContent === '저장했어요')!);
    expect(host.querySelector('input[aria-label="발급한 키"]')).toBeNull();

    const list = q('[aria-label="API 키 목록"]').textContent!;
    expect(list).toContain('급여 연동');
    expect(list).toContain('사원 기본 정보 읽기');
    expect(list).not.toContain(raw);

    vi.spyOn(window, 'confirm').mockReturnValue(true);
    await click(button('급여 연동 폐기'));
    expect(toast).toHaveBeenCalledWith('급여 연동 키를 폐기했어요');
    expect((await api.list()).keys[0].status).toBe('REVOKED');
    expect(host.querySelector('[aria-label="급여 연동 폐기"]')).toBeNull();
    expect(q('[aria-label="API 키 목록"]').textContent).toContain('폐기');
  });

  it('호출 기록을 연다', async () => {
    const { api } = await mount();
    await api.issue({ name: '조직 연동', scopes: ['ORG_READ'], expiresOn: addDays(TODAY, 30), rateLimitPerMin: 10 });
    await click(button('새로 고침'));
    await click(button('조직 연동 호출 기록'));
    expect(host.textContent).toContain('호출 기록이 없어요');
  });
});
