// 운영자 콘솔 (#176)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { OPS_ACTION_LABEL, httpOpsApi, isOpsPath, validateOpsLogin, validateStatusChange, type ModulePolicyKey, type OpsApi } from '../api/ops';
import type { PhotoRef } from '../api/display';
import { ApiError } from '../api/types';
import { OpsApp } from './OpsConsole';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

const LIMITS = { minDim: 65, maxDim: 90, maxBytes: 8 * 1024 * 1024, maxLongSide: 2560 };
let loginBgPhoto: PhotoRef | null = null;

describe('기본 로그인 배경 칸 (#412)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; loginBgPhoto = null; });
  const btn = (t: string) => [...document.querySelectorAll('button')].find((b) => b.textContent?.trim() === t);

  it('운영자 메뉴에서 미리보기·바꾸기·조절·지우기를 하고 지우면 장면 안내로 돌아간다', async () => {
    loginBgPhoto = { url: '/api/auth/default-login-background/abc', smallUrl: '/api/auth/default-login-background/abc?size=small', focus: 'top', dim: 70 };
    const api = fakeApi(true);
    act(() => root.render(<OpsApp api={api} />));
    await flush();
    act(() => btn('기본 로그인 배경')!.click());
    await flush();
    expect(api.loginBackground).toHaveBeenCalled();
    expect(document.querySelector('img[alt="기본 로그인 배경 미리보기"]')).toBeTruthy();
    expect(btn('바꾸기')).toBeTruthy();
    act(() => btn('조절')!.click());
    expect(document.body.textContent).toContain('휴대폰');
    act(() => btn('적용')!.click());
    await flush();
    expect(api.saveLoginBackground).toHaveBeenCalledWith(null, { focus: 'top', dim: 70 });
    act(() => btn('지우기')!.click());
    const confirm = [...document.querySelectorAll('button')].filter((b) => b.textContent?.trim() === '지우기').pop()!;
    act(() => confirm.click());
    await flush();
    expect(api.removeLoginBackground).toHaveBeenCalled();
    expect(document.body.textContent).toContain('등록된 사진이 없어요 (노을 장면)');
    expect(btn('올리기')).toBeTruthy();
  });

  it('운영자 세션이 끊기면(401) 운영자 로그인 화면으로 간다', async () => {
    const api = fakeApi(true);
    api.loginBackground = vi.fn(async () => { throw new ApiError(401, '운영자 로그인이 필요해요'); });
    act(() => root.render(<OpsApp api={api} />));
    await flush();
    act(() => btn('기본 로그인 배경')!.click());
    await flush();
    expect(document.querySelector('[aria-label="기본 로그인 배경"]')).toBeNull();
  });

  it('감사 기록에 기본 로그인 배경 변경·지우기 이름이 있다', () => {
    expect(OPS_ACTION_LABEL.MODULE_POLICY_CHANGE).toBe('모듈 정책 변경');
    expect(OPS_ACTION_LABEL.SERVICE_BACKGROUND_SAVE).toBe('기본 로그인 배경 변경');
    expect(OPS_ACTION_LABEL.SERVICE_BACKGROUND_DELETE).toBe('기본 로그인 배경 지우기');
  });
});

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
      options: [
        { optionKey: 'attendance.demo_option', moduleId: 'attendance', enabled: false, startedAt: null, endsAt: null },
      ],
    })),
    changeStatus: vi.fn(async () => undefined),
    setModule: vi.fn(async () => ({ moduleId: 'attendance', required: false, enabled: false, startedAt: '2026-01-01', endsAt: null })),
    setOption: vi.fn(async () => ({ optionKey: 'attendance.demo_option', moduleId: 'attendance', enabled: true, startedAt: '2026-12-11', endsAt: null })),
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
    demoRebuildStatus: vi.fn(async () => ({ enabled: true })),
    rebuildDemo: vi.fn(async (id: string, enterCd: string) => ({ tenantId: id, enterCd, deleted: { EMPLOYEE: 3, ORG_DEPT: 2 },
      steps: [{ step: '부서 11개', ok: true, message: '11개' }, { step: '신청서 양식', ok: false, message: '양식 오류' }] })),
    termination: vi.fn(async (id: string) => termination(id, terminated)),
    terminate: vi.fn(async (id: string) => { terminated = true; return termination(id, true); }),
    loginBackground: vi.fn(async () => ({ photo: loginBgPhoto, limits: LIMITS })),
    saveLoginBackground: vi.fn(async () => ({ photo: loginBgPhoto, limits: LIMITS })),
    removeLoginBackground: vi.fn(async () => { loginBgPhoto = null; return { photo: null, limits: LIMITS }; }),
    modulePolicies: vi.fn(async (id: string | null) => policyRows(id)),
    setModulePolicy: vi.fn(async (id: string | null, moduleId: string, key: string, value: string | null) => {
      if (id === null) policyDefaults[`${moduleId}.${key}`] = value ?? '';
      else policyTenant[`${moduleId}.${key}`] = value;
      return policyRows(id);
    }),
    moduleTermination: vi.fn(async (_id: string, moduleId: string) => ({
      moduleId, enabled: true, startedAt: '2026-01-01', endsAt: null, readOnlyDays: 30, readOnlyUntil: null,
      pending: [{ key: 'ATTENDANCE_OPEN_MONTHS', label: '마감 안 된 근태 월', count: 2 }], pendingTotal: 2,
    })),
    scheduleModuleEnd: vi.fn(async (_id: string, moduleId: string, endsAt: string) => ({
      moduleId, enabled: true, startedAt: '2026-01-01', endsAt, readOnlyDays: 30, readOnlyUntil: '2027-03-02',
      pending: [{ key: 'ATTENDANCE_OPEN_MONTHS', label: '마감 안 된 근태 월', count: 2 }], pendingTotal: 2,
    })),
    cancelModuleEnd: vi.fn(async (_id: string, moduleId: string) => ({
      moduleId, enabled: true, startedAt: '2026-01-01', endsAt: null, readOnlyDays: 30, readOnlyUntil: null,
      pending: [], pendingTotal: 0,
    })),
    createExport: vi.fn(async () => ({
      exportId: 3, downloadPath: '/api/ops/tenant-exports/tok123', password: 'Pw-only-once-23456789',
      expiresAt: '2026-12-04T10:00:00', tableCount: 40, rowCount: 120, attachCount: 2, fileBytes: 5000,
    })),
  };
}

