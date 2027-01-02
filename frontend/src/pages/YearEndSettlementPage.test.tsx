import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  yearEndSettlementApi, type Amounts, type IncomeDetail, type IncomeList, type PrevWork, type SettingView, type TargetList, type YearEndSettlementApi,
} from '../api/yearEndSettlement';
import { navGroupsFor, optionOff } from '../nav';
import { YearEndSettlementManager, defaultYear } from './YearEndSettlementPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 연말정산 기준 관리·소득 대사(#563). 사원·회사·금액은 모두 가상 값. */
const flush = () => act(async () => { for (let i = 0; i < 3; i++) await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim().endsWith(text))!;
const tab = (host: ParentNode, text: string) => [...host.querySelectorAll('button, [role="tab"]')].find((b) => b.textContent?.trim() === text) as HTMLElement;

const amt = (taxable: number, p: Partial<Amounts> = {}): Amounts => ({
  taxable, nontax: 0, incomeTax: 0, localTax: 0, npEmp: 0, hiEmp: 0, ltcEmp: 0, eiEmp: 0, count: 1, ...p,
});
const setting: SettingView = {
  year: 2026, saved: false, dependentSource: 'LAST_YEAR', periodBasis: 'HIRE_DATE',
  edition: { year: 2026, basisDate: '2026-12-31', available: true, message: '2026년 귀속 기준판' },
};
const targets: TargetList = {
  year: 2026,
  summary: { total: 2, active: 1, excluded: 1, continuing: 1, retired: 1, stages: [{ stage: 'DRAFT', count: 2 }] },
  targets: [
    { targetId: 1, year: 2026, empId: 11, empNo: 'E001', empName: '가상일', settleKind: 'CONTINUING', periodFrom: '2026-01-01', periodTo: '2026-12-31', stage: 'DRAFT', excluded: false, excludeReason: null },
    { targetId: 2, year: 2026, empId: 12, empNo: 'E002', empName: '가상이', settleKind: 'RETIRED', periodFrom: '2026-01-01', periodTo: '2026-06-30', stage: 'DRAFT', excluded: true, excludeReason: '해외 파견' },
  ],
};
const income: IncomeList = {
  year: 2026, total: 2, reconciled: 1, withErrors: 1,
  rows: [
    { targetId: 1, empId: 11, empNo: 'E001', empName: '가상일', settleKind: 'CONTINUING', excluded: false, current: amt(36_000_000), prevWork: amt(0, { count: 0 }), errors: 0, warnings: 0, reconciled: true },
    { targetId: 2, empId: 12, empNo: 'E002', empName: '가상이', settleKind: 'RETIRED', excluded: false, current: amt(12_000_000), prevWork: amt(5_000_000), errors: 1, warnings: 0, reconciled: false },
  ],
};
const detail: IncomeDetail = {
  year: 2026, empId: 12, empNo: 'E002', empName: '가상이', target: targets.targets[1],
  months: [{ month: '2026-03', included: amt(2_000_000), lines: [
    { source: 'CALC', runId: 7, runSeq: 1, runKind: 'REGULAR', stage: 'CONFIRMED', openingId: null, included: true, amounts: amt(2_000_000) },
    { source: 'CALC', runId: 8, runSeq: 2, runKind: 'BONUS', stage: 'CALCULATED', openingId: null, included: false, amounts: amt(500_000) },
  ] }],
  checks: [{ source: 'CALC', monthly: amt(2_000_000), yearTotal: amt(2_000_000), match: true }],
  current: amt(2_000_000), yearTotal: amt(2_000_000), reconciled: true,
  issues: [{ level: 'ERROR', code: 'PENDING_RUN', month: '2026-03', runId: 8, message: '2026-03 2차 급여가 아직 확정되지 않았어요(CALCULATED)' }],
  prevWorks: [], prevWorkSum: amt(0, { count: 0 }),
};
const prev: PrevWork = {
  prevId: 5, year: 2026, empId: 12, empNo: 'E002', empName: '가상이', companyName: '가상 전회사', bizNo: '0000000000', periodFrom: '2026-01-01',
  periodTo: '2026-02-28', evidenceNo: 'PREV-001', totalPay: 5_000_000, taxable: 5_000_000, nontax: 0, incomeTax: 100_000, localTax: 10_000,
  npEmp: 0, hiEmp: 0, ltcEmp: 0, eiEmp: 0, inputSource: 'IMPORT',
};

function mockApi(): YearEndSettlementApi {
  return {
    setting: vi.fn(async () => setting),
    saveSetting: vi.fn(async (_y, s) => ({ ...setting, ...s, saved: true })),
    targets: vi.fn(async () => targets),
    generate: vi.fn(async () => ({ created: 2, refreshed: 0, unchanged: 0, locked: 0 })),
    exclusion: vi.fn(async () => targets.targets[0]),
    income: vi.fn(async () => income),
    incomeDetail: vi.fn(async () => detail),
    prevWorks: vi.fn(async () => [prev]),
    addPrevWork: vi.fn(async () => prev),
    deletePrevWork: vi.fn(async () => undefined),
    imports: {
      template: vi.fn(async () => ({ blob: new Blob(['x']), filename: 't.csv' })),
      preview: vi.fn(), confirm: vi.fn(), batches: vi.fn(async () => []), undo: vi.fn(),
    },
  };
}

describe('연말정산 HTTP 경로', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('법인을 보내지 않고 /api/year-end-settlement 아래로 부른다', async () => {
    const request = vi.fn<typeof fetch>(async () => new Response('{}'));
    vi.stubGlobal('fetch', request);
    const a = yearEndSettlementApi;
    await a.setting(2026);
    await a.saveSetting(2026, { dependentSource: 'HR_FAMILY', periodBasis: 'HIRE_DATE' });
    await a.targets(2026);
    await a.generate(2026);
    await a.exclusion(1, true, ' 파견 ');
    await a.income(2026);
    await a.incomeDetail(2026, 12);
    await a.prevWorks(2026);
    await a.deletePrevWork(5);
    await a.imports.batches();
    expect(request.mock.calls.map(([url, init]) => [init?.method, url])).toEqual([
      ['GET', '/api/year-end-settlement/2026/setting'],
      ['PUT', '/api/year-end-settlement/2026/setting'],
      ['GET', '/api/year-end-settlement/2026/targets'],
      ['POST', '/api/year-end-settlement/2026/targets/generate'],
      ['PUT', '/api/year-end-settlement/targets/1/exclusion'],
      ['GET', '/api/year-end-settlement/2026/income'],
      ['GET', '/api/year-end-settlement/2026/income/12'],
      ['GET', '/api/year-end-settlement/2026/prev-works'],
      ['DELETE', '/api/year-end-settlement/prev-works/5'],
      ['GET', '/api/year-end-settlement/prev-works/import/batches'],
    ]);
    expect(JSON.parse(String(request.mock.calls[4][1]?.body))).toEqual({ excluded: true, reason: '파견' });
    expect(request.mock.calls.every(([, init]) => !String(init?.body ?? '').includes('enterCd'))).toBe(true);
  });
});

