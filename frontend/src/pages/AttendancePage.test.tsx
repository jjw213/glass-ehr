import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData } from '../api';
import { punchApi } from '../api/punches';
import { SupportCtx, SUPPORT_BLOCKED_REASON } from '../state/support';
import type { SupportStatus } from '../api/supportLogin';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #78 근태 화면: 출퇴근 버튼·상태는 Spring 출퇴근 API(api/punches)로, Node attendance 는 쓰지 않는다. 모두 가짜 값. */
vi.mock('../api/punches', async (orig) => {
  const m = await orig<typeof import('../api/punches')>();
  return { ...m, punchApi: m.createMockPunchApi(() => Date.parse('2099-03-02T00:00:00Z')) };
});
vi.mock('../components/WeeklyHoursWidget', () => ({ WeeklyHoursWidget: ({ refreshKey }: { refreshKey: number }) => <p data-testid="weekly">{refreshKey}</p> }));
const data: AppData = {
  me: { loginId: 'emp1', empId: 1, name: '가짜사원', dept: '', role: 'EMPLOYEE', roles: [], permissions: [], enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001', annualLeave: 15 }, companies: [],
  depts: [], legacyDepts: [], dashboard: null, approvals: [], leaves: [], payslips: [], threads: [],
};
vi.mock('../state/store', () => ({ useStore: () => ({ addLeave: vi.fn() }), useData: () => data }));

const { AttendancePage } = await import('./AttendancePage');
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: HTMLElement, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === text)!;
const support: SupportStatus = {
  actorLoginId: 'admin1', actorName: '가짜관리자', subjectLoginId: 'emp1', subjectName: '가짜사원',
  expiresAt: '2099-03-02T10:00:00+09:00', remainingSeconds: 600,
};

describe('AttendancePage 출퇴근 (#78)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('Spring 출퇴근 응답으로 상태를 보여 주고, 기록하면 주간 근로시간을 다시 읽는다', async () => {
    await act(async () => root.render(<AttendancePage />));
    await flush();
    expect(host.textContent).toContain('출근 전');
    expect(host.querySelector('[data-testid="weekly"]')?.textContent).toBe('0');
    await act(async () => button(host, '출근').click());
    await flush();
    expect(host.textContent).toContain('근무 중');
    expect(host.querySelector('[data-testid="weekly"]')?.textContent).toBe('1');
    expect((await punchApi.today()).punches.map((p) => p.type)).toEqual(['IN']);
  });

  it('지원 전환 중에는 Node 세션을 사용하는 휴가 신청을 막고 이유를 보여 준다', async () => {
    await act(async () => root.render(<SupportCtx.Provider value={support}><AttendancePage /></SupportCtx.Provider>));
    const apply = host.querySelector<HTMLButtonElement>('.page-head button')!;
    expect(apply.disabled).toBe(true);
    expect(apply.title).toBe(SUPPORT_BLOCKED_REASON);
    expect(host.querySelector('[role=note]')?.textContent).toBe(SUPPORT_BLOCKED_REASON);
    apply.click();
    expect(host.textContent).not.toContain('결재 올리기');
  });
});
