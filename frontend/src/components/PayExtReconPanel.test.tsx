import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockPayExtResultApi, isDifferent, type ExtRecon, type PayExtResultApi } from '../api/payExtResults';
import { PayExtReconPanel } from './PayExtReconPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #423 외부 결과 대조 탭. 사원·금액은 모두 가짜 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);

const recon: ExtRecon = {
  runId: 7, tolerance: 10, calculated: true,
  batch: { batchId: 3, runId: 7, fileName: 'ext.csv', empCount: 3, createdBy: 'pay1', createdAt: '2099-03-26T09:00:00' },
  summary: { empCount: 3, diffCount: 1, allowedCount: 1, extOnlyEmps: 1, oursOnlyEmps: 0 },
  items: [{ itemCode: 'BASE', itemName: '기본급', kind: 'PAY', ext: 3000, ours: 2000, diff: 1000, diffCount: 1 }],
  emps: [
    { empId: 1, empNo: 'E1', empName: '가짜일', side: 'BOTH', diffCount: 1 },
    { empId: 3, empNo: 'E3', empName: '가짜삼', side: 'EXT_ONLY', diffCount: 1 },
  ],
  cells: [
    { empId: 1, empNo: 'E1', empName: '가짜일', itemCode: 'MEAL', itemName: '식대', kind: 'PAY', ext: 100, ours: 100, diff: 0, side: 'BOTH', status: 'SAME' },
    { empId: 1, empNo: 'E1', empName: '가짜일', itemCode: 'SYS.INCOME_TAX', itemName: '소득세', kind: 'DEDUCT', ext: 510, ours: 500, diff: 10, side: 'BOTH', status: 'ALLOWED' },
    { empId: 3, empNo: 'E3', empName: '가짜삼', itemCode: 'BASE', itemName: '기본급', kind: 'PAY', ext: 1000, ours: null, diff: 1000, side: 'EXT_ONLY', status: 'DIFF' },
  ],
};

describe('PayExtReconPanel', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it.each(['day', 'night'])('390px %s 부담별로 포함 여부를 모두 선택해야 회차와 금액을 전송한다', async (theme) => {
    host.className = `theme ${theme}`;
    host.style.width = '390px';
    const api = createMockPayExtResultApi();
    api.recon = async () => ({ ...recon, installments: [
      { sourceId: 11, referenceNo: 'TEST', empId: 1, insurance: 'HEALTH', payer: 'EMPLOYEE', installmentNo: 1, amount: -1200 },
      { sourceId: 12, referenceNo: 'TEST', empId: 1, insurance: 'HEALTH', payer: 'EMPLOYER', installmentNo: 1, amount: -1300 },
    ] });
    const onApply = vi.fn();
    await act(async () => { root.render(<PayExtReconPanel api={api} runId={7} canWrite toast={() => {}} mode="EXTERNAL" onApply={onApply} />); });
    await flush();
    const apply = button(host, '선택한 묶음 반영')!;
    const selects = host.querySelectorAll<HTMLSelectElement>('select[aria-label$="포함 여부"]');
    expect(host.querySelector('.table-wrap .table--cards[aria-label="외부 보험 정산 회차"] .num')?.textContent).toBe('-1,200원');
    expect(apply.disabled).toBe(true);
    const choose = (index: number, value: string) => act(() => {
      selects[index].value = value;
      selects[index].dispatchEvent(new Event('change', { bubbles: true }));
    });
    choose(0, 'yes');
    expect(apply.disabled).toBe(true);
    choose(1, 'no');
    await act(async () => { apply.click(); });
    expect(onApply).toHaveBeenCalledWith('EXTERNAL', 3, [
      { sourceId: 11, installmentNo: 1, amount: -1200, included: true },
      { sourceId: 12, installmentNo: 1, amount: -1300, included: false },
    ]);
    await act(async () => { button(host, '새로 고침')!.click(); });
    expect(apply.disabled).toBe(true);
  });

  it('차이 있는 것만 보기가 기본이고 허용 칸은 숨기지 않으며 한쪽에만 있는 사원을 표시한다', async () => {
    const api: PayExtResultApi = { ...createMockPayExtResultApi(), recon: async () => structuredClone(recon) };
    await act(async () => { root.render(<PayExtReconPanel api={api} runId={7} canWrite toast={() => {}} />); });
    await flush();
    const table = host.querySelector('table[aria-label="사원·항목별 대조"]')!;
    expect(table.textContent).toContain('허용');
    expect(table.textContent).toContain('외부에만 있음');
    expect(table.textContent).not.toContain('식대');
    expect(host.querySelector('[aria-label="한쪽에만 있는 사원"]')?.textContent).toContain('가짜삼');
    expect(host.querySelector('table[aria-label="항목별 차이 합계"]')?.textContent).toContain('+1,000');
    expect(host.textContent).toContain('허용 오차 10원');

    const toggle = host.querySelector('input[aria-label="차이 있는 것만 보기"], button[aria-label="차이 있는 것만 보기"], [role="switch"]') as HTMLElement;
    await act(async () => { toggle.click(); });
    expect(host.querySelector('table[aria-label="사원·항목별 대조"]')?.textContent).toContain('식대');
  });

  it('매핑 안 된 항목이 있으면 저장할 수 없고 매핑하면 저장한다', async () => {
    const api = createMockPayExtResultApi();
    const upload = vi.spyOn(api, 'upload');
    const toast = vi.fn();
    await act(async () => { root.render(<PayExtReconPanel api={api} runId={7} canWrite toast={toast} />); });
    await flush();
    const input = host.querySelector('input[type="file"]') as HTMLInputElement;
    const file = new File(['사번,기본급,식대\r\n'], 'ext.csv', { type: 'text/csv' });
    Object.defineProperty(input, 'files', { value: [file] });
    await act(async () => { input.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    expect(host.querySelector('[aria-label="매핑 안 된 항목"]')?.textContent).toContain('식대');
    expect(button(host, '저장')?.disabled).toBe(true);

    const select = host.querySelector('select[aria-label="식대 매핑"]') as HTMLSelectElement;
    await act(async () => { select.value = 'MEAL'; select.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    expect(button(host, '저장')?.disabled).toBe(false);
    await act(async () => { button(host, '저장')!.click(); });
    await flush();
    expect(upload).toHaveBeenCalledWith(7, file);
    expect(toast).toHaveBeenCalledWith('외부 결과를 새 묶음으로 저장했어요');
    expect(host.querySelector('table[aria-label="사원·항목별 대조"]')?.textContent).toContain('라마바');
  });

  it('읽기 권한만 있으면 올리기를 보이지 않는다', async () => {
    await act(async () => { root.render(<PayExtReconPanel api={createMockPayExtResultApi()} runId={7} canWrite={false} toast={() => {}} />); });
    await flush();
    expect(host.querySelector('input[type="file"]')).toBeNull();
    expect(host.textContent).toContain('이 차수에 올린 외부 결과가 없어요');
  });

  it('isDifferent 는 같은 금액이라도 한쪽에만 있으면 넣는다', () => {
    expect(isDifferent({ status: 'SAME', side: 'BOTH' })).toBe(false);
    expect(isDifferent({ status: 'SAME', side: 'OURS_ONLY' })).toBe(true);
    expect(isDifferent({ status: 'ALLOWED', side: 'BOTH' })).toBe(true);
  });
});