describe('연말정산 메뉴', () => {
  it('연말정산 하위 옵션과 PAYROLL_CLOSE 가 있어야 급여관리 아래에 보인다', () => {
    const items = (perms: string[], options?: string[]) =>
      navGroupsFor('ADMIN', perms, undefined, undefined, undefined, undefined, options).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id) ?? [];
    expect(items(['PAYROLL_CLOSE'], ['payroll.year_end_settlement'])).toContain('yearEndSettlement');
    expect(items(['PAYROLL_CLOSE'], [])).not.toContain('yearEndSettlement');
    expect(items(['EMP_WRITE'], ['payroll.year_end_settlement'])).not.toContain('yearEndSettlement');
    expect(optionOff('yearEndSettlement', [])).toBe(true);
    expect(optionOff('yearEndSettlement', ['payroll.year_end_settlement'])).toBe(false);
  });
  it('연초(1~2월)에는 작년 귀속을 기본으로 고른다', () => {
    expect(defaultYear('2027-01-02')).toBe(2026);
    expect(defaultYear('2027-02-28')).toBe(2026);
    expect(defaultYear('2027-03-01')).toBe(2027);
  });
});

describe('YearEndSettlementManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const render = async (api: YearEndSettlementApi, canWrite = true) => {
    await act(async () => { root.render(<YearEndSettlementManager api={api} toast={vi.fn()} canWrite={canWrite} canDelete={canWrite} today="2027-01-02" />); });
    await flush();
  };

  it('기준판과 운영 설정을 보여 주고 저장한다', async () => {
    const api = mockApi();
    await render(api);
    expect(api.setting).toHaveBeenCalledWith(2026);
    expect(host.textContent).toContain('2026년 귀속 기준판');
    const sel = host.querySelector<HTMLSelectElement>('select[aria-label="부양가족 기본값 출처"]')!;
    await act(async () => { sel.value = 'HR_FAMILY'; sel.dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => { button(host, '저장').click(); });
    await flush();
    expect(api.saveSetting).toHaveBeenCalledWith(2026, { dependentSource: 'HR_FAMILY', periodBasis: 'HIRE_DATE' });
  });

  it('읽기 권한만 있으면 저장·대상자 만들기 버튼이 없다', async () => {
    const api = mockApi();
    await render(api, false);
    expect(button(host, '저장')).toBeUndefined();
    await act(async () => { tab(host, '대상자').click(); });
    await flush();
    expect(button(host, '대상자 만들기')).toBeUndefined();
    expect(host.textContent).toContain('연도 중 퇴사');
  });

  it('대상자 작업 단계 인원과 제외 사유를 보여 주고 대상자를 만든다', async () => {
    const api = mockApi();
    await render(api);
    await act(async () => { tab(host, '대상자').click(); });
    await flush();
    expect(host.textContent).toContain('전체 2명');
    expect(host.textContent).toContain('자료 입력 전');
    expect(host.textContent).toContain('해외 파견');
    await act(async () => { button(host, '대상자 만들기').click(); });
    await flush();
    expect(api.generate).toHaveBeenCalledWith(2026);
  });

  it('소득 대사 오류를 보여 주고 상세에서 미확정 원본 차수를 추적한다', async () => {
    const api = mockApi();
    await render(api);
    await act(async () => { tab(host, '소득 대사').click(); });
    await flush();
    expect(host.textContent).toContain('36,000,000원');
    expect(host.textContent).toContain('오류 1명');
    await act(async () => { [...host.querySelectorAll('button')].filter((b) => b.textContent === '상세')[1].click(); });
    await flush();
    expect(api.incomeDetail).toHaveBeenCalledWith(2026, 12);
    expect(document.body.textContent).toContain('2차 급여가 아직 확정되지 않았어요');
    expect(document.body.textContent).toContain('미확정');
  });

  it('종(전)근무지 목록과 일괄 등록 창을 연다', async () => {
    const api = mockApi();
    await render(api);
    await act(async () => { tab(host, '종(전)근무지').click(); });
    await flush();
    expect(host.textContent).toContain('가상 전회사');
    expect(host.textContent).toContain('5,000,000원');
    await act(async () => { button(host, '일괄 등록').click(); });
    await flush();
    expect(document.body.textContent).toContain('종(전)근무지 일괄 등록');
  });
});
