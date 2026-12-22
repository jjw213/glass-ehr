import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { SupportBanner } from './SupportBanner';
import { SupportLoginStart } from './SupportLoginStart';
import { MyAccountAccess, SupportLoginLogViewer } from '../pages/AccountAccessPage';
import { SupportCtx, SUPPORT_BLOCKED_REASON } from '../state/support';
import { formatRemaining, type SupportDetail, type SupportSession, type SupportStatus } from '../api/supportLogin';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

function type(el: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

const STATUS: SupportStatus = {
  actorLoginId: 'admin', actorName: '김관리', subjectLoginId: 'emp1', subjectName: '박사원',
  expiresAt: '2026-12-03T10:30:00', remainingSeconds: 125,
};

const session = (p: Partial<SupportSession>): SupportSession => ({
  supportId: 1, actorLoginId: 'admin', actorName: '김관리', subjectLoginId: 'emp1', subjectName: '박사원',
  reason: '근태 문의 확인', startedAt: '2026-12-01T09:00:00', expiresAt: '2026-12-01T09:30:00',
  endedAt: '2026-12-01T09:10:00', endReason: 'MANUAL', ...p,
});

const detail = (s: SupportSession): SupportDetail => ({
  session: s,
  actions: [{ actedAt: '2026-12-01T09:05:00', httpMethod: 'PUT', apiPattern: '/api/employees/{id}', targetType: 'EMPLOYEE', targetId: '4',
    result: 'SUCCESS', httpStatus: 200, changeSummary: 'phone: (형식만) → (형식만)' }],
  accesses: [{ accessedAt: '2026-12-01T09:06:00', source: 'RRN', item: 'RRN', action: 'VIEW', targetEmpId: 4, result: 'SUCCESS' }],
});

let host: HTMLDivElement;
let root: Root;
beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
afterEach(() => { act(() => root.unmount()); host.remove(); vi.useRealTimers(); });

const render = (ui: ReactNode, support: SupportStatus | null = null) =>
  act(async () => root.render(<SupportCtx.Provider value={support}>{ui}</SupportCtx.Provider>));
const button = (text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.includes(text))!;

describe('지원 전환 상단 띠', () => {
  it('전환 중이 아니면 아무것도 그리지 않는다', async () => {
    await render(<SupportBanner status={null} api={{ end: vi.fn() }} onEnded={vi.fn()} />);
    expect(host.textContent).toBe('');
  });

  it('대상자 이름·관리자·남은 시간을 보이고 종료 버튼으로 끝낸다', async () => {
    const end = vi.fn().mockResolvedValue(undefined);
    const onEnded = vi.fn();
    await render(<SupportBanner status={STATUS} api={{ end }} onEnded={onEnded} />);
    expect(host.textContent).toContain('박사원님으로 보는 중');
    expect(host.textContent).toContain('관리자 김관리');
    expect(host.textContent).toContain('남은 시간 2:05');
    await act(async () => { button('전환 종료').click(); });
    await flush();
    expect(end).toHaveBeenCalledTimes(1);
    expect(onEnded).toHaveBeenCalledTimes(1);
  });

  it('남은 시간이 0이 되면 한 번만 종료를 요청한다(이미 끝난 409여도 돌아간다)', async () => {
    vi.useFakeTimers();
    const end = vi.fn().mockRejectedValue(new Error('SUPPORT_ENDED'));
    const onEnded = vi.fn();
    await render(<SupportBanner status={{ ...STATUS, remainingSeconds: 2 }} api={{ end }} onEnded={onEnded} />);
    await act(async () => { vi.advanceTimersByTime(3000); });
    await act(async () => { await Promise.resolve(); });
    expect(end).toHaveBeenCalledTimes(1);
    expect(onEnded).toHaveBeenCalledTimes(1);
  });

  it('남은 시간 형식', () => {
    expect(formatRemaining(0)).toBe('0:00');
    expect(formatRemaining(-5)).toBe('0:00');
    expect(formatRemaining(1800)).toBe('30:00');
  });
});

describe('전환 시작(관리자)', () => {
  const ELIGIBLE = () => vi.fn().mockResolvedValue({ eligible: true, reason: null, nextStep: null });
  const submit = async (text: string) => {
    type(host.querySelector('form input') as HTMLInputElement, text);
    await act(async () => { host.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })); });
    await flush();
  };

  it('사원 미연결 관리자는 이유와 다음 할 일을 보고 검색이 막힌다', async () => {
    const eligibility = vi.fn().mockResolvedValue({
      eligible: false, reason: '사원과 연결된 계정만 지원 전환을 할 수 있어요',
      nextStep: '관리자 계정에 사원을 연결하려면 운영 담당자에게 이 계정의 사원 연결을 요청해 주세요',
    });
    const candidates = vi.fn();
    await render(<SupportLoginStart api={{ eligibility, candidates, start: vi.fn() }} onStarted={vi.fn()} />);
    await flush();
    const note = host.querySelector('[role=status]')!;
    expect(note.textContent).toContain('사원과 연결된 계정만 지원 전환을 할 수 있어요');
    expect(note.textContent).toContain('관리자 계정에 사원을 연결하려면');
    expect((host.querySelector('form input') as HTMLInputElement).disabled).toBe(true);
    await submit('박');
    expect(button('검색').disabled).toBe(true);
    expect(button('검색').title).toBe('사원과 연결된 계정만 지원 전환을 할 수 있어요');
    expect(candidates).not.toHaveBeenCalled();
  });

  it('검색에서 빠진 사람을 이유별 인원수로 보인다', async () => {
    const candidates = vi.fn().mockResolvedValue({ candidates: [], excluded: [
      { reason: 'NOT_LOWER', label: '권한이 같거나 넓어서', count: 2 },
      { reason: 'NO_ACCOUNT', label: '로그인 계정이 없어서', count: 3 },
      { reason: 'RETIRED', label: '퇴직해서', count: 1 },
    ] });
    await render(<SupportLoginStart api={{ eligibility: ELIGIBLE(), candidates, start: vi.fn() }} onStarted={vi.fn()} />);
    await flush();
    expect(host.querySelector('[role=status]')).toBeNull();
    await submit('박');
    expect(host.textContent).toContain('전환할 수 있는 사용자가 없어요');
    const lines = [...host.querySelectorAll('[aria-label="검색에서 빠진 사람"] li')].map((li) => li.textContent);
    expect(lines).toEqual(['권한이 같거나 넓어서 2명 제외', '로그인 계정이 없어서 3명 제외', '퇴직해서 1명 제외']);
  });

  it('사용자 검색 → 선택 → 사유 입력 → 전환', async () => {
    const candidates = vi.fn().mockResolvedValue({ candidates: [{ loginId: 'emp1', empId: 4, empNo: 'E004', name: '박사원' }], excluded: [] });
    const start = vi.fn().mockResolvedValue(undefined);
    const onStarted = vi.fn();
    await render(<SupportLoginStart api={{ eligibility: ELIGIBLE(), candidates, start }} onStarted={onStarted} />);
    await flush();
    type(host.querySelector('form input') as HTMLInputElement, '박');
    await act(async () => { host.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })); });
    await flush();
    expect(candidates).toHaveBeenCalledWith('박');
    await act(async () => { (host.querySelector('input[type=radio]') as HTMLInputElement).click(); });
    type(host.querySelector('textarea')!, '짧음');
    await act(async () => { button('박사원님으로 전환').click(); });
    expect(start).not.toHaveBeenCalled();
    expect(host.querySelector('[role=alert]')?.textContent).toContain('5자 이상');
    type(host.querySelector('textarea')!, '근태 기록 문의 확인');
    await act(async () => { button('박사원님으로 전환').click(); });
    await flush();
    expect(start).toHaveBeenCalledWith('emp1', '근태 기록 문의 확인');
    expect(onStarted).toHaveBeenCalled();
  });

  it('전환 중에는 버튼을 끄고 이유를 보인다', async () => {
    const eligibility = vi.fn();
    await render(<SupportLoginStart api={{ eligibility, candidates: vi.fn(), start: vi.fn() }} onStarted={vi.fn()} />, STATUS);
    expect(eligibility).not.toHaveBeenCalled();
    expect(button('검색').disabled).toBe(true);
    expect(button('검색').title).toBe(SUPPORT_BLOCKED_REASON);
    expect(button('전환').disabled).toBe(true);
    expect(host.querySelector('[role=note]')?.textContent).toBe(SUPPORT_BLOCKED_REASON);
  });
});

