import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockDailySummaryApi, httpDailySummaryApi, monthRange, monthsBetween, type DailySummaryApi, type EmpBoard } from '../api/dailySummaries';
import { canRecalculateWorkSummary, canViewWorkSummary, navGroupsFor } from '../nav';
import { AttendanceClosing } from './AttendanceClosingPage';
import { AttendanceSummaryTab } from './AttendanceSummaryTab';
import { ReadOnlyCtx } from '../state/readOnly';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #314 근무 집계 탭. 사람·부서·날짜는 모두 가짜 값(2099년). API 는 createMockDailySummaryApi 로 모킹한다. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (root: ParentNode, text: string) => [...root.querySelectorAll('button')].find((b) => b.textContent?.trim().includes(text))!;
const click = (el: Element) => act(async () => { (el as HTMLElement).click(); });

const EMP_A: EmpBoard = {
  empId: 1, empNo: 'E0001', name: '가짜사원A', deptName: '가짜개발본부',
  days: [{ date: '2099-03-02', dayKind: 'WORKDAY', contractMinutes: 480, workedMinutes: 540, overtimeMinutes: 60, nightMinutes: 0, holidayMinutes: 0, leaveKind: null, issues: null, calculatedAt: '2099-04-01T09:00:00' }],
  totals: { contractMinutes: 480, workedMinutes: 540, overtimeMinutes: 60, nightMinutes: 0, holidayMinutes: 0, days: 1 },
};
const EMP_B: EmpBoard = { ...EMP_A, empId: 2, empNo: 'E0002', name: '가짜사원B', days: [], totals: { ...EMP_A.totals, days: 0 } };

describe('근무 집계 권한·도우미', () => {
  it('EMP_READ_ALL 이면 근태 마감 메뉴가 보이고, 다시 계산은 EMP_WRITE', () => {
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'attendance')?.items.map((n) => n.id) ?? [];
    expect(items(['EMP_READ_ALL'])).toContain('attendanceClosing');
    expect(items(['EMP_WRITE'])).not.toContain('attendanceClosing');
    expect(canViewWorkSummary(['ATTENDANCE_CLOSE'])).toBe(false);
    expect(canRecalculateWorkSummary(['EMP_READ_ALL'])).toBe(false);
  });
  it('달의 첫날·끝날(윤년 2월 포함)과 기간에 걸친 달', () => {
    expect(monthRange('2096-02')).toEqual({ from: '2096-02-01', to: '2096-02-29' });
    expect(monthRange('2099-02')).toEqual({ from: '2099-02-01', to: '2099-02-28' });
    expect(monthsBetween('2099-11-15', '2100-01-10')).toEqual(['2099-11', '2099-12', '2100-01']);
  });
});

describe('httpDailySummaryApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('서버 경로를 부르고 법인 코드를 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpDailySummaryApi.board({ from: '2099-03-01', to: '2099-03-31', deptId: 10, includeSub: false, q: ' 가짜 ' });
    await httpDailySummaryApi.recalculateBulk({ target: 'SELECTED', empIds: [1, 2], from: '2099-03-01', to: '2099-03-31' });
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls[0][0]).toBe(`/api/attendance/daily-summaries/board?from=2099-03-01&to=2099-03-31&includeSub=false&deptId=10&q=${encodeURIComponent('가짜')}`);
    expect(`${calls[1][1].method} ${calls[1][0]}`).toBe('POST /api/attendance/daily-summaries/recalculate-bulk');
    expect(JSON.parse(String(calls[1][1].body))).toEqual({ target: 'SELECTED', empIds: [1, 2], from: '2099-03-01', to: '2099-03-31' });
    expect(calls.every((c) => !c[0].includes('enterCd') && !String(c[1].body ?? '').includes('enterCd'))).toBe(true);
  });
});

