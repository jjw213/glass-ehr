import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { manualBody, validateManual, type ManualDetail, type ManualEntry, type ManualForm, type WithholdingManualApi } from '../api/withholdingManual';
import { ManualLedgerTab } from './WithholdingManualTab';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 원천세 수기 지급 원장 화면(#561). 사업장·사원·금액·증빙은 모두 가상 값. 세액은 서버 응답을 그대로 보여 주기만 한다. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim().endsWith(text));

const entry = (p: Partial<ManualEntry> = {}): ManualEntry => ({
  entryId: 7, entryNo: 3, revNo: 1, parentId: null, status: 'DRAFT', siteCode: 'S01', empId: 11, empNo: 'E0011', empName: '가상 소득자',
  incomeKind: 'BUSINESS', incomeDetail: '강의', payMonth: '202612', payDate: '2026-12-31', withholdDate: '2026-12-31', gross: 1_000_000,
  nontax: 0, taxable: 1_000_000, incomeTax: 30_000, localTax: 3_000, evidenceRef: 'EV-001', evidenceKey: 'EV-001', reason: null, lockNo: 4,
  createdBy: 'tester', approvedBy: null, canceledBy: null, cancelReason: null, workDays: null, necessaryExpense: 0, expenseDeemed: false, ...p,
});
const detail = (e: ManualEntry): ManualDetail => ({ entry: e, history: [e] });

function mockApi(e: ManualEntry): WithholdingManualApi {
  return {
    list: vi.fn(async () => [e]),
    detail: vi.fn(async () => detail(e)),
    create: vi.fn(async () => detail(e)),
    update: vi.fn(async () => detail(e)),
    correct: vi.fn(async () => detail(entry({ entryId: 8, revNo: 2, parentId: 7 }))),
    approve: vi.fn(async () => detail(entry({ status: 'APPROVED', lockNo: 5 }))),
    cancel: vi.fn(async () => detail(entry({ status: 'CANCELED', cancelReason: '중복 지급' }))),
  };
}
const sites = async () => [{ siteCode: 'S01', siteName: '가상 본사' }];

const form = (p: Partial<ManualForm> = {}): ManualForm => ({
  siteCode: 'S01', empId: 11, incomeKind: 'DAILY', incomeDetail: '', payMonth: '2026-12', payDate: '2026-12-31', withholdDate: '2026-12-31',
  gross: '200000', nontax: '', workDays: '2', actualExpense: '5000', expenseDeemed: true, evidenceRef: ' EV-1 ', reason: '', ...p,
});

describe('수기 원장 입력 검사', () => {
  it('소득 구분에 맞지 않는 근로일수·필요경비는 보내지 않고 세액은 보내지 않는다', () => {
    const daily = manualBody(form());
    expect(daily).toMatchObject({ incomeKind: 'DAILY', gross: 200000, nontax: 0, workDays: 2, actualExpense: null, expenseDeemed: null, evidenceRef: 'EV-1' });
    expect(daily).not.toHaveProperty('incomeTax');
    const other = manualBody(form({ incomeKind: 'OTHER' }));
    expect(other).toMatchObject({ workDays: null, actualExpense: 5000, expenseDeemed: true });
  });

  it('비과세 초과·증빙 없음·정정 사유 없음을 막는다', () => {
    expect(validateManual(form(), false)).toBeNull();
    expect(validateManual(form({ nontax: '300000' }), false)).toContain('비과세');
    expect(validateManual(form({ evidenceRef: '  ' }), false)).toContain('증빙');
    expect(validateManual(form({ incomeKind: 'DAILY', workDays: '' }), false)).toContain('근로일수');
    expect(validateManual(form(), true)).toContain('정정 사유');
  });
});

describe('ManualLedgerTab', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('목록은 서버 세액을 쉼표로 보여 주고, 작성 중 건을 잠금 번호와 함께 승인한다', async () => {
    const api = mockApi(entry());
    act(() => root.render(<ManualLedgerTab api={api} sites={sites} toast={() => {}} canWrite canDelete today="2026-12-31" />));
    await flush();
    expect(api.list).toHaveBeenCalledWith('2026-12', '2026-12');
    const table = host.querySelector('table[aria-label="수기 지급 건"]')!;
    expect(table.textContent).toContain('1,000,000');
    expect(table.textContent).toContain('30,000');
    expect(table.textContent).toContain('가상 본사');
    act(() => button(host, '열기')!.click());
    await flush();
    act(() => button(document.body, '승인')!.click());
    await flush();
    expect(api.approve).toHaveBeenCalledWith(7, 4);
  });

  it('승인본은 정정·취소만 할 수 있고 취소는 사유가 있어야 보낸다', async () => {
    const api = mockApi(entry({ status: 'APPROVED', lockNo: 5 }));
    act(() => root.render(<ManualLedgerTab api={api} sites={sites} toast={() => {}} canWrite canDelete today="2026-12-31" />));
    await flush();
    act(() => button(host, '열기')!.click());
    await flush();
    expect(button(document.body, '승인')).toBeUndefined();
    expect(button(document.body, '수정')).toBeUndefined();
    expect(button(document.body, '정정')).toBeDefined();
    act(() => button(document.body, '취소')!.click());
    await flush();
    act(() => button(document.body, '취소하기')!.click());
    await flush();
    expect(api.cancel).not.toHaveBeenCalled();
    expect(document.body.textContent).toContain('취소 사유를 입력해 주세요');
  });

  it('쓰기 권한이 없으면 등록·승인 버튼을 숨긴다', async () => {
    const api = mockApi(entry());
    act(() => root.render(<ManualLedgerTab api={api} sites={sites} toast={() => {}} canWrite={false} canDelete={false} today="2026-12-31" />));
    await flush();
    expect(button(host, '지급 건 등록')).toBeUndefined();
    act(() => button(host, '열기')!.click());
    await flush();
    expect(button(document.body, '승인')).toBeUndefined();
  });
});
