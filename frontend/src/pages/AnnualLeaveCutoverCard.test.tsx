import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockAnnualLeaveLedgerApi, parseOpeningPaste } from '../api/annualLeaveLedger';
import type { EmployeeSearchApi } from '../api/employeeSearch';
import { AnnualLeaveCutoverCard } from './AnnualLeaveCutoverCard';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
function type(el: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
const button = (root: ParentNode, text: string) =>
  [...root.querySelectorAll('button')].find((b) => b.textContent?.trim() === text) as HTMLButtonElement | undefined;
const fieldOf = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector<HTMLInputElement>('input, textarea')!;

describe('잔여 연차 붙여 넣기 해석', () => {
  it('탭·쉼표로 나눈 줄을 읽고 머리글과 빈 줄은 건너뛴다', () => {
    const r = parseOpeningPaste('사번\t잔여\t기한\nS01\t7.5\t2026-12-31\t이전 시스템\n\nS02,12\n');
    expect(r.errors).toEqual([]);
    expect(r.rows).toEqual([
      { empNo: 'S01', days: '7.5', lastUsableDate: '2026-12-31', note: '이전 시스템' },
      { empNo: 'S02', days: '12', lastUsableDate: null, note: null },
    ]);
  });
  it('일수가 없거나 기한 형식이 틀린 줄은 줄 번호와 함께 알린다', () => {
    const r = parseOpeningPaste('S01\nS02\t3\t2026/12/31');
    expect(r.rows).toEqual([]);
    expect(r.errors[0]).toContain('1번째 줄');
    expect(r.errors[1]).toContain('2번째 줄');
  });
});

describe('도입 전 연차 카드', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const employees = [
    { empId: 1, empNo: 'S01', empName: '예시사원01', hireDate: '2018-01-02' },
    { empId: 2, empNo: 'S02', empName: '예시사원02', hireDate: '2018-03-02' },
    { empId: 3, empNo: 'S03', empName: '새사원', hireDate: '2026-02-01' },
  ];
  const empSearch: EmployeeSearchApi = {
    search: vi.fn(async ({ q }: { q?: string }) => {
      const items = employees.filter((e) => !q || e.empNo.includes(q) || e.empName.includes(q)).map((e) => ({
        empId: e.empId, empNo: e.empNo, name: e.empName, deptId: null, deptName: '인사팀', jobGradeCode: null, hireDate: e.hireDate, retireDate: null,
      }));
      return { items, total: items.length, page: 0, size: 8 };
    }),
    byIds: vi.fn(async () => []),
  };
  async function mount(opts: Parameters<typeof createMockAnnualLeaveLedgerApi>[0] = {}, canWrite = true) {
    const api = createMockAnnualLeaveLedgerApi({ employees, ...opts });
    const toast = vi.fn();
    const onChanged = vi.fn();
    await act(async () => { root.render(<AnnualLeaveCutoverCard api={api} toast={toast} canWrite={canWrite} onChanged={onChanged} empSearch={empSearch} />); });
    await flush();
    return { api, toast, onChanged };
  }
  const click = async (b: HTMLElement) => { await act(async () => { b.click(); }); await flush(); await flush(); };

  it('시작일이 없으면 근태 시작일이 기본이고, 정하면 저장한다', async () => {
    const { api, onChanged } = await mount();
    expect(host.querySelector('[aria-label="연차 자동 계산 시작일"]')!.textContent).toContain('2026-01-01');
    expect(host.textContent).toContain('근태 사용 시작일');
    await act(async () => { type(host.querySelector<HTMLInputElement>('input[aria-label="연차 자동 계산 시작일"]')!, '2025-07-01'); });
    await click(button(host, '시작일 저장')!);
    expect((await api.cutover()).cutoverDate).toBe('2025-07-01');
    expect(host.textContent).toContain('회사가 정한 날');
    expect(onChanged).toHaveBeenCalled();
  });

  it('시작일이 아예 없으면 도입 전 입사자는 연차가 안 생긴다고 알린다', async () => {
    await mount({ cutover: { moduleStartDate: null } });
    expect(host.textContent).toContain('정하지 않음');
    expect(host.querySelector('[role="note"]')!.textContent).toContain('연차가 만들어지지 않아요');
    expect(host.querySelector('form[aria-label="잔여 연차 넣기"]')).toBeNull();
  });

  it('한 사람씩 넣으면 목록에 보이고 시작일은 잠긴다', async () => {
    const { api, toast } = await mount();
    const form = host.querySelector('form[aria-label="잔여 연차 넣기"]')!;
    await act(async () => { type(fieldOf(form, '사번'), 'S01'); type(fieldOf(form, '잔여 일수'), '7.5'); });
    await click(button(form, '넣기')!);
    expect(toast).toHaveBeenCalledWith('예시사원01 도입 시점 잔여 연차 7.5일을 넣었어요');
    const rows = [...host.querySelectorAll('table[aria-label="도입 시점 잔여 연차"] tbody tr')];
    expect(rows).toHaveLength(1);
    expect(rows[0].textContent).toContain('2026-12-31');
    expect(host.querySelector<HTMLInputElement>('input[aria-label="연차 자동 계산 시작일"]')!.disabled).toBe(true);
    expect(host.textContent).toContain('시작일을 바꿀 수 없어요');
    await expect(api.saveCutover('2025-01-01')).rejects.toThrow('시작일을 바꿀 수 없어요');
  });

  it('사번 칸에 이름 일부를 치면 사원 후보가 뜨고 고르면 사번이 들어간다', async () => {
    vi.useFakeTimers({ shouldAdvanceTime: true });
    try {
      await mount();
      const form = host.querySelector('form[aria-label="잔여 연차 넣기"]')!;
      const input = fieldOf(form, '사번');
      await act(async () => { input.focus(); type(input, '예시'); });
      await act(async () => { vi.advanceTimersByTime(300); });
      await flush();
      const opts = [...form.querySelectorAll('[role="option"]')];
      expect(opts.map((o) => o.textContent)).toEqual([expect.stringContaining('예시사원01'), expect.stringContaining('예시사원02')]);
      await act(async () => { opts[1].dispatchEvent(new MouseEvent('mousedown', { bubbles: true, cancelable: true })); });
      expect(input.value).toBe('S02');
      expect(form.querySelector('[role="listbox"]')).toBeNull();
    } finally {
      vi.useRealTimers();
    }
  });

  it('시작일 뒤 입사자는 넣지 못하고 사유를 보여 준다', async () => {
    await mount();
    const form = host.querySelector('form[aria-label="잔여 연차 넣기"]')!;
    await act(async () => { type(fieldOf(form, '사번'), 'S03'); type(fieldOf(form, '잔여 일수'), '3'); });
    await click(button(form, '넣기')!);
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('시작일 뒤에 입사');
  });

  it('엑셀에서 붙여 넣으면 사람마다 결과를 보여 준다', async () => {
    const { toast } = await mount();
    await click(button(host, '엑셀에서 붙여 넣기')!);
    const modal = document.querySelector('.modal')!;
    await act(async () => { type(modal.querySelector('textarea')!, 'S01\t15\nS99\t3\nS02\t11/6\t2027-03-31'); });
    await click(button(modal, '넣기')!);
    const result = modal.querySelector('[aria-label="붙여 넣기 결과"]')!.textContent!;
    expect(result).toContain('S99 — 사번이 없어요');
    expect(toast).toHaveBeenCalledWith('잔여 연차 2명을 넣었어요 · 실패 1명');
    expect(host.querySelectorAll('table[aria-label="도입 시점 잔여 연차"] tbody tr')).toHaveLength(2);
  });

  it('사용 기록이 없는 행만 지울 수 있다', async () => {
    await mount({ openings: [
      { empId: 1, empNo: 'S01', empName: '예시사원01', days: '15/2', grantDate: '2025-12-31', lastUsableDate: '2026-12-31',
        note: null, createdBy: 'hr', createdAt: null, deletable: true },
      { empId: 2, empNo: 'S02', empName: '예시사원02', days: '3', grantDate: '2025-12-31', lastUsableDate: '2026-12-31',
        note: null, createdBy: 'hr', createdAt: null, deletable: false },
    ] });
    expect(host.textContent).toContain('사용 기록 있음');
    await click(host.querySelector<HTMLButtonElement>('[aria-label="예시사원01 잔여 연차 지우기"]')!);
    const modal = document.querySelector('.modal')!;
    expect(modal.textContent).toContain('7.5일을 지울까요');
    await click(button(modal, '지우기')!);
    expect(host.querySelectorAll('table[aria-label="도입 시점 잔여 연차"] tbody tr')).toHaveLength(1);
  });

  it('보기 권한만 있으면 넣기·시작일 저장·지우기를 숨긴다', async () => {
    await mount({}, false);
    expect(button(host, '시작일 저장')).toBeUndefined();
    expect(host.querySelector('form[aria-label="잔여 연차 넣기"]')).toBeNull();
  });
});
