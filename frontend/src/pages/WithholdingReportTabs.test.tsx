import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { validateAdj, validateGrant, type ReportDetail, type ReportHeader, type ReportSum, type WithholdingReportApi } from '../api/withholdingReport';
import { ReportsTab } from './WithholdingReportTabs';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 원천징수이행상황신고서 화면(#555). 사업장·사원·금액은 모두 가상 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim().endsWith(text));

const sum: ReportSum = { count: 3, empCount: 2, noTaxEmpCount: 1, gross: 5_000_000, nontax: 0, taxable: 5_000_000, incomeTax: 100_000, localTax: 10_000, taxUnknown: 0 };
const header = (p: Partial<ReportHeader> = {}): ReportHeader => ({
  reportId: 1, siteCode: 'S01', siteName: '가상 본사', cycle: 'MONTHLY', periodFrom: '202612', periodTo: '202612', versionNo: 1, parentId: null,
  status: 'DRAFT', reason: null, diffNote: null, lockNo: 0, createdBy: 'tester', createdAt: '2026-12-31T10:00', verifiedBy: null, verifiedAt: null,
  closedBy: null, closedAt: null, ...p,
});
const detail = (p: Partial<ReportDetail> = {}, h: Partial<ReportHeader> = {}): ReportDetail => ({
  report: header(h), deadline: '2027-01-10', lines: [{ payMonth: '202612', paidMonth: '202612', incomeKind: 'EARNED', sum }], total: sum,
  reconcile: { report: sum, source: sum, adjIncomeTax: 0, adjLocalTax: 0, unbasedIncomeTax: 0, unbasedLocalTax: 0, excludedIncomeTax: 0, excludedLocalTax: 0 },
  adjustments: [], sources: [], diffs: [], checks: [], closable: false, latest: true, changedAfterClose: false, ...p,
});

function mockApi(d: ReportDetail): WithholdingReportApi {
  return {
    list: vi.fn(async () => [{ report: d.report, latest: d.latest, changedAfterClose: d.changedAfterClose }]),
    detail: vi.fn(async () => d),
    create: vi.fn(async () => detail({}, { reportId: 2, versionNo: 2, parentId: 1 })),
    refresh: vi.fn(async () => d),
    addAdjustment: vi.fn(async () => d),
    deleteAdjustment: vi.fn(async () => d),
    verify: vi.fn(async () => detail({ closable: true }, { status: 'VERIFIED', lockNo: 1 })),
    close: vi.fn(async () => detail({}, { status: 'CLOSED', lockNo: 2 })),
    grants: vi.fn(async () => []),
    createGrant: vi.fn(async () => []),
    updateGrant: vi.fn(async () => []),
    deleteGrant: vi.fn(async () => []),
  };
}
const sites = async () => [{ siteCode: 'S01', siteName: '가상 본사' }];

describe('ReportsTab', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('미리보기는 제출 불가로 표시하고 무세액자·실인원을 건수와 따로 보여 주며, 검증 → 마감 순서로 잠금 번호를 보낸다', async () => {
    const api = mockApi(detail());
    act(() => root.render(<ReportsTab api={api} sites={sites} toast={() => {}} canWrite canDelete today="2026-12-31" />));
    await flush();
    expect(api.list).toHaveBeenCalledWith('2026-01', '2026-12');
    act(() => button(host, '열기')!.click());
    await flush();
    expect(host.textContent).toContain('제출 불가');
    const agg = host.querySelector('table[aria-label="귀속월·지급월별 집계"]')!;
    expect(agg.textContent).toContain('3건');
    expect(agg.textContent).toContain('2명');
    expect(agg.textContent).toContain('1명');
    act(() => button(host, '검증')!.click());
    await flush();
    expect(api.verify).toHaveBeenCalledWith(1, 0);
    act(() => button(host, '마감')!.click());
    await flush();
    expect(api.close).toHaveBeenCalledWith(1, 1);
    expect(button(host, '다시 집계')).toBeUndefined();
  });

  it('마감 후 원본이 바뀌면 알림을 보이고 수정 신고 작성으로 같은 사업장·기간의 새 버전을 만든다', async () => {
    const api = mockApi(detail({ changedAfterClose: true }, { status: 'CLOSED', closedBy: 'tester' }));
    const toast = vi.fn();
    act(() => root.render(<ReportsTab api={api} sites={sites} toast={toast} canWrite canDelete today="2027-01-05" />));
    await flush();
    expect(host.querySelector('ul[aria-label="수정 신고가 필요한 신고서"]')?.textContent).toContain('가상 본사');
    act(() => button(host, '열기')!.click());
    await flush();
    expect(host.querySelector('ul[aria-label="마감 후 변경"]')).not.toBeNull();
    act(() => button(host, '수정 신고 작성')!.click());
    await flush();
    const form = document.querySelector('form[aria-label="신고서 작성"]') as HTMLFormElement;
    const reason = form.querySelector('input[maxlength="500"]') as HTMLInputElement;
    act(() => {
      const set = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!;
      set.call(reason, '12월 상여 재확정');
      reason.dispatchEvent(new Event('input', { bubbles: true }));
    });
    act(() => form.requestSubmit());
    await flush();
    expect(api.create).toHaveBeenCalledWith({ siteCode: 'S01', cycle: 'MONTHLY', period: '2026-12', reason: '12월 상여 재확정' });
    expect(toast).toHaveBeenCalledWith('수정 신고(2번째 버전)를 만들었어요');
  });

  it.each([
    { canWrite: true, canDelete: false, closed: false },
    { canWrite: false, canDelete: true, closed: false },
    { canWrite: true, canDelete: true, closed: true },
  ])('조정 추가·삭제 권한과 마감 상태를 구분한다 %o', async ({ canWrite, canDelete, closed }) => {
    const api = mockApi(detail({ adjustments: [{
      adjId: 1, adjKind: 'REFUND', incomeTax: -100, localTax: -10, reason: '환급', basis: '예시',
      excludedClause: null, createdBy: 'tester', createdAt: '2026-12-31T10:00',
    }] }, { status: closed ? 'CLOSED' : 'DRAFT' }));
    act(() => root.render(<ReportsTab api={api} sites={sites} toast={() => {}} canWrite={canWrite} canDelete={canDelete} today="2026-12-31" />));
    await flush();
    act(() => button(host, '열기')!.click());
    await flush();
    act(() => button(host, '원본 밖 조정')!.click());
    expect(host.querySelector('table[aria-label="원본 밖 조정"]')?.textContent).toContain('환급');
    expect(Boolean(button(host, '조정 추가'))).toBe(canWrite && !closed);
    expect(Boolean(button(host, '삭제'))).toBe(canDelete && !closed);
  });

  it('쓰기 권한이 없으면 작성·검증·마감 버튼을 숨긴다', async () => {
    const api = mockApi(detail());
    act(() => root.render(<ReportsTab api={api} sites={sites} toast={() => {}} canWrite={false} canDelete={false} today="2026-12-31" />));
    await flush();
    expect(button(host, '신고서 작성')).toBeUndefined();
    act(() => button(host, '열기')!.click());
    await flush();
    expect(button(host, '검증')).toBeUndefined();
  });
});

describe('validate', () => {
  it('조정은 금액과 사유가 있어야 한다', () => {
    const a = { adjKind: 'REFUND' as const, incomeTax: '', localTax: '', reason: '환급', basis: '', excludedClause: '' };
    expect(validateAdj(a)).toBe('소득세나 지방소득세 금액을 입력해 주세요');
    expect(validateAdj({ ...a, incomeTax: '-1000', reason: ' ' })).toBe('사유를 입력해 주세요');
    expect(validateAdj({ ...a, incomeTax: '-1000' })).toBeNull();
  });
  it('반기 승인은 근거와 기간이 있어야 한다', () => {
    const g = { siteCode: 'S01', grantKind: 'APPROVED' as const, basis: '', effectiveFrom: '2026-07-01', effectiveTo: '', clear: true };
    expect(validateGrant(g)).toBe('승인·지정 근거를 입력해 주세요');
    expect(validateGrant({ ...g, basis: '관할 세무서 승인', effectiveTo: '2026-06-30' })).toBe('적용 종료일이 시작일보다 앞이에요');
    expect(validateGrant({ ...g, basis: '관할 세무서 승인' })).toBeNull();
  });
});
