import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { adminYeDeductionApi, myYeDeductionApi, type Sheet, type YeDeductionApi } from '../api/yeDeductions';
import { YeDeductionSheet } from './YeDeductionSheet';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 연말정산 공제 자료·증빙(#564). 사원·지급처·금액은 모두 가상 값. */
const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });
const tab = (host: ParentNode, text: string) => [...host.querySelectorAll('button, [role="tab"]')].find((b) => b.textContent?.trim() === text) as HTMLElement;
const hasButton = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].some((b) => b.textContent?.trim().endsWith(text));

const sheet = (p: Partial<Sheet> = {}): Sheet => ({
  targetId: 1, year: 2026, empId: 11, empNo: 'E001', empName: '가상일', stage: 'DRAFT', editable: true,
  dependents: [{ depId: 3, targetId: 1, relation: 'LINEAL_DESC', name: '가상자녀', birthDate: '2024-02-29', basic: true, disabled: false, woman: false, singleParent: false, inputSource: 'MANUAL' }],
  deductions: [
    { dedId: 7, targetId: 1, category: 'INSURANCE', itemKind: 'GENERAL', depId: null, payeeName: '가상보험', payeeBizNo: null, paidFrom: '2026-01-01', paidTo: '2026-12-31', amount: 1_200_000, donationYear: null, evidenceId: 5, inputSource: 'MANUAL', distinctReason: null, memo: null },
    { dedId: 8, targetId: 1, category: 'INSURANCE', itemKind: 'GENERAL', depId: null, payeeName: '가상보험', payeeBizNo: null, paidFrom: '2026-01-01', paidTo: '2026-12-31', amount: 1_200_000, donationYear: null, evidenceId: null, inputSource: 'IMPORT', distinctReason: null, memo: null },
  ],
  evidences: [{ evidenceId: 5, targetId: 1, issuerName: '가상보험', docNo: 'D-1', totalAmount: 1_200_000, fileName: 'a.pdf', contentType: 'application/pdf', sha256: 'x', allocated: 1_200_000, createdBy: 'emp1', createdAt: '2027-01-10T09:00:00' }],
  warnings: [
    { code: 'DUPLICATE_CANDIDATE', level: 'ERROR', message: '같은 대상자·지급처·날짜·금액 자료가 2건 있어요', refType: 'DEDUCTION', refId: 7 },
    { code: 'DUPLICATE_CANDIDATE', level: 'ERROR', message: '같은 대상자·지급처·날짜·금액 자료가 2건 있어요', refType: 'DEDUCTION', refId: 8 },
    { code: 'LIMIT_OVER', level: 'WARN', message: '일반 보장성보험료 합계가 기준판 한도를 넘어요', refType: null, refId: null },
  ],
  ...p,
});

function fakeApi(s: Sheet): YeDeductionApi {
  return {
    sheet: vi.fn(async () => s),
    history: vi.fn(async () => [{ histId: 1, entity: 'DEDUCTION', entityId: 7, action: 'UPDATE', beforeText: 'a', afterText: 'b', reason: '관리자 대리 등록', actedBy: 'payclose1', actedAt: '2027-01-11T10:00:00' }]),
    addDependent: vi.fn(), updateDependent: vi.fn(), deleteDependent: vi.fn(),
    addDeduction: vi.fn(), updateDeduction: vi.fn(), deleteDeduction: vi.fn(),
    distinct: vi.fn(async () => s.deductions[0]),
    addEvidence: vi.fn(), deleteEvidence: vi.fn(),
    evidenceFile: vi.fn(async () => ({ blob: new Blob(['%PDF']), filename: 'a.pdf' })),
  };
}

