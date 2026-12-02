// 운영자 콘솔 (#176)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { httpOpsApi, isOpsPath, validateOpsLogin, validateStatusChange, type OpsApi } from '../api/ops';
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
    tenant: vi.fn(async (id: string) => ({
      tenantId: id, tenantName: '예시고객사 A', slug: 'demo-a', status: 'ACTIVE' as const, trialEndsAt: null,
      createdAt: '2026-01-01T00:00:00', employeeCount: 15, lastLoginAt: '2026-12-01T09:30:00',
      enters: [{ enterCd: 'C001', enterName: '예시 법인(예시)', active: true, employeeCount: 15 }],
      modules: [
        { moduleId: 'hr', required: true, enabled: true, startedAt: '2026-01-01', endsAt: null },
        { moduleId: 'attendance', required: false, enabled: true, startedAt: '2026-01-01', endsAt: null },
      ],
    })),
    changeStatus: vi.fn(async () => undefined),
    setModule: vi.fn(async () => ({ moduleId: 'attendance', required: false, enabled: false, startedAt: '2026-01-01', endsAt: null })),
    trialApplications: vi.fn(async () => [
      { applicationId: 7, companyName: '체험회사(예시)', contactName: '홍길동(예시)', email: 'trial@example.com',
        phone: '010-0000-0000', headcountBand: '30_99', status: 'PENDING' as const, tenantId: null, decidedBy: null,
        decidedAt: null, rejectReason: null, createdAt: '2026-12-02T09:00:00', purged: false },
      { applicationId: 6, companyName: '옛체험(예시)', contactName: null, email: null, phone: null,
        headcountBand: '1000_PLUS', status: 'REJECTED' as const, tenantId: null, decidedBy: 'ops1',
        decidedAt: '2026-11-01T09:00:00', rejectReason: '중복 신청', createdAt: '2026-11-01T08:00:00', purged: true },
    ]),
    approveTrial: vi.fn(async () => ({ tenantId: 'T010', trialEndsAt: '2026-12-16T23:59:59' })),
    rejectTrial: vi.fn(async () => undefined),
    demoData: vi.fn(async () => ({ present: true })),
    clearDemo: vi.fn(async () => ({ removedEmployees: 5 })),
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

  it('고객사 상세: 사유 없이 상태를 바꾸지 않고, 사유를 넣으면 바꾸며, 필수 모듈은 끄기 버튼이 없다', async () => {
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    const detail = q('[aria-label="고객사 상세"]');
    expect(detail.textContent).toContain('C001');
    expect(detail.textContent).toContain('2026-12-01 09:30:00');

    await act(async () => { q<HTMLFormElement>('[aria-label="상태 변경"]').requestSubmit(); });
    expect(q('[role="status"]').textContent).toContain('사유');
    expect(api.changeStatus).not.toHaveBeenCalled();

    await act(async () => { type(q<HTMLInputElement>('[aria-label="사유"]'), '요금 미납'); });
    await act(async () => { q<HTMLFormElement>('[aria-label="상태 변경"]').requestSubmit(); });
    await flush();
    expect(api.changeStatus).toHaveBeenCalledWith('T001', 'SUSPENDED', '요금 미납', null);
    expect(Array.from(q('[aria-label="상태 변경"] select').querySelectorAll('option')).map((o) => o.value))
      .not.toContain('TERMINATED');

    const rows = q('[aria-label="모듈 목록"]').querySelectorAll('tbody tr');
    expect(rows[0].querySelector('button')).toBeNull();
    await act(async () => { rows[1].querySelector('button')!.click(); });
    await flush();
    expect(api.setModule).toHaveBeenCalledWith('T001', 'attendance', false, '2026-01-01', null);
  });

  it('상태 변경 입력 검사', () => {
    expect(validateStatusChange('TERMINATED', 'ACTIVE', '재계약', '')).toContain('해지');
    expect(validateStatusChange('ACTIVE', 'TRIAL', '체험', '')).toContain('종료일');
    expect(validateStatusChange('ACTIVE', 'ACTIVE', '그대로', '')).toContain('같은 상태');
    expect(validateStatusChange('ACTIVE', 'SUSPENDED', '미납', '')).toBeNull();
  });

  it('감사 기록 탭과 로그아웃', async () => {
    const api = fakeApi(true);
    await mount(api);
    const tabs = host.querySelectorAll<HTMLButtonElement>('[role="tab"]');
    await act(async () => { tabs[2].click(); });
    await flush();
    expect(q('[aria-label="감사 기록"]').textContent).toContain('고객사 목록 조회');
    const logout = Array.from(host.querySelectorAll('button')).find((b) => b.textContent === '로그아웃')!;
    await act(async () => { logout.click(); });
    await flush();
    expect(api.logout).toHaveBeenCalled();
    expect(q('[aria-label="운영자 로그인"]')).not.toBeNull();
  });

  it('무료체험 신청: 파기된 신청은 개인정보를 비우고, 승인하면 체험 고객사를 만들며, 거절은 사유가 있어야 한다', async () => {
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { host.querySelectorAll<HTMLButtonElement>('[role="tab"]')[1].click(); });
    await flush();
    const table = q('[aria-label="무료체험 신청 목록"]');
    expect(table.textContent).toContain('체험회사(예시)');
    expect(table.textContent).toContain('승인 대기');
    expect(table.textContent).toContain('(파기)');
    expect(table.textContent).toContain('1000+');
    const rows = table.querySelectorAll('tbody tr');
    expect(rows[1].querySelector('button')).toBeNull();

    const approve = Array.from(rows[0].querySelectorAll('button')).find((b) => b.textContent === '승인')!;
    await act(async () => { approve.click(); });
    await flush();
    expect(api.approveTrial).toHaveBeenCalledWith(7);
    expect(q('[role="status"]').textContent).toContain('T010');

    const rejectBtn = Array.from(q('[aria-label="무료체험 신청 목록"] tbody tr').querySelectorAll('button'))
      .find((b) => b.textContent === '거절…')!;
    await act(async () => { rejectBtn.click(); });
    await act(async () => { q<HTMLFormElement>('[aria-label="신청 7 거절"]').requestSubmit(); });
    expect(q('[role="status"]').textContent).toContain('거절 사유');
    expect(api.rejectTrial).not.toHaveBeenCalled();
    await act(async () => { type(q<HTMLInputElement>('[aria-label="거절 사유"]'), '연락처 확인 불가'); });
    await act(async () => { q<HTMLFormElement>('[aria-label="신청 7 거절"]').requestSubmit(); });
    await flush();
    expect(api.rejectTrial).toHaveBeenCalledWith(7, '연락처 확인 불가');
  });

  it('고객사 상세: 데모 데이터가 남아 있으면 지우기 버튼, 확인하면 지운다', async () => {
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    await flush();
    expect(api.demoData).toHaveBeenCalledWith('T001');
    const btn = () => Array.from(q('[aria-label="데모 데이터"]').querySelectorAll('button'))
      .find((b) => b.textContent === '데모 데이터 지우기')!;
    const confirm = vi.spyOn(window, 'confirm').mockReturnValueOnce(false).mockReturnValueOnce(true);
    await act(async () => { btn().click(); });
    expect(api.clearDemo).not.toHaveBeenCalled();
    await act(async () => { btn().click(); });
    await flush();
    expect(api.clearDemo).toHaveBeenCalledWith('T001');
    expect(host.textContent).toContain('데모 사원 5명');
    confirm.mockRestore();
  });
});