describe('근무 집계 탭 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); window.location.hash = ''; });

  const render = async (api: DailySummaryApi, permissions: string[], toast: (t: string) => void = () => {}) => {
    await act(async () => root.render(<AttendanceSummaryTab api={api} toast={toast} permissions={permissions} month="2099-03" />));
    await flush();
  };

  it('기본 기간은 그 달이고 사원별 합계와 날짜 목록을 보여 준다', async () => {
    const api = createMockDailySummaryApi({ employees: [EMP_A, EMP_B] });
    const spy = vi.spyOn(api, 'board');
    await render(api, ['EMP_READ_ALL']);
    expect(spy.mock.calls[0][0]).toMatchObject({ from: '2099-03-01', to: '2099-03-31', deptId: null, includeSub: true });
    const table = host.querySelector('[aria-label="사원별 근무 합계"]')!;
    expect(table.textContent).toContain('가짜사원A');
    expect(table.textContent).toContain('9시간');
    expect(table.textContent).toContain('1시간');
    expect(host.textContent).not.toContain('집계 계산'); // EMP_WRITE 없으면 계산 카드 없음
    await click(button(host, '날짜 보기'));
    const days = host.querySelector('[aria-label="가짜사원A 날짜별 집계"]')!;
    expect(days.textContent).toContain('2099-03-02');
    expect(days.textContent).toContain('2099-04-01 09:00');
  });

  it('사원별 합계를 10명씩 보여 주고 페이지를 옮겨도 선택을 유지한다', async () => {
    const employees = Array.from({ length: 12 }, (_, i) => ({ ...EMP_A, empId: i + 1, name: `예시사원 ${i + 1}` }));
    const api = createMockDailySummaryApi({ employees });
    const recalculate = vi.spyOn(api, 'recalculateBulk');
    await render(api, ['EMP_READ_ALL', 'EMP_WRITE']);
    const table = host.querySelector('[aria-label="사원별 근무 합계"]')!;
    expect(table.querySelectorAll('tbody tr')).toHaveLength(10);
    await click(button(host, '선택한 사원'));
    await click(table.querySelector('[aria-label="예시사원 1 선택"]')!);
    await click(button(host, '다음'));
    expect(table.querySelectorAll('tbody tr')).toHaveLength(2);
    await click(table.querySelector('[aria-label="예시사원 12 선택"]')!);
    await click(button(host, '선택한 2명 다시 계산'));
    expect(recalculate.mock.calls[0][0].empIds).toEqual([1, 12]);
  });

  it('부서·하위 포함·사원 검색으로 다시 조회한다', async () => {
    const api = createMockDailySummaryApi({ employees: [EMP_A, EMP_B] });
    const spy = vi.spyOn(api, 'board');
    await render(api, ['EMP_READ_ALL']);
    const select = host.querySelector('select') as HTMLSelectElement;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(select, '10');
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await flush();
    await click(host.querySelector('input[type=checkbox]')!); // 하위 부서 포함 끄기
    await flush();
    const search = host.querySelector('input[placeholder="사번·이름"]') as HTMLInputElement;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(search, 'E0002');
      search.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await click(button(host, '찾기'));
    await flush();
    expect(spy.mock.calls.at(-1)![0]).toMatchObject({ deptId: 10, includeSub: false, q: 'E0002' });
    expect(host.querySelector('[aria-label="사원별 근무 합계"]')!.textContent).not.toContain('가짜사원A');
  });

  it('전체 다시 계산 결과(처리·실패·건너뜀)를 보여 주고 다시 조회한다', async () => {
    const api = createMockDailySummaryApi({ employees: [EMP_A, EMP_B] });
    vi.spyOn(api, 'recalculateBulk').mockResolvedValue({
      targets: 3, processed: 1, failed: 1, skipped: 1, failures: [{ empId: 2, empNo: 'E0002', name: '가짜사원B', reason: '기준값이 없어요' }],
      skips: [], skippedMonths: [],
    });
    const board = vi.spyOn(api, 'board');
    const toast = vi.fn();
    await render(api, ['EMP_READ_ALL', 'EMP_WRITE'], toast);
    const before = board.mock.calls.length;
    await click(button(host, '다시 계산'));
    await flush();
    expect(api.recalculateBulk).toHaveBeenCalledWith({ target: 'ALL', empIds: [], from: '2099-03-01', to: '2099-03-31' });
    const res = host.querySelector('[aria-label="계산 결과"]')!;
    expect(res.textContent).toContain('처리 1명');
    expect(res.textContent).toContain('실패 1명');
    expect(res.textContent).toContain('건너뜀 1명');
    expect(res.textContent).toContain('E0002 가짜사원B: 기준값이 없어요');
    expect(toast).toHaveBeenCalledWith(expect.stringContaining('처리 1명'));
    expect(board.mock.calls.length).toBeGreaterThan(before);
  });

  it('선택한 사원은 표에서 고른 사람만 보내고, 아무도 안 고르면 버튼이 꺼진다', async () => {
    const api = createMockDailySummaryApi({ employees: [EMP_A, EMP_B] });
    const spy = vi.spyOn(api, 'recalculateBulk');
    await render(api, ['EMP_READ_ALL', 'EMP_WRITE']);
    expect(host.querySelector('[aria-label="가짜사원B 선택"]')).toBeNull(); // 전체 모드에서는 선택 칸이 없다
    await click(button(host, '선택한 사원'));
    expect(button(host, '선택한 0명 다시 계산').disabled).toBe(true);
    expect(host.textContent).toContain('계산할 사원을 선택해 주세요');
    await click(host.querySelector('[aria-label="가짜사원B 선택"]')!);
    expect(button(host, '선택한 1명 다시 계산').disabled).toBe(false);
    await click(button(host, '선택한 1명 다시 계산'));
    await flush();
    expect(spy).toHaveBeenCalledWith({ target: 'SELECTED', empIds: [2], from: '2099-03-01', to: '2099-03-31' });
  });

  it('마감된 달은 다시 계산 버튼을 끄고 이유를 보여 준다', async () => {
    const api = createMockDailySummaryApi({ lockedMonths: ['2099-03'] });
    const spy = vi.spyOn(api, 'recalculateBulk');
    await render(api, ['EMP_READ_ALL', 'EMP_WRITE']);
    const btn = button(host, '계산하기');
    expect(btn.disabled).toBe(true);
    expect(host.textContent).toContain('2099년 3월 근태가 마감돼 계산할 수 없어요');
    await click(btn);
    expect(spy).not.toHaveBeenCalled();
  });

  it('저장된 집계가 없으면 "계산하기", 있으면 "다시 계산"과 마지막 계산 시각을 보여 준다', async () => {
    await render(createMockDailySummaryApi({ employees: [EMP_B] }), ['EMP_READ_ALL', 'EMP_WRITE']);
    expect(button(host, '계산하기')).toBeTruthy();
    expect(host.textContent).toContain('이 기간은 아직 계산한 적이 없어요');
    act(() => root.unmount());
    root = createRoot(host);
    await render(createMockDailySummaryApi({ employees: [EMP_A, EMP_B] }), ['EMP_READ_ALL', 'EMP_WRITE']);
    expect(button(host, '다시 계산')).toBeTruthy();
    expect(host.textContent).toContain('마지막 계산: 2099-04-01 09:00');
  });

  it('조회가 403 이면 문구를 보여 준다', async () => {
    const api = createMockDailySummaryApi();
    vi.spyOn(api, 'board').mockRejectedValue(new Error('권한이 없어요'));
    await render(api, ['EMP_READ_ALL']);
    expect(host.querySelector('[role=alert]')!.textContent).toContain('권한이 없어요');
  });
});