describe('공제 자료 HTTP 경로', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('본인은 /api/me 아래, 관리자는 대상 ID 아래로 부르고 법인·사원을 보내지 않는다', async () => {
    const request = vi.fn<typeof fetch>(async () => new Response('{}'));
    vi.stubGlobal('fetch', request);
    const me = myYeDeductionApi(2026);
    await me.sheet();
    await me.history();
    await me.addDeduction({ category: 'CARD', itemKind: 'CREDIT', depId: null, payeeName: '가상카드', payeeBizNo: null, paidFrom: '2026-01-01', paidTo: '2026-12-31', amount: 1000, donationYear: null, evidenceId: null, memo: null });
    await me.distinct(7, '다른 날');
    await me.deleteEvidence(5);
    const admin = adminYeDeductionApi(1);
    await admin.sheet();
    await admin.deleteDependent(3);
    expect(request.mock.calls.map(([url, init]) => [init?.method, url])).toEqual([
      ['GET', '/api/me/year-end-settlement/2026'],
      ['GET', '/api/me/year-end-settlement/2026/history'],
      ['POST', '/api/me/year-end-settlement/2026/deductions'],
      ['PUT', '/api/me/year-end-settlement/2026/deductions/7/distinct'],
      ['DELETE', '/api/me/year-end-settlement/2026/evidences/5'],
      ['GET', '/api/year-end-settlement/targets/1/sheet'],
      ['DELETE', '/api/year-end-settlement/targets/1/dependents/3'],
    ]);
    expect(request.mock.calls.every(([, init]) => !/enterCd|empId/.test(String(init?.body ?? '')))).toBe(true);
  });
});

describe('공제 자료 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.restoreAllMocks(); });

  it('점검 결과를 목록으로 보이고 항목 탭에서 중복 후보를 별개 거래로 확인한다', async () => {
    const api = fakeApi(sheet());
    act(() => root.render(<YeDeductionSheet api={api} toast={vi.fn()} self />));
    await flush();
    const notices = host.querySelector('ul.notice-list[aria-label="점검 결과"]')!;
    expect(notices.textContent).toContain('기준판 한도를 넘어요');
    expect(host.querySelector('table[aria-label="부양가족"]')!.textContent).toContain('가상자녀');
    act(() => tab(host, '보험료').click());
    const table = host.querySelector('table[aria-label="보험료 자료"]')!;
    expect(table.textContent).toContain('1,200,000원');
    expect(table.textContent).toContain('중복 후보');
    vi.spyOn(window, 'prompt').mockReturnValue('다른 계약');
    const btn = [...table.querySelectorAll('button')].find((b) => b.textContent === '별개 거래')!;
    await act(async () => { btn.click(); });
    await flush();
    expect(api.distinct).toHaveBeenCalledWith(7, '다른 계약');
  });

  it('제출·마감된 정산은 본인에게 추가·수정·삭제 버튼을 보이지 않는다', async () => {
    act(() => root.render(<YeDeductionSheet api={fakeApi(sheet({ editable: false, stage: 'EMP_CLOSED' }))} toast={vi.fn()} self />));
    await flush();
    expect(host.textContent).toContain('담당자에게 반려를 요청');
    expect(hasButton(host, '부양가족 추가')).toBe(false);
    act(() => tab(host, '보험료').click());
    expect(hasButton(host, '수정')).toBe(false);
    expect(hasButton(host, '삭제')).toBe(false);
    act(() => tab(host, '증빙').click());
    expect(hasButton(host, '증빙 올리기')).toBe(false);
    expect(hasButton(host, 'a.pdf')).toBe(true);
  });

  it('수정 이력 탭은 작업·작업자·사유를 보인다', async () => {
    const api = fakeApi(sheet());
    act(() => root.render(<YeDeductionSheet api={api} toast={vi.fn()} self={false} />));
    await flush();
    act(() => tab(host, '수정 이력').click());
    await flush();
    const t = host.querySelector('table[aria-label="수정 이력"]')!;
    expect(t.textContent).toContain('수정');
    expect(t.textContent).toContain('payclose1');
    expect(t.textContent).toContain('관리자 대리 등록');
  });
});
