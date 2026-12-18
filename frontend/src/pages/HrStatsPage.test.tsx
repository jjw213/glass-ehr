import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Code, CodeApi } from '../api/codes';
import type { DownloadedFile } from '../api/employeeImport';
import { httpHrStatsApi, type HeadcountQuery, type HeadcountView, type HrStatsApi, type TrendsQuery, type TrendsView } from '../api/hrStats';
import { navGroupsFor } from '../nav';
import { HrStatsPage } from './HrStatsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #293 기본 인원현황. 사람·부서·사업장은 모두 가짜 값. API 는 객체 리터럴로 모킹한다. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (root: ParentNode, text: string) => [...root.querySelectorAll('button')].find((b) => b.textContent?.trim().includes(text))!;
const click = (el: Element) => act(async () => { (el as HTMLElement).click(); });

const code = (groupCode: string, code: string, name: string): Code => ({
  groupCode, code, name, description: null, sortOrder: 1, active: true, system: true, sysType: null,
});
/** 화면은 activeCodes 만 쓴다. 나머지 CodeApi 메서드는 부르지 않는.stub. */
const codeApiStub = {
  activeCodes: async () => ({
    EMPLOYMENT_TYPE: [code('EMPLOYMENT_TYPE', 'REGULAR', '가짜정규직')],
    JOB_GRADE: [code('JOB_GRADE', 'G1', '가짜직급1')],
    JOB_TITLE: [],
  }),
} as unknown as CodeApi;

const HEAD: HeadcountView = {
  asOf: '2099-03-31', total: 10, onLeaveCount: 2,
  byDept: [{ deptId: 1, name: '가짜개발팀', count: 6 }, { deptId: 2, name: '가짜인사팀', count: 4 }],
  byEmploymentType: [{ code: 'REGULAR', name: '가짜정규직', count: 8 }, { code: 'PART_TIME', name: '가짜단시간', count: 2 }],
  bySite: [{ code: 'SITE_SEOL', name: '가짜서울사업장', count: 10 }],
  byGender: [{ code: 'M', name: '남성', count: 6 }, { code: 'F', name: '여성', count: 4 }],
  byGrade: [{ code: 'G1', name: '가짜직급1', count: 10 }],
  byTitle: [],
  deptOptions: [{ deptId: 1, name: '가짜개발팀' }, { deptId: 2, name: '가짜인사팀' }],
  siteOptions: [{ code: 'SITE_SEOL', name: '가짜서울사업장' }],
};

const TRENDS: TrendsView = {
  from: '2099-01', to: '2099-03',
  months: [
    { month: '2099-01', headcount: 8, hires: 1, retirements: 0, netChange: 1 },
    { month: '2099-02', headcount: 9, hires: 2, retirements: 1, netChange: 1 },
    { month: '2099-03', headcount: 10, hires: 1, retirements: 0, netChange: 1 },
  ],
  retireReasons: [{ code: 'RESIGN', name: '가짜사유 resign', count: 1 }],
  periodRetirements: 1,
  averageHeadcount: 9,
  turnoverRatePercent: 11.1,
};

function fakeApi(over: Partial<HrStatsApi> = {}) {
  const calls = { head: [] as HeadcountQuery[], trends: [] as TrendsQuery[], saved: [] as DownloadedFile[] };
  const api: HrStatsApi = {
    headcount: async (q) => { calls.head.push(q); return HEAD; },
    exportHeadcount: async () => ({ blob: new Blob(['x']), filename: 'hr-headcount.csv' }),
    trends: async (q) => { calls.trends.push(q); return TRENDS; },
    exportTrends: async () => ({ blob: new Blob(['x']), filename: 'hr-trends.csv' }),
    ...over,
  };
  return { api, calls, save: (f: DownloadedFile) => { calls.saved.push(f); } };
}

describe('인원현황 메뉴 권한', () => {
  it('EMP_READ_ALL(인사담당)·EMP_READ_DEPT(부서장)에게만 보이고 없으면 안 보인다', () => {
    const items = (perms: string[]) => navGroupsFor('HR', perms).find((g) => g.module.id === 'hr')?.items.map((n) => n.id) ?? [];
    expect(items(['EMP_READ_ALL'])).toContain('hrStats');
    expect(items(['EMP_READ_DEPT'])).toContain('hrStats');
    expect(items(['EMP_WRITE'])).not.toContain('hrStats');
    expect(items([])).not.toContain('hrStats');
  });
});

describe('httpHrStatsApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('서버 경로를 부르고 법인 코드를 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpHrStatsApi.headcount({ asOf: '2099-03-31', deptId: 3, includeSub: false, employmentTypeCode: 'REGULAR', siteCode: 'SITE_SEOL', gender: 'F', gradeCode: 'G1', titleCode: null });
    await httpHrStatsApi.trends({ from: '2099-01', to: '2099-03', deptId: null, includeSub: true });
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit?][];
    expect(calls[0][0]).toBe('/api/hr-stats/headcount?asOf=2099-03-31&deptId=3&includeSub=false&employmentTypeCode=REGULAR&siteCode=SITE_SEOL&gender=F&gradeCode=G1');
    expect(calls[1][0]).toBe('/api/hr-stats/trends?from=2099-01&to=2099-03');
    expect(calls.every((c) => !c[0].includes('enterCd') && !String(c[1]?.body ?? '').includes('enterCd'))).toBe(true);
  });
  it('deptId 가 없으면 includeSub 는 보내지 않는다(서버 기본값)', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpHrStatsApi.headcount({ asOf: '2099-03-31' });
    expect((fetchMock.mock.calls as unknown as [string][])[0][0]).toBe('/api/hr-stats/headcount?asOf=2099-03-31');
  });
});