let terminated = false;

// 모듈 정책 가짜 저장소 (#414). 서버처럼 고객사 값이 있으면 고객사, 없으면 기본값, 그것도 없으면 초기값.
let policyDefaults: Record<string, string> = {};
let policyTenant: Record<string, string | null> = {};
const POLICY_INITIAL: Array<[string, ModulePolicyKey, string]> = [
  ['payroll', 'EXPORT_WITHOUT_PAYROLL', 'N'], ['payroll', 'READONLY_DAYS', '0'], ['payroll', 'SENSITIVE_AFTER_READONLY', 'KEEP'],
];
function policyRows(id: string | null) {
  return POLICY_INITIAL.map(([moduleId, policyKey, initial]) => {
    const k = `${moduleId}.${policyKey}`;
    const def = policyDefaults[k];
    const tv = id === null ? null : (policyTenant[k] ?? null);
    const defaultSource = def === undefined ? 'INITIAL' as const : 'DEFAULT' as const;
    return { moduleId, policyKey, defaultValue: def ?? initial, defaultSource, tenantValue: tv,
      value: tv ?? def ?? initial, source: tv !== null ? 'TENANT' as const : defaultSource };
  });
}

function termination(tenantId: string, done: boolean) {
  return {
    tenantId, status: done ? 'TERMINATED' as const : 'ACTIVE' as const,
    terminatedAt: done ? '2026-12-03T10:00:00' : null, retentionDays: 30,
    destroyAfter: done ? '2027-01-02T10:00:00' : null, exportDownloaded: false, destroyedAt: null,
    exports: [], certificate: null,
  };
}

