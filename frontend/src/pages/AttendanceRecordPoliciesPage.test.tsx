import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  SCHEDULE_NOTICE, createMockRecordPolicyApi, httpRecordPolicyApi, validatePolicy, type PolicyCoverageResult, type PolicyRequest,
} from '../api/attendanceRecordPolicies';
import { canManageRecordPolicies, navGroupsFor } from '../nav';
import { RecordPolicyManager } from './AttendanceRecordPoliciesPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

const req = (p: Partial<PolicyRequest> = {}): PolicyRequest => ({
  name: '현장직', priority: 1, target: null, recordMode: 'PUNCH', missingPunch: 'ABSENT', lateAuto: false, lateGraceMinutes: 0,
  earlyLeaveAuto: false, earlyLeaveGraceMinutes: 0, mobileGps: false, active: true, effectiveFrom: '2027-01-01', changeReason: null, ...p,
});

describe('근태 실적 기준 메뉴', () => {
  it('전용 권한이 있을 때만 시스템관리 아래에 보인다', () => {
    expect(canManageRecordPolicies(['ATTENDANCE_RECORD_POLICY_ADMIN'])).toBe(true);
    expect(canManageRecordPolicies(['EMP_WRITE'])).toBe(false);
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'system')?.items.map((n) => n.id) ?? [];
    expect(items(['ATTENDANCE_RECORD_POLICY_ADMIN'])).toContain('attendanceRecordPolicies');
    expect(items(['EMP_WRITE'])).not.toContain('attendanceRecordPolicies');
  });
});

describe('validatePolicy', () => {
  it('마감된 달 이전 시작일·방식별 항목·우선순위·기본 정책 규칙', () => {
    expect(validatePolicy(req({ effectiveFrom: '2026-11-30' }), false, '2026-12-01')).toContain('2026-12-01 이후');
    expect(validatePolicy(req({ effectiveFrom: '2026-12-01' }), false, '2026-12-01')).toBeNull();
    expect(validatePolicy(req({ missingPunch: null }), false, null)).toContain('미타각');
    expect(validatePolicy(req({ recordMode: 'SCHEDULE' }), false, null)).toContain('간주 정책');
    expect(validatePolicy(req({ lateAuto: true, lateGraceMinutes: 241 }), false, null)).toContain('0~240');
    expect(validatePolicy(req({ priority: null }), false, null)).toContain('우선순위');
    expect(validatePolicy(req(), true, null)).toContain('기본 정책');
    expect(validatePolicy(req({ priority: null, active: false }), true, null)).toContain('끌 수 없');
    expect(validatePolicy(req({ priority: null }), true, null)).toBeNull();
  });
});

describe('httpRecordPolicyApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('법인 코드를 보내지 않고 변경은 새 행(versions)으로 보낸다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpRecordPolicyApi.change(3, req());
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('/api/attendance/record-policies/3/versions');
    expect(init.method).toBe('POST');
    expect(JSON.parse(String(init.body))).not.toHaveProperty('enterCd');
    await httpRecordPolicyApi.applied(5, '2026-12-01');
    expect((fetchMock.mock.calls[1] as unknown as [string])[0]).toBe('/api/attendance/record-policies/applied?empId=5&date=2026-12-01');
  });
});

describe('createMockRecordPolicyApi', () => {
  it('우선순위가 앞선 정책을 쓰고, 끄면 기본 정책으로 돌아간다', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11');
    expect((await api.applied(7)).defaultPolicy).toBe(true);
    const a = await api.create(req({ name: '뒤', priority: 20, effectiveFrom: '2026-12-01' }));
    const b = await api.create(req({ name: '앞', priority: 10, recordMode: 'SCHEDULE', missingPunch: null, effectiveFrom: '2026-12-01' }));
    expect((await api.applied(7)).policyId).toBe(b.policyId);
    await api.change(b.policyId, req({ name: '앞', priority: 10, active: false, effectiveFrom: '2026-12-11' }));
    expect((await api.applied(7)).policyId).toBe(a.policyId);
    expect((await api.applied(7, '2026-12-10')).policyId).toBe(b.policyId);
    await expect(api.change(b.policyId, req({ effectiveFrom: '2026-12-11' }))).rejects.toMatchObject({ status: 409 });
  });
});