describe('내 계정 접속 기록(대상자)', () => {
  it('내 기록 API만 부르고 세션별 작업 기록을 본다', async () => {
    const s = session({});
    const mine = vi.fn().mockResolvedValue([s]);
    const myDetail = vi.fn().mockResolvedValue(detail(s));
    await render(<MyAccountAccess api={{ mine, myDetail }} />);
    await flush();
    expect(mine).toHaveBeenCalledTimes(1);
    expect(host.textContent).toContain('김관리');
    expect(host.textContent).toContain('근태 문의 확인');
    expect(host.textContent).toContain('관리자가 종료');
    await act(async () => { button('작업 기록').click(); });
    await flush();
    expect(myDetail).toHaveBeenCalledWith(1);
    expect(host.textContent).toContain('PUT /api/employees/{id}');
    expect(host.textContent).toContain('phone: (형식만) → (형식만)');
    expect(host.textContent).toContain('개인정보 열람 (1건)');
  });

  it('남의 기록(404)은 상세를 보이지 않고 오류만 보인다', async () => {
    const mine = vi.fn().mockResolvedValue([session({ supportId: 9 })]);
    const myDetail = vi.fn().mockRejectedValue(new Error('요청에 실패했어요 (404)'));
    await render(<MyAccountAccess api={{ mine, myDetail }} />);
    await flush();
    await act(async () => { button('작업 기록').click(); });
    await flush();
    expect(host.querySelector('[role=alert]')?.textContent).toContain('404');
    expect(host.textContent).not.toContain('데이터 변경');
  });

  it('현재 열어 둔 전환보다 늦게 도착한 상세 응답은 무시한다', async () => {
    const first = session({ supportId: 1, actorName: '첫 관리자' });
    const second = session({ supportId: 2, actorName: '둘째 관리자' });
    const firstResponse = deferred<SupportDetail>();
    const secondResponse = deferred<SupportDetail>();
    const myDetail = vi.fn((id: number) => id === 1 ? firstResponse.promise : secondResponse.promise);
    await render(<MyAccountAccess api={{ mine: vi.fn().mockResolvedValue([first, second]), myDetail }} />);
    await flush();
    const detailButtons = [...host.querySelectorAll('button')].filter((b) => b.textContent?.includes('작업 기록'));
    await act(async () => { detailButtons[0].click(); detailButtons[1].click(); });
    await act(async () => { secondResponse.resolve(detail(second)); await secondResponse.promise; });
    expect(host.querySelector('.support-detail')?.getAttribute('aria-label')).toBe('전환 2 작업 기록');
    await act(async () => { firstResponse.resolve(detail(first)); await firstResponse.promise; });
    expect(host.querySelector('.support-detail')?.getAttribute('aria-label')).toBe('전환 2 작업 기록');
  });

  it('상세 요청 중 닫은 전환의 응답은 다시 열지 않는다', async () => {
    const s = session({});
    const response = deferred<SupportDetail>();
    await render(<MyAccountAccess api={{ mine: vi.fn().mockResolvedValue([s]), myDetail: vi.fn().mockReturnValue(response.promise) }} />);
    await flush();
    await act(async () => { button('작업 기록').click(); });
    await act(async () => { button('작업 기록').click(); });
    await act(async () => { response.resolve(detail(s)); await response.promise; });
    expect(host.querySelector('.support-detail')).toBeNull();
  });

  it('전환 중에는 서버가 막으므로 부르지 않고 이유만 보인다', async () => {
    const mine = vi.fn();
    await render(<MyAccountAccess api={{ mine, myDetail: vi.fn() }} />, STATUS);
    await flush();
    expect(mine).not.toHaveBeenCalled();
    expect(host.querySelector('[role=note]')?.textContent).toBe(SUPPORT_BLOCKED_REASON);
  });
});

