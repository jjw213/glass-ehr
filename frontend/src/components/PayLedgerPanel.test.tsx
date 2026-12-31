import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockPayRunApi, type LedgerFilter, type PayLedger, type PayRunApi } from '../api/payRuns';
import { PayLedgerPanel } from './PayLedgerPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #420 급여대장 탭. 사원·금액은 모두 가짜 값(2099년, 둥근 숫자). */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text);

const line = (kind: 'PAY' | 'DEDUCT' | 'EMPLOYER', itemCode: string, itemName: string, amount: number, basis: string | null) =>
  ({ kind, itemCode, itemName, amount, quantity: null, basis });
const row = (empId: number, empName: string, deptId: number, deptName: string, base: number) => ({
  empId, empNo: `E${empId}`, empName, siteName: null, deptId, deptName, workDays: 20, workMinutes: null, overtimeMin: null, nightMin: null, holidayMin: null,
  gross: base, deductionTotal: 100, net: base - 100, employerAmount: 50, prevGross: base - 1000, prevNet: null,
  lines: [line('PAY', 'BASE', '기본급', base, base === 1000 ? null : '월 기본급'), line('DEDUCT', 'NP', '국민연금', 100, '기준값 요율'), line('EMPLOYER', 'NP', '국민연금', 50, '기준값 요율')],
});

function ledger(f: LedgerFilter = {}): PayLedger {
  const all = [row(1, '가짜일', 10, '가짜부서', 10000), row(2, '가짜이', 20, '테스트부서', 1000)];
  const rows = all.filter((r) => (f.deptId == null || r.deptId === f.deptId) && (f.empId == null || r.empId === f.empId));
  const gross = rows.reduce((n, r) => n + r.gross, 0);
  return {
    runId: 7, payMonth: '209903', runName: '3월 정기', stage: 'CALCULATED', confirmed: false, confirmNo: null, confirmedAt: null, confirmedBy: null,
    prevRunId: 6, prevPayMonth: '209902',
    columns: [{ kind: 'PAY', itemCode: 'BASE', itemName: '기본급' }, { kind: 'DEDUCT', itemCode: 'NP', itemName: '국민연금' }],
    rows,
    totals: { empCount: rows.length, gross, deduction: rows.length * 100, net: gross - rows.length * 100, employer: rows.length * 50,
      laborCost: gross + rows.length * 50, prevGross: gross - rows.length * 1000, prevNet: null,
      columns: [{ kind: 'PAY', itemCode: 'BASE', itemName: '기본급', amount: gross }, { kind: 'DEDUCT', itemCode: 'NP', itemName: '국민연금', amount: rows.length * 100 }] },
    checks: [
      { code: 'NO_ACCOUNT', level: 'BLOCK', message: '계좌가 없는 사원이 있어요' },
      { code: 'BIG_CHANGE', level: 'WARN', message: '지난달보다 크게 달라요' },
    ],
  } as PayLedger;
}