describe('RecordPolicyManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('기본 정책을 보이고, 간주 방식 안내 문구를 보이며, 마감 달 이전 시작일은 막는다', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11', '2026-12-01');
    const toast = vi.fn();
    await act(async () => { root.render(<RecordPolicyManager api={api} toast={toast} />); });
    await flush();
    expect(host.querySelector('table[aria-label="정책"]')!.textContent).toContain('기본 정책');
    expect(host.textContent).toContain('2026-12-01 이후로만');

    const newBtn = [...host.querySelectorAll('button')].find((b) => b.textContent?.includes('새 정책'))!;
    await act(async () => { newBtn.click(); });
    expect(document.body.textContent).toContain(SCHEDULE_NOTICE);

    const q = (label: string) => document.querySelector(`[aria-label="${label}"]`) as HTMLInputElement;
    await act(async () => { type(q('정책명'), '사무직'); type(q('적용 시작일'), '2026-11-30'); });
    const form = document.querySelector('form.form:not(.btn-row)') as HTMLFormElement;
    await act(async () => { form.requestSubmit(); });
    expect(document.querySelector('[role="alert"]')!.textContent).toContain('2026-12-01 이후');

    await act(async () => { type(q('적용 시작일'), '2026-12-01'); });
    await act(async () => { form.requestSubmit(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('사무직 정책을 저장했어요');
    expect(host.querySelector('table[aria-label="정책"]')!.textContent).toContain('사무직');
  });

  it('직원별 적용 결과에는 기준일에 적용된 버전의 정책명을 표시한다', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11');
    const policy = await api.create(req({ name: '과거 정책명', effectiveFrom: '2026-01-01' }));
    await api.change(policy.policyId, req({ name: '미래 정책명', effectiveFrom: '2027-01-01' }));
    const toast = vi.fn();
    await act(async () => { root.render(<RecordPolicyManager api={api} toast={toast} />); });
    await flush();

    const q = (label: string) => host.querySelector(`[aria-label="${label}"]`) as HTMLInputElement;
    await act(async () => { type(q('사원 ID'), '7'); type(q('기준일'), '2026-06-01'); });
    await act(async () => { (q('사원 ID').closest('form') as HTMLFormElement).requestSubmit(); });
    await flush();

    const result = host.querySelector('[role="status"]')!.textContent;
    expect(result).toContain('과거 정책명');
    expect(result).not.toContain('미래 정책명');
  });
  it('정책별 적용 인원과 겹치는 사원을 보이고, 저장 전 미리보기로 바뀔 인원을 보여 준다', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11');
    const factory = await api.create(req({ name: '공장', priority: 10, effectiveFrom: '2026-01-01' }));
    const now: PolicyCoverageResult = {
      date: '2026-12-11', employees: 4, uncovered: 0, warnings: [],
      policies: [
        { policyId: factory.policyId, name: '공장', defaultPolicy: false, priority: 10, draft: false, matched: 2, applied: 2, shadowedCount: 0, shadowed: [] },
        { policyId: 1, name: '기본 정책', defaultPolicy: true, priority: null, draft: false, matched: 4, applied: 2, shadowedCount: 0, shadowed: [] },
      ],
    };
    const draft: PolicyCoverageResult = {
      ...now, warnings: ['우선순위 10은(는) \'공장\' 정책이 이미 쓰고 있어요'],
      policies: [
        { policyId: factory.policyId, name: '공장', defaultPolicy: false, priority: 10, draft: false, matched: 2, applied: 2, shadowedCount: 0, shadowed: [] },
        { policyId: null, name: '본사', defaultPolicy: false, priority: 10, draft: true, matched: 3, applied: 1, shadowedCount: 2,
          shadowed: [{ empId: 2, empNo: 'E002', name: '예시사원02', policyId: factory.policyId, policyName: '공장' }] },
        { policyId: 1, name: '기본 정책', defaultPolicy: true, priority: null, draft: false, matched: 4, applied: 1, shadowedCount: 0, shadowed: [] },
      ],
    };
    const coverage = vi.fn(async (r?: { draft?: PolicyRequest }) => (r?.draft ? draft : now));
    const toast = vi.fn();
    await act(async () => { root.render(<RecordPolicyManager api={{ ...api, coverage }} toast={toast} />); });
    await flush();
    expect(host.querySelector('table[aria-label="정책"]')!.textContent).toContain('2명');
    expect(host.textContent).toContain('겹치는 사원이 없어요');

    const newBtn = [...host.querySelectorAll('button')].find((b) => b.textContent?.includes('새 정책'))!;
    await act(async () => { newBtn.click(); });
    const q = (label: string) => document.querySelector(`[aria-label="${label}"]`) as HTMLInputElement;
    await act(async () => { type(q('정책명'), '본사'); });
    const previewBtn = [...document.querySelectorAll('button')].find((b) => b.textContent?.includes('저장 전 적용 인원 미리보기'))!;
    await act(async () => { previewBtn.click(); });
    await flush();
    expect(coverage).toHaveBeenLastCalledWith(expect.objectContaining({
      policyId: null, defaultPolicy: false, draft: expect.objectContaining({ name: '본사' }),
    }));
    const status = document.querySelector('.record-preview [role="status"]')!.textContent;
    expect(status).toContain('이미 쓰고 있어요');
    expect(status).toContain('1명');
    expect(status).toContain('기본 정책 2명 → 1명');
    expect(status).toContain('예시사원02(E002) → 공장');
  });

  const btn = (text: string) => [...document.querySelectorAll('button')].find((b) => b.textContent?.trim() === text || b.getAttribute('aria-label') === text)!;

  it('적용 전 정책은 삭제 버튼으로 지우고, 적용된 정책은 종료 버튼만 보인다 (#310)', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11');
    await api.create(req({ name: '미래', effectiveFrom: '2027-01-01' }));
    const toast = vi.fn();
    await act(async () => { root.render(<RecordPolicyManager api={api} toast={toast} />); });
    await flush();
    expect(btn('기본 정책 종료')).toBeTruthy();
    expect(btn('기본 정책 삭제')).toBeUndefined();
    await act(async () => { btn('미래 삭제').click(); });
    expect(document.body.textContent).toContain('완전히 지워요');
    const submitBtn = [...document.querySelectorAll('button[type="submit"]')].find((b) => b.textContent === '삭제')!;
    await act(async () => { submitBtn.closest('form')!.requestSubmit(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('미래 정책을 삭제했어요');
    expect(host.querySelector('table[aria-label="정책"]')!.textContent).not.toContain('미래');
  });

  it('기본 정책 종료가 막히면 이유와 안 걸리는 사원 명단을 보인다 (#310)', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11');
    const endCheck = vi.fn(async () => ({
      date: '2027-01-01', policyId: 1, defaultPolicy: true, allowed: false, message: '남은 정책 어디에도 안 걸리는 재직 사원이 있어요',
      uncovered: { date: '2027-01-01', count: 51, people: [{ empId: 9, empNo: 'E009', name: '예시사원09', deptName: '예시부서' }] },
    }));
    const end = vi.fn(api.end);
    const toast = vi.fn();
    await act(async () => { root.render(<RecordPolicyManager api={{ ...api, endCheck, end }} toast={toast} />); });
    await flush();
    await act(async () => { btn('기본 정책 종료').click(); });
    await act(async () => { type(document.querySelector('[aria-label="종료일"]') as HTMLInputElement, '2027-01-01'); });
    await act(async () => { (document.querySelector('[aria-label="종료일"]')!.closest('form') as HTMLFormElement).requestSubmit(); });
    await flush();
    expect(endCheck).toHaveBeenCalledWith(1, '2027-01-01');
    expect(end).not.toHaveBeenCalled();
    expect(document.querySelector('[role="alert"]')!.textContent).toContain('안 걸리는 재직 사원');
    const list = document.querySelector('[aria-label="정책이 없는 사원"]')!.textContent;
    expect(list).toContain('E009 예시사원09');
    expect(list).toContain('예시부서');
    expect(list).toContain('외 50명');
  });

  it('기본 정책이 없으면 정책 없는 사원 경고와 기본 정책 만들기 버튼을 보인다 (#310)', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11');
    const list = async () => ({ ...(await api.list()), hasDefault: false });
    const uncovered = async () => ({ date: '2026-12-11', count: 2, people: [{ empId: 3, empNo: 'E003', name: '예시사원03', deptName: null }] });
    const coverage = vi.fn(async () => ({
      date: '2026-12-11', employees: 0, uncovered: 0, policies: [], warnings: [],
    }));
    await act(async () => { root.render(<RecordPolicyManager api={{ ...api, list, uncovered, coverage }} toast={vi.fn()} />); });
    await flush();
    expect(host.textContent).toContain('정책이 없는 사원 2명');
    expect(host.querySelector('[aria-label="정책이 없는 사원"]')!.textContent).toContain('E003 예시사원03');
    await act(async () => { btn('기본 정책 만들기').click(); });
    await act(async () => { btn('저장 전 적용 인원 미리보기').click(); });
    await flush();
    expect(coverage).toHaveBeenLastCalledWith(expect.objectContaining({ policyId: null, defaultPolicy: true }));
  });
});

