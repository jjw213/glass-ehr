import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData } from '../api';
import { punchApi } from '../api/punches';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #78 근태 화면: 출퇴근 버튼·상태는 Spring 출퇴근 API(api/punches)로, Node attendance 는 쓰지 않는다. 모두 가짜 값. */
vi.mock('../api/punches', async (orig) => {
  const m = await orig<typeof import('../api/punches')>();
  return { ...m, punchApi: m.createMockPunchApi(() => Date.parse('2099-03-02T00:00:00Z')) };
});
vi.mock('../components/WeeklyHoursWidget', () => ({ WeeklyHoursWidget: ({ refreshKey }: { refreshKey: number }) => <p data-testid="weekly">{refreshKey}</p> }));
vi.mock('../api/leave', async (orig) => {
  const m = await orig<typeof import('../api/leave')>();
  return { ...m, leaveApi: m.createMockLeaveApi() };
});
const data: AppData = {
  me: { loginId: 'emp1', empId: 1, name: '가짜사원', dept: '', role: 'EMPLOYEE', roles: [], permissions: [], enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001' }, companies: [],
  depts: [], dashboard: null, payslips: [], threads: [],
};
const go = vi.fn();
vi.mock('../state/store', () => ({ useStore: () => ({ go }), useData: () => data }));

const { AttendancePage } = await import('./AttendancePage');
const { leaveApi } = await import('../api/leave');
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: HTMLElement, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === text)!;

describe('AttendancePage 출퇴근 (#78)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('Spring 출퇴근 응답으로 상태를 보여 주고, 웹 출근·퇴근 버튼은 숨긴다 (#285)', async () => {
    // #285: 웹 출퇴근 버튼은 화면에서 숨긴다(기록 API 는 유지). 기록 뒤 주간 갱신 콜백은 PunchWidget 테스트가 본다.
    await act(async () => root.render(<AttendancePage />));
    await flush();
    expect(host.textContent).toContain('출근 전');
    expect(host.querySelector('[data-testid="weekly"]')?.textContent).toBe('0');
    expect(button(host, '출근')).toBeUndefined();
    expect(button(host, '퇴근')).toBeUndefined();
    await punchApi.punch('IN');
    expect((await punchApi.today()).punches.map((p) => p.type)).toEqual(['IN']);
  });

});

describe('AttendancePage 휴가 (#79)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); go.mockClear(); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('잔여 연차는 휴가 신청 화면에서만 보여 주고 이 화면에서는 부르지 않는다', async () => {
    const balance = vi.spyOn(leaveApi, 'balance');
    await act(async () => root.render(<AttendancePage />));
    await flush();
    expect(balance).not.toHaveBeenCalled();
    expect(host.querySelector('[aria-label="오늘 쓸 수 있는 연차"]')).toBeNull();
    expect(host.querySelector('h1, .page-head')?.textContent).toContain('오늘 근무');
  });

  it('휴가 신청 버튼은 Spring 휴가 신청 화면으로 보낸다', async () => {
    await act(async () => root.render(<AttendancePage />));
    await act(async () => host.querySelector<HTMLButtonElement>('.page-head button')!.click());
    expect(go).toHaveBeenCalledWith('leaves');
  });
});