describe('인원현황 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const render = async (api: HrStatsApi, save?: (f: DownloadedFile) => void) => {
    await act(async () => root.render(<HrStatsPage api={api} save={save} codeApi={codeApiStub} />));
    await flush();
  };

  it('기준일 인원·휴직·차원별 집계와 추이 표·이직률·차트를 보여 준다', async () => {
    const { api } = fakeApi();
    await render(api);
    const text = host.textContent ?? '';
    expect(text).toContain('2099-03-31 기준 10명');
    expect(text).toContain('휴직 2명');
    expect(text).toContain('가짜개발팀');
    expect(text).toContain('가짜서울사업장');
    expect(text).toContain('가짜정규직');
    expect(text).toContain('이직률 11.1%');
    expect(text).toContain('평균 인원 9.0명');
    expect(text).toContain('가짜사유 resign');
    // 월별 표: 순증 +1, 말 인원 10명
    expect(text).toContain('2099년 3월');
    expect(text).toContain('+1명');
    // 차트 두 개(입퇴사 막대·말 인원 선) — y축을 섞지 않는다
    expect(host.querySelectorAll('svg[aria-label^="월별 입사·퇴사 막대"]')).toHaveLength(1);
    expect(host.querySelectorAll('svg[aria-label^="월별 말 인원 선"]')).toHaveLength(1);
    // 부서 선택지는 응답의 deptOptions(보는 범위)에서 온다
    const deptSelect = host.querySelector<HTMLSelectElement>('select[aria-label="부서"]')!;
    expect([...deptSelect.options].map((o) => o.textContent)).toEqual(['전체 부서', '가짜개발팀', '가짜인사팀']);
  });

  it('기준일 집계는 탭으로 나뉘어 한 번에 표 하나만 보이고, 탭을 바꾸면 그 표로 바뀐다(#335)', async () => {
    const { api } = fakeApi();
    await render(api);
    const tablist = host.querySelector('[role="tablist"][aria-label="집계 기준"]')!;
    expect([...tablist.querySelectorAll('[role="tab"]')].map((t) => t.textContent)).toEqual(['부서', '고용형태', '사업장', '직급', '직책', '성별']);
    // 탭이 많아 휴대폰에서는 가로 스크롤, 표는 카드 너비를 채운다
    expect(tablist.classList.contains('seg--scroll')).toBe(true);
    const panel = () => host.querySelector('[role="tabpanel"]')!;
    const countTables = () => [...host.querySelectorAll('table')].map((t) => t.getAttribute('aria-label')).filter((l) => l !== '월별 입퇴사' && l !== '퇴직 사유별');
    expect(countTables()).toEqual(['부서별']);
    expect(panel().textContent).toContain('가짜개발팀');
    expect(panel().querySelector('table')!.classList.contains('table--fill')).toBe(true);

    await click([...tablist.querySelectorAll('button')].find((b) => b.textContent === '사업장')!);
    expect(countTables()).toEqual(['사업장별']);
    expect(panel().textContent).toContain('가짜서울사업장');
    expect(panel().textContent).not.toContain('가짜개발팀');
    expect(tablist.querySelector('[aria-selected="true"]')!.textContent).toBe('사업장');

    await click([...tablist.querySelectorAll('button')].find((b) => b.textContent === '직책')!);
    expect(countTables()).toEqual([]);
    expect(panel().textContent).toContain('해당 없어요');

    // 요약 줄과 탭·표는 공통 간격 묶음 안에 있다
    expect(tablist.parentElement!.classList.contains('section-stack')).toBe(true);
  });

  it('부서·필터를 바꾸면 그 조건으로 다시 조회한다', async () => {
    const { api, calls } = fakeApi();
    await render(api);
    const deptSelect = host.querySelector<HTMLSelectElement>('select[aria-label="부서"]')!;
    await act(async () => {
      deptSelect.value = '2';
      deptSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await flush();
    const last = calls.head[calls.head.length - 1];
    expect(last.deptId).toBe(2);
    expect(last.includeSub).toBe(true);
    const lastTrends = calls.trends[calls.trends.length - 1];
    expect(lastTrends.deptId).toBe(2);
  });

  it('엑셀 내려받기는 현재 조건으로 CSV 를 저장한다', async () => {
    const { api, calls, save } = fakeApi();
    await render(api, save);
    await click(button(host, '엑셀 내려받기'));
    expect(calls.saved.map((f) => f.filename)).toContain('hr-headcount.csv');
  });

  it('서버가 오류를 주면 이유를 보여 준다', async () => {
    const { api } = fakeApi({
      headcount: async () => { throw new Error('인원현황을 볼 권한이 없어요'); },
      trends: async () => TRENDS,
    });
    await render(api);
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('인원현황을 볼 권한이 없어요');
  });
});