describe('근태 마감 탭 페이지', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); window.location.hash = ''; vi.unstubAllGlobals(); });

  it('근무 집계가 첫 탭이고, 월 마감 권한이 없으면 월 마감 탭은 숨긴다', async () => {
    vi.stubGlobal('fetch', vi.fn(async () => new Response(JSON.stringify({ from: '2099-04-01', to: '2099-04-30', depts: [], lockedMonths: [], employees: [] }), { status: 200 })));
    await act(async () => root.render(<AttendanceClosing permissions={['EMP_READ_ALL']} toast={() => {}} today="2099-04-10" />));
    await flush();
    expect(host.textContent).toContain('사원별 합계');
    expect(host.textContent).not.toContain('월 마감');
  });

  it('월 마감 탭의 "근무 집계 보기"는 같은 달의 근무 집계 탭으로 넘어간다', async () => {
    // 근무 집계 URL만 정상 응답, 월 마감 API는 오류로 돌려 그 탭의 오류 표시 경로를 탄다.
    vi.stubGlobal('fetch', vi.fn(async (url: string) => (url.includes('/daily-summaries/')
      ? new Response(JSON.stringify({ from: '2099-02-01', to: '2099-02-28', depts: [], lockedMonths: [], employees: [] }), { status: 200 })
      : new Response(JSON.stringify({ message: '테스트' }), { status: 500 }))));
    window.location.hash = 'attendanceClosing?tab=close&month=2099-02';
    await act(async () => root.render(<AttendanceClosing permissions={['EMP_READ_ALL', 'ATTENDANCE_CLOSE']} toast={() => {}} today="2099-04-10" />));
    await flush();
    await click(button(host, '근무 집계 보기'));
    await flush();
    expect(host.textContent).toContain('사원별 합계');
    expect(window.location.hash).toBe('#attendanceClosing?tab=summary&month=2099-02');
  });

  it('주소 tab=summary&month 로 그 달의 근무 집계를 연다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({ from: '2099-02-01', to: '2099-02-28', depts: [], lockedMonths: [], employees: [] }), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    window.location.hash = 'attendanceClosing?tab=summary&month=2099-02';
    await act(async () => root.render(<AttendanceClosing permissions={['EMP_READ_ALL', 'ATTENDANCE_CLOSE']} toast={() => {}} today="2099-04-10" />));
    await flush();
    const urls = (fetchMock.mock.calls as unknown as [string][]).map((c) => c[0]);
    expect(urls.some((u) => u.includes('/daily-summaries/board?from=2099-02-01&to=2099-02-28'))).toBe(true);
  });
});