const destroyed = {
  tenantId: 'T001', status: 'TERMINATED' as const, terminatedAt: '2026-10-01T10:00:00', retentionDays: 30,
  destroyAfter: '2026-10-31T10:00:00', exportDownloaded: true, destroyedAt: '2026-11-01T03:30:00',
  exports: [{ exportId: 1, includeRrn: false, createdBy: 'ops1', createdAt: '2026-10-02T09:00:00',
    expiresAt: '2026-10-03T09:00:00', downloadedAt: '2026-10-02T11:00:00', fileAvailable: false, tableCount: 40,
    rowCount: 120, attachCount: 2, fileBytes: 5000 }],
  certificate: {
    certId: 1, tenantId: 'T001', tenantName: '예시고객사 A', terminatedAt: '2026-10-01T10:00:00',
    destroyedAt: '2026-11-01T03:30:00', retentionDays: 30, exportId: 1, enterCds: ['C001'], totalRows: 120,
    tableCounts: { employee: 15, enter_company: 1 }, keyDestroyed: true,
    backupNotice: '파기 전에 만든 DB 백업에는 데이터가 남아 있을 수 있으며, 백업 보관기간이 지나면 백업과 함께 사라집니다.',
    destroyedBy: 'system',
  },
};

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

  it('체험 종료일을 잘못 수정하면 이전 날짜로 제출하지 않고, 바로잡은 날짜로만 변경한다', async () => {
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    const form = q<HTMLFormElement>('[aria-label="상태 변경"]');
    await act(async () => {
      const select = q<HTMLSelectElement>('[aria-label="새 상태"]');
      select.value = 'TRIAL';
      select.dispatchEvent(new Event('change', { bubbles: true }));
      type(q<HTMLInputElement>('[aria-label="사유"]'), '체험 전환');
    });
    const end = q<HTMLInputElement>('[aria-label="체험 종료일"]');
    await act(async () => { type(end, '2099-12-01'); });
    await act(async () => { type(end, '2099-13-01'); });
    expect(end.checkValidity()).toBe(false);
    await act(async () => { form.requestSubmit(); });
    expect(api.changeStatus).not.toHaveBeenCalled();

    await act(async () => { type(end, '2099-12-02'); });
    await act(async () => { form.requestSubmit(); });
    expect(api.changeStatus).toHaveBeenCalledWith('T001', 'TRIAL', '체험 전환', '2099-12-02T23:59:59');
  });

  it('모듈 해지 예약(#429): 진행 중 작업 건수를 경고하고, 알고 진행을 골라야 예약하며, 사유를 넣어 취소한다', async () => {
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    const rows = q('[aria-label="모듈 목록"]').querySelectorAll('tbody tr');
    // 필수 모듈(인사)에는 해지 예약 버튼이 없다
    expect([...rows[0].querySelectorAll('button')].some((b) => b.textContent === '해지 예약')).toBe(false);
    await act(async () => { [...rows[1].querySelectorAll('button')].find((b) => b.textContent === '해지 예약')!.click(); });
    await flush();
    expect(api.moduleTermination).toHaveBeenCalledWith('T001', 'attendance');
    const panel = q('[aria-label="모듈 해지 예약"]');
    expect(q('[aria-label="진행 중 작업"]').textContent).toContain('마감 안 된 근태 월 2건');
    const save = () => [...panel.querySelectorAll('button')].find((b) => b.textContent === '해지 예약' || b.textContent === '종료일 바꾸기')!;

    await act(async () => { type(q<HTMLInputElement>('[aria-label="종료일"]'), '2027-01-31'); });
    await act(async () => { type(q<HTMLInputElement>('[aria-label="해지 예약 사유"]'), '고객 요청'); });
    expect(save().disabled).toBe(true); // 알고 진행을 고르지 않음
    await act(async () => { q<HTMLInputElement>('[aria-label="알고 진행"]').click(); });
    expect(save().disabled).toBe(false);
    await act(async () => { save().click(); });
    await flush();
    expect(api.scheduleModuleEnd).toHaveBeenCalledWith('T001', 'attendance', '2027-01-31', '고객 요청', true);
    expect(panel.textContent).toContain('종료 예정 2027-01-31');
    expect(panel.textContent).toContain('2027-03-02까지 조회만');

    const cancel = () => [...panel.querySelectorAll('button')].find((b) => b.textContent?.trim() === '예약 취소')!;
    await act(async () => { cancel().click(); });
    expect(api.cancelModuleEnd).not.toHaveBeenCalled(); // 사유 없음
    expect(panel.textContent).toContain('사유를 입력해 주세요');
    await act(async () => { type(q<HTMLInputElement>('[aria-label="해지 예약 사유"]'), '계속 사용'); });
    await act(async () => { cancel().click(); });
    await flush();
    expect(api.cancelModuleEnd).toHaveBeenCalledWith('T001', 'attendance', '계속 사용');
    expect(panel.textContent).toContain('해지 예약 없음');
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
    const offBtn = [...rows[1].querySelectorAll('button')].find((b) => b.textContent === '끄기')!;
    await act(async () => { offBtn.click(); });
    await flush();
    expect(api.setModule).toHaveBeenCalledWith('T001', 'attendance', false, '2026-01-01', null);

    // 모듈 하위 옵션(#283): 꺼진 옵션을 켜면 시작일은 서버가 오늘로 정한다
    const options = q('[aria-label="모듈 옵션 목록"]').querySelectorAll('tbody tr');
    expect(options[0].textContent).toContain('근태관리');
    await act(async () => { options[0].querySelector('button')!.click(); });
    await flush();
    expect(api.setOption).toHaveBeenCalledWith('T001', 'attendance.demo_option', true, null, null);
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

  it('데모 데이터 다시 만들기: 확인 문구를 정확히 쳐야 실행되고 단계 결과를 보여 준다', async () => {
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    await flush();
    const box = () => q('[aria-label="데모 데이터 다시 만들기"]');
    const btn = () => Array.from(box().querySelectorAll('button')).find((b) => b.textContent === '지우고 다시 만들기')!;
    expect(btn().disabled).toBe(true);
    const input = q<HTMLInputElement>('[aria-label="데모 확인 문구"]');
    const type = async (v: string) => {
      await act(async () => {
        Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(input, v);
        input.dispatchEvent(new Event('input', { bubbles: true }));
      });
    };
    await type('T001');
    expect(btn().disabled).toBe(true);
    await type('T001 데모');
    expect(btn().disabled).toBe(false);
    await act(async () => { btn().click(); });
    await flush();
    expect(api.rebuildDemo).toHaveBeenCalledWith('T001', expect.any(String), 'T001 데모');
    expect(box().textContent).toContain('5행을 지우고');
    expect(box().textContent).toContain('실패 1단계');
    expect(box().textContent).toContain('양식 오류');
  });

  it('데모 서버가 아니면 다시 만들기 카드를 숨긴다', async () => {
    const api = fakeApi(true);
    api.demoRebuildStatus = vi.fn(async () => ({ enabled: false }));
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    await flush();
    expect(host.querySelector('[aria-label="데모 데이터 다시 만들기"]')).toBeNull();
  });

  it('해지: 사유가 있어야 하고 확인 후 해지, 내보내기 링크·암호는 만든 직후 한 번 보이며 주민번호 포함은 확인을 거친다', async () => {
    terminated = false;
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    await flush();
    await act(async () => { q<HTMLFormElement>('[aria-label="계약 해지"]').requestSubmit(); });
    expect(q('[aria-label="해지와 데이터 파기"]').textContent).toContain('해지 사유를 입력');
    expect(api.terminate).not.toHaveBeenCalled();

    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(true);
    await act(async () => { type(q<HTMLInputElement>('[aria-label="해지 사유"]'), '계약 종료'); });
    await act(async () => { q<HTMLFormElement>('[aria-label="계약 해지"]').requestSubmit(); });
    await flush();
    await flush();
    expect(api.terminate).toHaveBeenCalledWith('T001', '계약 종료');
    const section = () => q('[aria-label="해지와 데이터 파기"]');
    expect(section().textContent).toContain('보관 30일');
    expect(section().textContent).toContain('고객사가 내려받아야 파기할 수 있어요');

    await act(async () => { q<HTMLInputElement>('[aria-label="주민등록번호 포함"]').click(); });
    confirm.mockReturnValueOnce(false);
    const make = () => Array.from(section().querySelectorAll('button')).find((b) => b.textContent === '내보내기 파일 만들기')!;
    await act(async () => { make().click(); });
    expect(api.createExport).not.toHaveBeenCalled();
    await act(async () => { make().click(); });
    await flush();
    expect(api.createExport).toHaveBeenCalledWith('T001', true);
    const link = q('[aria-label="내보내기 링크"]').textContent!;
    expect(link).toContain('/api/ops/tenant-exports/tok123');
    expect(link).toContain('Pw-only-once-23456789');
    confirm.mockRestore();
  });

  it('모듈 정책 탭: 초기값을 보여 주고, 기본값을 바꾸며, 삭제로 바꿀 때는 확인을 거친다 (#414)', async () => {
    policyDefaults = {}; policyTenant = {};
    const api = fakeApi(true);
    await mount(api);
    const tab = Array.from(host.querySelectorAll<HTMLButtonElement>('[role="tab"]')).find((b) => b.textContent === '모듈 정책')!;
    await act(async () => { tab.click(); });
    await flush();
    expect(api.modulePolicies).toHaveBeenCalledWith(null);
    const table = () => q('[aria-label="모듈 정책 목록"]');
    expect(table().textContent).toContain('막음');
    expect(table().textContent).toContain('0일');
    expect(table().textContent).toContain('초기값');

    // 읽기 전용 기간: 잘못된 값은 보내지 않는다
    const days = q<HTMLInputElement>('[aria-label="급여관리 해지 후 읽기 전용 기간"]');
    const saveDays = () => q<HTMLButtonElement>('[aria-label="급여관리 해지 후 읽기 전용 기간 저장"]');
    await act(async () => { type(days, '-1'); });
    await act(async () => { saveDays().click(); });
    expect(api.setModulePolicy).not.toHaveBeenCalled();
    await act(async () => { type(days, '30'); });
    await act(async () => { saveDays().click(); });
    await flush();
    expect(api.setModulePolicy).toHaveBeenCalledWith(null, 'payroll', 'READONLY_DAYS', '30');
    expect(table().textContent).toContain('30일');
    expect(table().textContent).toContain('기본값');

    // 민감정보 삭제: 확인 창에서 취소하면 저장하지 않고, 확인하면 저장한다
    const sensLabel = '급여관리 읽기 전용 기간 뒤 민감정보(지급 계좌 등)';
    const sens = q<HTMLSelectElement>(`[aria-label="${sensLabel}"]`);
    await act(async () => { sens.value = 'DELETE'; sens.dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => { q<HTMLButtonElement>(`[aria-label="${sensLabel} 저장"]`).click(); });
    expect(document.body.textContent).toContain('되돌릴 수 없어요');
    expect(api.setModulePolicy).toHaveBeenCalledTimes(1);
    const btn = (text: string) => Array.from(document.querySelectorAll<HTMLButtonElement>('button')).find((b) => b.textContent === text)!;
    await act(async () => { btn('취소').click(); });
    expect(api.setModulePolicy).toHaveBeenCalledTimes(1);
    await act(async () => { q<HTMLButtonElement>(`[aria-label="${sensLabel} 저장"]`).click(); });
    await act(async () => { btn('삭제로 바꾸기').click(); });
    await flush();
    expect(api.setModulePolicy).toHaveBeenLastCalledWith(null, 'payroll', 'SENSITIVE_AFTER_READONLY', 'DELETE');
  });

  it('모듈 정책: 한 행을 저장해도 다른 행의 저장 전 입력은 그대로 남는다 (#414)', async () => {
    policyDefaults = {}; policyTenant = {};
    const api = fakeApi(true);
    await mount(api);
    const tab = Array.from(host.querySelectorAll<HTMLButtonElement>('[role="tab"]')).find((b) => b.textContent === '모듈 정책')!;
    await act(async () => { tab.click(); });
    await flush();
    const exportLabel = '급여관리 급여 미구독 시 급여 연계 자료 내보내기';
    const exp = () => q<HTMLSelectElement>(`[aria-label="${exportLabel}"]`);
    await act(async () => { exp().value = 'Y'; exp().dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => { type(q<HTMLInputElement>('[aria-label="급여관리 해지 후 읽기 전용 기간"]'), '30'); });
    await act(async () => { q<HTMLButtonElement>('[aria-label="급여관리 해지 후 읽기 전용 기간 저장"]').click(); });
    await flush();
    expect(api.setModulePolicy).toHaveBeenCalledWith(null, 'payroll', 'READONLY_DAYS', '30');
    expect(exp().value).toBe('Y');
    await act(async () => { q<HTMLButtonElement>(`[aria-label="${exportLabel} 저장"]`).click(); });
    await flush();
    expect(api.setModulePolicy).toHaveBeenLastCalledWith(null, 'payroll', 'EXPORT_WITHOUT_PAYROLL', 'Y');
  });

  it('고객사 상세 모듈 정책: 덮어쓰면 출처가 고객사, 비우면 기본값을 따른다 (#414)', async () => {
    policyDefaults = { 'payroll.READONLY_DAYS': '30' }; policyTenant = {};
    const api = fakeApi(true);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    await flush();
    expect(api.modulePolicies).toHaveBeenCalledWith('T001');
    const days = () => q<HTMLInputElement>('[aria-label="급여관리 해지 후 읽기 전용 기간"]');
    const row = () => days().closest('tr')!;
    expect(days().value).toBe('');
    expect(row().textContent).toContain('30일');
    expect(row().textContent).toContain('기본값');
    const save = () => q<HTMLButtonElement>('[aria-label="급여관리 해지 후 읽기 전용 기간 저장"]');
    await act(async () => { type(days(), '90'); });
    await act(async () => { save().click(); });
    await flush();
    expect(api.setModulePolicy).toHaveBeenCalledWith('T001', 'payroll', 'READONLY_DAYS', '90');
    expect(row().textContent).toContain('90일');
    expect(row().textContent).toContain('고객사');
    await act(async () => { type(days(), ''); });
    await act(async () => { save().click(); });
    await flush();
    expect(api.setModulePolicy).toHaveBeenLastCalledWith('T001', 'payroll', 'READONLY_DAYS', null);
    expect(row().textContent).toContain('30일');
    expect(row().textContent).toContain('기본값');
  });

  it('파기된 고객사는 파기 확인서(테이블별 건수·백업 안내)를 보여 주고 내보내기 버튼이 없다', async () => {
    const api = fakeApi(true);
    api.termination = vi.fn(async () => destroyed);
    await mount(api);
    await act(async () => { q<HTMLButtonElement>('[aria-label="예시고객사 A 상세"]').click(); });
    await flush();
    await flush();
    const cert = q('[aria-label="파기 확인서"]').textContent!;
    expect(cert).toContain('총 120건');
    expect(cert).toContain('employee');
    expect(cert).toContain('백업 보관기간');
    expect(cert).toContain('주민번호 키 파기');
    expect(Array.from(q('[aria-label="해지와 데이터 파기"]').querySelectorAll('button'))
      .some((b) => b.textContent === '내보내기 파일 만들기')).toBe(false);
  });
});
