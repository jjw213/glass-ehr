import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockRecordPolicyApi, validatePolicy, type PolicyRequest } from '../api/attendanceRecordPolicies';
import { createMockWorkSummaryBatchApi, httpWorkSummaryBatchApi, validateTimes } from '../api/workSummaryBatch';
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

describe('근무 집계 배치 규칙 (#313)', () => {
  it('실행 시각은 1~6개·HH:mm·중복 없음, 타각 즉시 집계는 타각 정책만', () => {
    expect(validateTimes([])).toContain('1~6');
    expect(validateTimes(['01:00', '02:00', '03:00', '04:00', '05:00', '06:00', '07:00'])).toContain('1~6');
    expect(validateTimes(['24:00'])).toContain('형식');
    expect(validateTimes(['03:00', '03:00'])).toContain('두 번');
    expect(validateTimes(['03:00', '12:30'])).toBeNull();
    expect(validatePolicy(req({ recordMode: 'SCHEDULE', missingPunch: null, aggregateOnPunch: true }), false, null)).toContain('타각 시 바로');
    expect(validatePolicy(req({ aggregateOnPunch: true }), false, null)).toBeNull();
  });

  it('설정 저장은 법인 코드 없이 PUT 으로 보낸다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpWorkSummaryBatchApi.save(true, ['03:00']);
    const [url, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(url).toBe('/api/attendance/work-summary-batch');
    expect(init.method).toBe('PUT');
    expect(JSON.parse(String(init.body))).toEqual({ enabled: true, times: ['03:00'] });
    vi.unstubAllGlobals();
  });
});

describe('근태 실적 기준 화면의 근무 집계 배치 (#313)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('기본 03:00 을 보이고 시각을 추가·삭제해 저장하며 최근 실행 기록을 보인다', async () => {
    const batch = createMockWorkSummaryBatchApi();
    const save = vi.spyOn(batch, 'save');
    const get = vi.spyOn(batch, 'get').mockResolvedValueOnce({
      setting: { enabled: true, times: ['03:00'], updatedBy: null, updatedAt: null },
      runs: [{ runId: 1, targetDate: '2026-12-22', slot: '03:00', startedAt: '2026-12-23T03:00:05', finishedAt: '2026-12-23T03:01:00',
        targets: 12, processed: 11, failed: 1, skipped: 0, status: 'DONE', message: null }],
    });
    const toast = vi.fn();
    await act(async () => { root.render(<RecordPolicyManager api={createMockRecordPolicyApi(() => '2026-12-23')} batchApi={batch} toast={toast} />); });
    await flush();
    expect(get).toHaveBeenCalled();
    const times = () => [...host.querySelectorAll('ul[aria-label="실행 시각"] li')].map((li) => li.textContent);
    expect(times()).toEqual(['03:00']);
    expect(host.querySelector('table[aria-label="근무 집계 배치 실행 기록"]')!.textContent).toContain('11 · 1 · 0 / 12명');

    const q = (label: string) => host.querySelector(`[aria-label="${label}"]`) as HTMLInputElement;
    const btn = (text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)!;
    await act(async () => { type(q('추가할 실행 시각'), '12:30'); });
    await act(async () => { btn('시각 추가').click(); });
    expect(times()).toEqual(['03:00', '12:30']);
    // 같은 시각은 두 번 넣지 못한다
    await act(async () => { type(q('추가할 실행 시각'), '03:00'); });
    await act(async () => { btn('시각 추가').click(); });
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('두 번');

    await act(async () => { (q('03:00 삭제') as unknown as HTMLButtonElement).click(); });
    await act(async () => { q('근무 집계 배치 사용').click(); });
    await act(async () => { btn('저장').click(); });
    await flush();
    expect(save).toHaveBeenCalledWith(false, ['12:30']);
    expect(toast).toHaveBeenCalledWith('근무 집계 배치 설정을 저장했어요');
  });

  it('정책 창의 타각 시 바로 개인 집계는 타각 방식일 때만 보인다', async () => {
    await act(async () => { root.render(<RecordPolicyManager api={createMockRecordPolicyApi(() => '2026-12-23')} toast={vi.fn()} />); });
    await flush();
    const newBtn = [...host.querySelectorAll('button')].find((b) => b.textContent?.includes('새 정책'))!;
    await act(async () => { newBtn.click(); });
    const box = () => document.querySelector<HTMLButtonElement>('[aria-label="타각 시 바로 개인 집계"]');
    expect(box()).toBeNull();
    const mode = document.querySelector('[aria-label="실적 방식"]') as HTMLSelectElement;
    await act(async () => { mode.value = 'PUNCH'; mode.dispatchEvent(new Event('change', { bubbles: true })); });
    expect(box()).not.toBeNull();
    await act(async () => { box()!.click(); });
    expect(box()!.getAttribute('aria-checked')).toBe('true');
    // 간주로 돌리면 옵션이 꺼지고 숨는다
    await act(async () => { mode.value = 'SCHEDULE'; mode.dispatchEvent(new Event('change', { bubbles: true })); });
    expect(box()).toBeNull();
  });
});
