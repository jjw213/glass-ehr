import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Amounts, PayLaborCostApi, Query, Report } from '../api/payLaborCost';
import { PayLaborCostManager } from './PayLaborCostPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 인건비 통계(#516). 부서·금액은 모두 가상 값. */
const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button, [role="tab"]')].find((b) => b.textContent?.trim().endsWith(text)) as HTMLElement;
const amt = (gross: number, employer: number, empCount = 1): Amounts => ({
  empCount, gross, deduction: gross / 10, net: gross - gross / 10, employer, laborCost: gross + employer,
});
const report = (q: Query): Report => ({
  fromMonth: q.from.replace('-', ''), toMonth: q.to.replace('-', ''), basis: q.basis, groupBy: q.groupBy,
  rows: [
    { deptId: 10, deptName: q.basis === 'CURRENT' ? '가상2팀' : '가상1팀', gradeCode: null, gradeName: null, amounts: amt(3_000_000, 280_000) },
    { deptId: null, deptName: '미기록', gradeCode: null, gradeName: null, amounts: amt(1_000_000, 0) },
  ],
  total: amt(4_000_000, 280_000, 2),
  bySource: [
    { source: 'OPENING', records: 1, amounts: amt(1_000_000, 0) },
    { source: 'CALC', records: 1, amounts: amt(3_000_000, 280_000) },
  ],
  checks: [{ runId: 1, confirmNo: 1, payMonth: '202603', runName: '3월 정기', ledger: amt(3_000_000, 280_000), stats: amt(3_000_000, 280_000), matched: true }],
  ledgerMatched: true, skippedOpening: 1,
});

describe('PayLaborCostManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: PayLaborCostApi;
  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
    api = {
      report: vi.fn(async (q: Query) => report(q)),
      exportReport: vi.fn(async () => ({ blob: new Blob(['x']), filename: 'pay-labor-cost.xlsx' })),
    };
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('올해 1월부터 이번 달까지 귀속월 당시 부서별로 불러오고 합계·대사를 보여 준다', async () => {
    await act(async () => root.render(<PayLaborCostManager api={api} toast={() => {}} today="2026-04-15" />));
    await flush();
    expect(api.report).toHaveBeenCalledWith({ from: '2026-01', to: '2026-04', basis: 'PERIOD', groupBy: 'DEPT' });
    const text = host.textContent ?? '';
    expect(text).toContain('가상1팀');
    expect(text).toContain('3,000,000');
    expect(text).toContain('4,280,000');
    expect(text).toContain('급여대장 대사 일치');
    expect(text).toContain('기초 데이터 1건 제외');
  });

  it('현재 조직·직급별로 바꾸면 다시 조회하고, 출처·대사 탭에서 출처별 합계를 본다', async () => {
    await act(async () => root.render(<PayLaborCostManager api={api} toast={() => {}} today="2026-04-15" />));
    await flush();
    await act(async () => button(host, '현재 조직').click());
    await flush();
    await act(async () => button(host, '직급별').click());
    await flush();
    expect(api.report).toHaveBeenLastCalledWith({ from: '2026-01', to: '2026-04', basis: 'CURRENT', groupBy: 'GRADE' });
    const heads = [...host.querySelectorAll('table[aria-label="인건비 통계"] th')].map((th) => th.textContent);
    expect(heads).toContain('직급');
    expect(heads).not.toContain('부서');
    await act(async () => button(host, '출처·대사').click());
    const text = host.textContent ?? '';
    expect(text).toContain('우리 계산');
    expect(text).toContain('회사 부담·조직 기록 없음');
    expect(text).toContain('3월 정기');
  });

  it('엑셀 내려받기는 같은 조건으로 파일을 받는다', async () => {
    const save = vi.fn();
    const toast = vi.fn();
    await act(async () => root.render(<PayLaborCostManager api={api} toast={toast} today="2026-04-15" save={save} />));
    await flush();
    await act(async () => button(host, '엑셀 내려받기').click());
    await flush();
    expect(api.exportReport).toHaveBeenCalledWith({ from: '2026-01', to: '2026-04', basis: 'PERIOD', groupBy: 'DEPT' });
    expect(save).toHaveBeenCalledWith({ blob: expect.any(Blob), filename: 'pay-labor-cost.xlsx' });
    expect(toast).toHaveBeenCalledWith('인건비 통계를 내려받았어요');
  });
});