describe('PayLedgerPanel', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: PayRunApi;
  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    api = { ...createMockPayRunApi(), ledger: vi.fn(async (_id: number, f?: LedgerFilter) => ledger(f)),
      exportLedger: vi.fn(async () => ({ blob: new Blob(['x']), filename: 'pay-ledger-7.csv' })) };
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it.each(['day', 'night'])('390px %s 선택 차수의 제외 사원·항목과 대사 결과를 보고 엑셀로 저장한다', async (theme) => {
    host.className = 'theme ' + theme;
    host.style.width = '390px';
    const save = vi.fn();
    const zero = { gross: 0, deduction: 0, net: 0 };
    const base = { gross: 12000, deduction: 0, net: 12000 };
    const delta = { gross: -12000, deduction: 0, net: -12000 };
    api.ledgerChoices = async () => [{ runId: 4, payMonth: '209902', runSeq: 2, runName: '가짜상여' }];
    api.compareLedger = vi.fn(async () => ({
      current: zero, base, delta, reconciled: true,
      rows: [{ empId: 3, current: null, base: { empNo: 'E3', empName: '가짜삼', deptName: '옛부서', amounts: base },
        delta, items: [{ kind: 'PAY' as const, itemCode: 'OLD', currentName: null, baseName: '옛상여',
          current: null, base: 12000, delta: -12000 }] }],
    }));
    const file = { blob: new Blob(['x']), filename: 'pay-comparison-7-4.xlsx' };
    api.exportComparison = vi.fn(async () => file);
    act(() => root.render(<PayLedgerPanel api={api} runId={7} toast={vi.fn()} save={save} />));
    await flush();
    act(() => button(host, '차수 비교')!.click());
    await flush();
    const select = host.querySelector<HTMLSelectElement>('[aria-label="비교 차수"]')!;
    expect(select.textContent).toContain('가짜상여');
    act(() => { select.value = '4'; select.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    expect(api.compareLedger).toHaveBeenCalledWith(7, 4);
    const table = host.querySelector('.table-wrap .table--scroll')!;
    expect(table.textContent).toContain('가짜삼 · E3 · 옛부서');
    expect(table.textContent).toContain('OLD · 제외');
    expect(table.textContent).toContain('-12,000');
    expect(host.textContent).toContain('대사 일치');
    act(() => button(host, '비교표 엑셀 내려받기')!.click());
    await flush();
    expect(api.exportComparison).toHaveBeenCalledWith(7, 4);
    expect(save).toHaveBeenCalledWith(file);
  });

  it('사원 × 항목 표, 합계·인건비·지난 정기 대비, 막음·경고 점검을 보인다', async () => {
    act(() => root.render(<PayLedgerPanel api={api} runId={7} toast={() => {}} />));
    await flush();
    const table = host.querySelector('[aria-label="급여대장"]')!;
    expect(table.querySelectorAll('tbody tr')).toHaveLength(2);
    expect(table.querySelector('tfoot')!.textContent).toContain('11,000');
    const totals = host.querySelector('[aria-label="급여대장 합계"]')!.textContent!;
    expect(totals).toContain('11,100원'); // 인건비 = 지급 11,000 + 회사 부담 100
    expect(totals).toContain('+2,000');
    const checks = host.querySelector('[aria-label="확정 전 점검"]')!.textContent!;
    expect(checks).toContain('확정 막음');
    expect(checks).toContain('경고');
  });

  it('부서 필터를 서버에 넘기고, 행을 누르면 계산 근거(없으면 근거 없음)를 보인다', async () => {
    act(() => root.render(<PayLedgerPanel api={api} runId={7} toast={() => {}} />));
    await flush();
    const dept = host.querySelector('[aria-label="부서 필터"]') as HTMLSelectElement;
    act(() => {
      Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(dept, '20');
      dept.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await flush();
    expect(api.ledger).toHaveBeenLastCalledWith(7, { deptId: 20 });
    const rows = host.querySelectorAll('[aria-label="급여대장"] tbody tr');
    expect(rows).toHaveLength(1);
    act(() => { (rows[0] as HTMLElement).click(); });
    const basis = document.querySelector('[aria-label="항목별 계산 근거"]')!.textContent!;
    expect(basis).toContain('근거 없음');
    expect(basis).toContain('기준값 요율');
  });

  it('엑셀 내려받기는 지금 필터로 서버에 요청하고 파일을 저장한다', async () => {
    const save = vi.fn();
    const toast = vi.fn();
    act(() => root.render(<PayLedgerPanel api={api} runId={7} toast={toast} save={save} />));
    await flush();
    await act(async () => { button(host, '엑셀 내려받기')!.click(); });
    await flush();
    expect(api.exportLedger).toHaveBeenCalledWith(7, {});
    expect(save).toHaveBeenCalledWith(expect.objectContaining({ filename: 'pay-ledger-7.csv' }));
    expect(toast).toHaveBeenCalledWith('급여대장을 내려받았어요');
  });
});