describe('근무 집계 담당자 수정 (#315)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.unstubAllGlobals(); });

  const render = async (api: DailySummaryApi, permissions: string[], toast: (t: string) => void = () => {}) => {
    await act(async () => root.render(<AttendanceSummaryTab api={api} toast={toast} permissions={permissions} month="2099-03" />));
    await flush();
  };
  const type = (label: string, value: string) => act(async () => {
    const el = document.querySelector(`[aria-label="${label}"]`) as HTMLInputElement | HTMLSelectElement;
    const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
  });

  it('API 는 수정·취소·가져오기 경로를 부르고 법인 코드를 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify({}), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpDailySummaryApi.setOverride({ empId: 1, date: '2099-03-02', item: 'OVERTIME', minutes: 30, reason: '가짜 사유' });
    await httpDailySummaryApi.cancelOverride({ empId: 1, date: '2099-03-02', item: 'OVERTIME', reason: '가짜 사유' });
    await httpDailySummaryApi.overrideImport.preview(new File(['a'], 'a.csv'));
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => `${c[1].method} ${c[0]}`)).toEqual([
      'POST /api/attendance/daily-summaries/overrides', 'POST /api/attendance/daily-summaries/overrides/cancel', 'POST /api/imports/work-summary-overrides/preview',
    ]);
    expect(calls.every((c) => !c[0].includes('enterCd') && !String(c[1].body ?? '').includes('enterCd'))).toBe(true);
  });

  it('칸을 고치면 수정 값이 우선하고 색으로 표시되며, 수정 취소로 계산값에 돌아간다', async () => {
    const api = createMockDailySummaryApi({ employees: [EMP_A, EMP_B] });
    const toast = vi.fn();
    await render(api, ['EMP_READ_ALL', 'EMP_WRITE'], toast);
    await click(button(host, '날짜 보기'));
    await click(button(host, '고치기'));
    await type('항목', 'OVERTIME');
    await type('값(분)', '120');
    expect(button(document.body, '수정 저장').disabled).toBe(true); // 사유 필수
    await type('사유', '가짜 출장 보정');
    await click(button(document.body, '수정 저장'));
    await flush();
    expect(toast).toHaveBeenCalledWith('수정 값을 저장했어요');
    const cell = host.querySelector('[aria-label="가짜사원A 날짜별 집계"] td[data-label="연장"]')!;
    expect(cell.className).toContain('summary-cell--overridden');
    expect(cell.textContent).toContain('2시간');
    expect(cell.getAttribute('title')).toContain('계산값 1시간');
    expect(cell.getAttribute('title')).toContain('가짜 출장 보정');
    expect(host.querySelector('[aria-label="사원별 근무 합계"]')!.textContent).toContain('수정됨');

    // '수정된 것만' 필터: 수정 없는 사원B 는 빠진다
    await click([...host.querySelectorAll('label.check')].find((l) => l.textContent?.includes('수정된 것만'))!.querySelector('input')!);
    expect(host.querySelector('[aria-label="사원별 근무 합계"]')!.textContent).not.toContain('가짜사원B');

    await click(button(host, '날짜 보기'));
    await click(button(host, '고치기'));
    await type('항목', 'OVERTIME');
    await type('사유', '가짜 원복');
    await click(button(document.body, '수정 취소'));
    await flush();
    expect(toast).toHaveBeenCalledWith('계산값으로 되돌렸어요');
    expect(host.querySelector('[aria-label="사원별 근무 합계"]')).toBeNull(); // 수정된 사원이 없어졌다
  });

  it('근태 읽기 전용 기간에도 마지막 달 마감용 수정 저장 버튼은 보인다(#430, 범위는 서버가 검사)', async () => {
    const api = createMockDailySummaryApi({ employees: [EMP_A] });
    await act(async () => root.render(
      <ReadOnlyCtx.Provider value={{ module: 'attendance', until: '2099-12-31' }}>
        <AttendanceSummaryTab api={api} toast={() => {}} permissions={['EMP_READ_ALL', 'EMP_WRITE']} month="2099-03" />
      </ReadOnlyCtx.Provider>,
    ));
    await flush();
    await click(button(host, '날짜 보기'));
    await click(button(host, '고치기'));
    expect(button(document.body, '수정 저장')).toBeDefined();
  });

  it('마감된 근태 월은 고칠 수 없고 마감 후 수정 요청을 안내한다', async () => {
    const api = createMockDailySummaryApi({ employees: [EMP_A], lockedMonths: ['2099-03'] });
    await render(api, ['EMP_READ_ALL', 'EMP_WRITE']);
    await click(button(host, '날짜 보기'));
    await click(button(host, '고치기'));
    expect(document.body.textContent).toContain('마감 후 수정 요청');
    expect(button(document.body, '수정 저장')).toBeUndefined();
    await expect(api.setOverride({ empId: 1, date: '2099-03-02', item: 'WORKED', minutes: 1, reason: 'x' })).rejects.toThrow('마감');
  });

  it('조회 권한만 있으면 고치기·수정 엑셀 가져오기가 보이지 않는다', async () => {
    await render(createMockDailySummaryApi({ employees: [EMP_A] }), ['EMP_READ_ALL']);
    expect(button(host, '수정 엑셀 가져오기')).toBeUndefined();
    await click(button(host, '날짜 보기'));
    expect(button(host, '고치기')).toBeUndefined();
  });
});
