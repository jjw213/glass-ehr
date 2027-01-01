import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { validateSave } from '../api/payEmpInfo';
import { createMockPaySalaryTableApi, raiseCells, validateVersion, type PaySalaryTableApi } from '../api/paySalaryTables';
import { PaySalaryTables } from './PaySalaryTables';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #513 급여표. 직급·금액은 가짜 값(2099년). */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)!;
function setValue(el: HTMLInputElement | HTMLSelectElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}
const field = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector('input, select') as HTMLInputElement;

describe('급여표 검사·인상', () => {
  it('율 인상은 정수 산술로 맺고, 금액 인상은 더한다', () => {
    const base = [{ jobGradeCode: 'G1', step: 1, amount: 2_345_678 }];
    expect(raiseCells(base, { baseTableId: 1, mode: 'RATE', value: 3.5, unit: 1000, rounding: 'DOWN' })[0].amount).toBe(2_427_000);
    expect(raiseCells(base, { baseTableId: 1, mode: 'RATE', value: 3.5, unit: 1000, rounding: 'HALF_UP' })[0].amount).toBe(2_428_000);
    expect(raiseCells(base, { baseTableId: 1, mode: 'RATE', value: 3.5, unit: 1, rounding: 'DOWN' })[0].amount).toBe(2_427_776);
    expect(raiseCells(base, { baseTableId: 1, mode: 'AMOUNT', value: 50_000, unit: 1, rounding: 'DOWN' })[0].amount).toBe(2_395_678);
  });
  it('인상률은 소수 둘째 자리까지 허용한다', () => {
    const check = (value: number) => validateVersion({
      effectiveFrom: '2099-03-01', note: null, cells: null,
      raise: { baseTableId: 1, mode: 'RATE', value, unit: 1, rounding: 'DOWN' },
    });
    for (const rate of [1.1, 2.3, 4.1, 1.15, -99.99, 1000]) expect(check(rate)).toBeNull();
    for (const rate of [1.111, -0.001, 1e-7, 1000.01]) expect(check(rate)).toContain('인상률');
  });
  it('버전·임금 형식 검사', () => {
    const v = { effectiveFrom: '2099-03-01', note: null, raise: null };
    expect(validateVersion({ ...v, cells: [] })).toContain('하나 이상');
    expect(validateVersion({ ...v, cells: [{ jobGradeCode: 'G1', step: 1, amount: 1 }, { jobGradeCode: 'G1', step: 1, amount: 2 }] })).toContain('두 번');
    expect(validateVersion({ ...v, cells: null, raise: { baseTableId: 1, mode: 'RATE', value: -100, unit: 1, rounding: 'DOWN' } })).toContain('인상률');
    const p = { effectiveFrom: '2099-01-01', effectiveTo: null, wageType: 'MONTHLY' as const, amount: 0, reason: null, sourceRef: null };
    expect(validateSave('wages', { ...p, followTable: true, jobGradeCode: null, step: 1 })).toContain('직급');
    expect(validateSave('wages', { ...p, followTable: true, jobGradeCode: 'G1', step: 0 })).toContain('호봉');
    expect(validateSave('wages', { ...p, amount: 1.5, followTable: true, jobGradeCode: 'G1', step: 3 })).toBeNull();
  });
});

describe('급여표 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: PaySalaryTableApi;
  const toast = vi.fn();

  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
    api = createMockPaySalaryTableApi();
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; toast.mockReset(); });

  it('일괄 인상은 미리보기로 변경 전후를 보고 저장하면 앞 버전이 전날로 닫힌다', async () => {
    await act(async () => { root.render(<PaySalaryTables api={api} today="2099-03-01" toast={toast} canWrite canDelete tabs="급여표" />); });
    await flush();
    expect(host.querySelector('[aria-label="직급·호봉 금액"]')?.textContent).toContain('2,000,000원');
    await act(async () => { button(host, '새 버전').click(); });
    const form = document.querySelector('form[aria-label="급여표 버전 저장"]')!;
    expect((button(form, '저장') as HTMLButtonElement).disabled).toBe(true);
    await act(async () => { setValue(field(form, '인상률'), '5'); });
    await act(async () => { button(form, '미리보기').click(); });
    await flush();
    const diff = document.querySelector('[aria-label="칸 변경 전후"]')!;
    expect(diff.textContent).toContain('2,000,000원');
    expect(diff.textContent).toContain('2,100,000원');
    expect(document.body.textContent).toContain('2099-02-28까지로 닫아요');
    await act(async () => { button(form, '저장').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('새 급여표 버전을 저장했어요');
    const list = host.querySelector('[aria-label="급여표 버전"]')!.textContent!;
    expect(list).toContain('2099-01-01 ~ 2099-02-28');
    expect(list).toContain('2099-03-01 ~');
  });

  it('미리보기 중 인상률을 바꾸면 새 인상률로 다시 확인해야 저장할 수 있다', async () => {
    let release!: () => void;
    const pending = new Promise<void>((resolve) => { release = resolve; });
    const preview = api.preview.bind(api);
    vi.spyOn(api, 'preview').mockImplementationOnce(async (req) => {
      await pending;
      return preview(req);
    });
    await act(async () => { root.render(<PaySalaryTables api={api} today="2099-03-01" toast={toast} canWrite canDelete tabs="급여표" />); });
    await flush();
    await act(async () => { button(host, '새 버전').click(); });
    const form = document.querySelector('form[aria-label="급여표 버전 저장"]')!;
    await act(async () => { setValue(field(form, '인상률'), '5'); });
    await act(async () => { button(form, '미리보기').click(); });
    await act(async () => { setValue(field(form, '인상률'), '10'); });
    await act(async () => { release(); });
    expect(button(form, '미리보기').disabled).toBe(false);
    expect(form.querySelector('[aria-label="칸 변경 전후"]')).toBeNull();
    expect(button(form, '저장').disabled).toBe(true);

    await act(async () => { button(form, '미리보기').click(); });
    expect(form.querySelector('[aria-label="칸 변경 전후"]')?.textContent).toContain('2,200,000원');
    expect(button(form, '저장').disabled).toBe(false);
  });

  it('같은 시작일 버전은 서버 문구로 막는다', async () => {
    await act(async () => { root.render(<PaySalaryTables api={api} today="2099-01-01" toast={toast} canWrite canDelete tabs="급여표" />); });
    await flush();
    await act(async () => { button(host, '새 버전').click(); });
    const form = document.querySelector('form[aria-label="급여표 버전 저장"]')!;
    await act(async () => { setValue(field(form, '인상률'), '5'); });
    await act(async () => { button(form, '미리보기').click(); });
    await flush();
    expect(form.querySelector('[role="alert"]')?.textContent).toContain('겹쳐요');
  });
});
