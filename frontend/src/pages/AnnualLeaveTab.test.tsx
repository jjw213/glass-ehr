import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockAnnualLeaveLedgerApi, syncReasons, syncStatusBadge } from '../api/annualLeaveLedger';
import { createMockAttendanceCodeApi } from '../api/attendanceCodes';
import { createMockLeaveGrantApi } from '../api/leaveGrants';
import { createMockOrgApi } from '../api/org';
import { basisText } from './AnnualLeaveTab';
import { LeaveGrantManager } from './LeaveGrantsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
function pick(el: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('change', { bubbles: true }));
}
const buttonByText = (host: Element, text: string) =>
  [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);

describe('연차 반영 결과 문구', () => {
  const base = { status: 'DONE' as const, conflictCount: 0 };
  it('실패·보류·불일치·입사 전·반영함 순으로 배지를 정한다', () => {
    expect(syncStatusBadge({ ...base, status: 'FAILED' }).text).toBe('실패');
    expect(syncStatusBadge({ ...base, status: 'UNRESOLVED' }).text).toBe('보류');
    expect(syncStatusBadge({ ...base, conflictCount: 2 }).text).toBe('불일치 2건');
    expect(syncStatusBadge({ ...base, status: 'SKIPPED' }).text).toBe('입사 전');
    expect(syncStatusBadge(base).text).toBe('반영함');
  });
  it('사유는 실패 사유 또는 보류 사유·불일치 내용이다', () => {
    const r = { empId: 1, empNo: 'E1', empName: 'A', runDate: '2026-12-23', updatedBy: 'BATCH', updatedAt: '', failureReason: null,
      status: 'DONE' as const, unresolved: ['보류 이유'], conflictCount: 1, conflicts: ['불일치 내용'] };
    expect(syncReasons(r)).toEqual(['보류 이유', '불일치 내용']);
    expect(syncReasons({ ...r, status: 'FAILED', failureReason: '입사일이 없어요' })).toEqual(['입사일이 없어요']);
  });
  it('산정 기준은 원장 행 순서대로, 바뀐 경우 화살표로 보여 준다', () => {
    expect(basisText([])).toContain('몰라요');
    expect(basisText([{ leaveBasis: 'HIRE_DATE' }, { leaveBasis: 'HIRE_DATE' }])).toBe('입사일 기준');
    expect(basisText([{ leaveBasis: 'HIRE_DATE' }, { leaveBasis: 'FISCAL_YEAR' }])).toBe('입사일 기준 → 회계연도 기준');
  });
});