describe('전체 전환 기록(관리자)', () => {
  it('끝 날짜를 잘못 수정하면 이전 날짜로 조회하지 않는다', async () => {
    const search = vi.fn().mockResolvedValue({ rows: [], truncated: false });
    await render(<SupportLoginLogViewer api={{ search, detail: vi.fn() }} from="2026-11-03" to="2026-12-03" />);
    await flush();
    await act(async () => { type(host.querySelector<HTMLInputElement>('input[aria-label="끝 날짜"]')!, '2026-13-01'); });
    await act(async () => { button('조회').click(); });
    await flush();
    expect(search).toHaveBeenCalledTimes(1);
  });

  it('조건으로 조회하고 대상자 열을 보인다', async () => {
    const s = session({ supportId: 3, subjectName: '이사원', subjectLoginId: 'emp2', endedAt: null, endReason: null });
    const search = vi.fn().mockResolvedValue({ from: '2026-11-03', to: '2026-12-03', rows: [s], truncated: false });
    const det = vi.fn().mockResolvedValue(detail(s));
    await render(<SupportLoginLogViewer api={{ search, detail: det }} from="2026-11-03" to="2026-12-03" />);
    await flush();
    expect(search).toHaveBeenCalledWith({ from: '2026-11-03', to: '2026-12-03', actorLoginId: '', subjectLoginId: '' });
    expect(host.textContent).toContain('이사원');
    expect(host.textContent).toContain('진행 중');
    await act(async () => { button('작업 기록').click(); });
    await flush();
    expect(det).toHaveBeenCalledWith(3);
  });

  it('조회 조건을 바꾸면 이전 상세와 진행 중인 상세 응답을 버린다', async () => {
    const first = session({ supportId: 1, subjectName: '첫 대상자', subjectLoginId: 'emp1' });
    const second = session({ supportId: 2, subjectName: '둘째 대상자', subjectLoginId: 'emp2' });
    const staleDetail = deferred<SupportDetail>();
    const search = vi.fn()
      .mockResolvedValueOnce({ from: '2026-11-03', to: '2026-12-03', rows: [first], truncated: false })
      .mockResolvedValueOnce({ from: '2026-11-03', to: '2026-12-03', rows: [second], truncated: false });
    const det = vi.fn().mockReturnValue(staleDetail.promise);
    await render(<SupportLoginLogViewer api={{ search, detail: det }} from="2026-11-03" to="2026-12-03" />);
    await flush();
    await act(async () => { button('작업 기록').click(); });

    // 날짜 칸도 DateField(autocomplete="off")라 아이디 칸(maxLength 50)으로 고른다(#264).
    await act(async () => { type(host.querySelector('input[maxlength="50"]') as HTMLInputElement, 'emp2'); });
    await act(async () => { host.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })); });
    await flush();

    expect(host.textContent).toContain('둘째 대상자');
    expect(host.querySelector('.support-detail')).toBeNull();
    await act(async () => { staleDetail.resolve(detail(first)); await staleDetail.promise; });
    expect(host.querySelector('.support-detail')).toBeNull();
  });
});