describe('createMockRecordPolicyApi 종료·삭제 (#310)', () => {
  it('종료일부터 적용 안 하고, 정책 하나면 기본 정책은 못 끝내며, 기본 정책이 없으면 다시 만든다', async () => {
    const api = createMockRecordPolicyApi(() => '2026-12-11', '2026-12-01');
    await expect(api.end(1, '2027-01-01', null)).rejects.toMatchObject({ status: 409 });
    const all = await api.create(req({ name: '전체', priority: 5, effectiveFrom: '2026-12-01' }));
    await expect(api.end(all.policyId, '2026-11-30', null)).rejects.toMatchObject({ status: 400 });
    await expect(api.remove(all.policyId)).rejects.toMatchObject({ status: 409 });
    await api.end(1, '2027-01-01', '정리');
    expect((await api.list()).hasDefault).toBe(false);
    await api.end(all.policyId, '2027-02-01', null);
    expect((await api.applied(7, '2027-01-31')).policyId).toBe(all.policyId);
    const none = await api.applied(7, '2027-02-01');
    expect(none.policyId).toBeNull();
    expect(none.version).toBeNull();
    const d = await api.createDefault(req({ name: '새 기본', priority: null, effectiveFrom: '2027-01-01' }));
    expect((await api.applied(7, '2027-02-01')).policyId).toBe(d.policyId);
    await expect(api.createDefault(req({ priority: null }))).rejects.toMatchObject({ status: 409 });
  });
});