describe('LeaveGrantManager 연차 탭', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(opts: Parameters<typeof createMockAnnualLeaveLedgerApi>[0] = {}, canWrite = true) {
    const annualApi = createMockAnnualLeaveLedgerApi(opts);
    const realSync = annualApi.sync.bind(annualApi);
    const sync = vi.spyOn(annualApi, 'sync');
    const toast = vi.fn();
    await act(async () => {
      root.render(<LeaveGrantManager api={createMockLeaveGrantApi()} codeApi={createMockAttendanceCodeApi()} toast={toast} today="2026-12-24"
        orgApi={createMockOrgApi()} annualApi={annualApi} canWrite={canWrite} />);
    });
    await flush();
    await click([...host.querySelectorAll('[role="tab"]')].find((t) => t.textContent === '연차')!);
    return { toast, sync, realSync };
  }
  const click = async (b: Element) => { await act(async () => { (b as HTMLElement).click(); }); await flush(); await flush(); };
  const names = () => [...host.querySelectorAll('table[aria-label="연차 반영 결과"] tbody .table__main')].map((c) => c.textContent);
  const modal = () => document.querySelector('.modal')!;

  it('기본으로 보류·불일치·실패만 사유와 함께 보여 주고 직접 수정할 수 없다는 안내를 띄운다', async () => {
    await mount();
    expect(names()).toEqual(['이샘플', '박가짜', '최데모']);
    const text = host.textContent!;
    expect(text).toContain('출근율 계산에 필요한 근태 마감이 없어요');
    expect(text).toContain('원장 15일, 재계산 16일');
    expect(text).toContain('입사일이 없어요');
    expect(text).toContain('여기서 일수를 고칠 수 없어요');
    expect(text).toContain('회사 휴가로 부여');
  });

  it('상태 필터: 전체를 골라도 처리할 직원이 먼저, 보류만 고르면 보류만', async () => {
    await mount();
    await act(async () => pick(host.querySelector<HTMLSelectElement>('[aria-label="반영 상태"]')!, 'ALL'));
    await flush();
    expect(names()).toEqual(['이샘플', '박가짜', '최데모', '김예시']);
    await act(async () => pick(host.querySelector<HTMLSelectElement>('[aria-label="반영 상태"]')!, 'UNRESOLVED'));
    await flush();
    expect(names()).toEqual(['이샘플']);
  });

  it('직원을 고르면 발생분별 발생·사용·소멸·잔여, 원장 행 시간순, 산정 기준을 보여 준다', async () => {
    await mount();
    await act(async () => pick(host.querySelector<HTMLSelectElement>('[aria-label="반영 상태"]')!, 'ALL'));
    await flush();
    await click(host.querySelector('[aria-label="김예시 연차 원장 보기"]')!);
    const m = modal();
    expect(m.textContent).toContain('김예시(E0001) 연차 원장');
    expect(m.querySelector('[aria-label="연차 산정 기준"]')!.textContent).toContain('회계연도 기준');
    const accrual = [...m.querySelectorAll('table[aria-label="연차 발생분별 잔여"] tbody td')].map((c) => c.textContent);
    expect(accrual).toEqual(['2026-01-01', '연 단위', '2026-12-31', '15', '1.5', '0', '13.5']);
    const dates = [...m.querySelectorAll('table[aria-label="연차 원장 기록"] tbody .table__main')].map((c) => c.textContent);
    expect(dates).toEqual(['2026-01-01', '2026-03-05']);
    expect(m.textContent).toContain('근로기준법 제60조 제1항');
  });

  it('오른쪽 다시 반영 버튼으로 한 사원만 다시 반영하고 결과를 바로 보여 준다', async () => {
    const { toast, sync } = await mount({ syncOutcome: { 2: { status: 'DONE', unresolved: [] } } });
    await click(host.querySelector('[aria-label="이샘플 연차 원장 보기"]')!);
    expect(modal().textContent).toContain('출근율 계산에 필요한 근태 마감이 없어요');
    const group = modal().querySelector('[aria-label="연차 원장 동작"]')!;
    expect(group.className).toContain('actions');
    await click(buttonByText(group, '다시 반영')!);
    expect(sync).toHaveBeenCalledWith(2);
    expect(toast).toHaveBeenCalledWith('이샘플 연차를 다시 반영했어요: 반영함');
    const result = modal().querySelector('[aria-label="마지막 반영 결과"]')!;
    expect(result.textContent).toContain('방금 다시 반영한 결과');
    expect(result.textContent).toContain('반영함');
    expect(result.textContent).toContain('2026-12-24');
    expect(names()).toEqual(['박가짜', '최데모']);
  });

  it('다시 반영 중에 창을 닫고 다른 사원을 열면 늦게 온 응답이 그 사원 상세를 덮어쓰지 않는다', async () => {
    const { toast, sync, realSync } = await mount({ syncOutcome: { 2: { status: 'DONE', unresolved: [] } } });
    let release: () => void = () => {};
    sync.mockImplementationOnce((id) => new Promise((res) => { release = () => res(realSync(id)); }));
    await click(host.querySelector('[aria-label="이샘플 연차 원장 보기"]')!);
    await click(buttonByText(modal(), '다시 반영')!);
    await act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); });
    await flush();
    await click(host.querySelector('[aria-label="박가짜 연차 원장 보기"]')!);
    expect(buttonByText(modal(), '다시 반영')!.hasAttribute('disabled')).toBe(false);
    await act(async () => { release(); });
    await flush(); await flush();
    expect(toast).toHaveBeenCalledWith('이샘플 연차를 다시 반영했어요: 반영함');
    expect(modal().textContent).toContain('박가짜');
    expect(modal().textContent).not.toContain('이샘플');
    expect(modal().textContent).not.toContain('방금 다시 반영한 결과');
  });

  it('다시 반영 중에 창을 닫기만 하면 응답이 와도 창이 다시 열리지 않는다', async () => {
    const { sync, realSync } = await mount({ syncOutcome: { 2: { status: 'DONE', unresolved: [] } } });
    let release: () => void = () => {};
    sync.mockImplementationOnce((id) => new Promise((res) => { release = () => res(realSync(id)); }));
    await click(host.querySelector('[aria-label="이샘플 연차 원장 보기"]')!);
    await click(buttonByText(modal(), '다시 반영')!);
    await act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' })); });
    await flush();
    await act(async () => { release(); });
    await flush(); await flush();
    expect(document.querySelector('[role="dialog"][aria-label*="이샘플"]')).toBeNull();
  });

  it('저장 권한이 없으면 다시 반영 버튼을 숨긴다', async () => {
    await mount({}, false);
    await click(host.querySelector('[aria-label="최데모 연차 원장 보기"]')!);
    expect(buttonByText(modal(), '다시 반영')).toBeUndefined();
    expect(modal().textContent).toContain('입사일이 없어요');
  });
});
