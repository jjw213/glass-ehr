import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockPunchApi, deemedElapsed, elapsedMinutes, formatElapsed, seoulTime, type DeemedToday, type PunchApi } from '../api/punches';
import { createMockRefusalApi } from '../api/leavePromotion';
import { ApiError } from '../api/types';
import { PunchWidget } from './PunchWidget';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/* 시각은 가짜 값(2099년). 2099-03-02 09:00 KST = 00:00Z */
const T0 = Date.parse('2099-03-02T00:00:00Z');
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const buttonByText = (host: HTMLElement, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent === text)!;
const byLabel = (host: HTMLElement, label: string) => host.querySelector(`[aria-label="${label}"]`)?.textContent;

describe('출퇴근 표시 계산', () => {
  it('근무 중이면 서버 시각 보정을 더해 첫 출근부터 센다', () => {
    const t = { firstInAt: '2099-03-02T09:00:00+09:00', lastOutAt: null, working: true };
    // 단말 시계가 10분 늦어도(offset +10분) 서버 기준으로 센다.
    expect(elapsedMinutes(t, T0 + 80 * 60000, 10 * 60000)).toBe(90);
    expect(elapsedMinutes(t, T0 + 59_999, 0)).toBe(0);
  });
  it('퇴근했으면 마지막 퇴근까지이고, 출근이 없으면 null', () => {
    expect(elapsedMinutes({ firstInAt: '2099-03-02T09:00:00+09:00', lastOutAt: '2099-03-02T18:05:00+09:00', working: false }, T0 + 20 * 3600_000, 0)).toBe(545);
    expect(elapsedMinutes({ firstInAt: null, lastOutAt: null, working: false }, T0, 0)).toBeNull();
  });
  it('시간 표시는 서울 기준', () => {
    expect(formatElapsed(545)).toBe('9시간 5분');
    expect(formatElapsed(7)).toBe('7분');
    expect(seoulTime('2099-03-02T00:30:00Z')).toBe('09:30');
  });
});

/* 간주(#333): 근무일정 09:00~18:00, 휴게 12:00~13:00, 소정근로 8시간 */
const DEEMED: DeemedToday = {
  workday: true, contractMinutes: 480,
  works: [{ start: '2099-03-02T09:00:00+09:00', end: '2099-03-02T18:00:00+09:00' }],
  breaks: [{ start: '2099-03-02T12:00:00+09:00', end: '2099-03-02T13:00:00+09:00' }],
};
const at = (hhmm: string) => Date.parse(`2099-03-02T${hhmm}:00+09:00`);

describe('간주 날 근무 경과 계산 (#333)', () => {
  it('일정과 연장근로가 겹치면 한 번만 세고 겹친 휴게도 한 번만 뺀다', () => {
    const works = [{ start: '2099-03-02T17:00:00+09:00', end: '2099-03-02T19:00:00+09:00' }, ...DEEMED.works];
    const day = { ...DEEMED, works };
    expect(deemedElapsed(day, at('19:00'))).toEqual({ state: 'DONE', minutes: 540 });
    const breaks = [...day.breaks, { start: '2099-03-02T12:30:00+09:00', end: '2099-03-02T13:30:00+09:00' }];
    expect(deemedElapsed({ ...day, breaks }, at('17:30'))).toEqual({ state: 'WORKING', minutes: 420 });
  });
  it('시작 전이면 BEFORE, 근무 중이면 시작부터 센다', () => {
    expect(deemedElapsed(DEEMED, at('08:59'))).toEqual({ state: 'BEFORE', minutes: 0 });
    expect(deemedElapsed(DEEMED, at('10:30'))).toEqual({ state: 'WORKING', minutes: 90 });
  });
  it('휴게 중에는 늘지 않고 휴게를 뺀다', () => {
    expect(deemedElapsed(DEEMED, at('12:30'))).toEqual({ state: 'BREAK', minutes: 180 });
    expect(deemedElapsed(DEEMED, at('14:00'))).toEqual({ state: 'WORKING', minutes: 240 });
  });
  it('일정이 끝나면 소정근로 8시간에서 멈춘다', () => {
    expect(deemedElapsed(DEEMED, at('18:00'))).toEqual({ state: 'DONE', minutes: 480 });
    expect(deemedElapsed(DEEMED, at('23:00'))).toEqual({ state: 'DONE', minutes: 480 });
  });
  it('근무일이 아니면 NOT_WORKDAY', () => {
    expect(deemedElapsed({ workday: false, works: [], breaks: [], contractMinutes: 0 }, at('10:00')).state).toBe('NOT_WORKDAY');
  });
});

describe('가짜 출퇴근 API (backend PunchRules 와 같은 판정)', () => {
  it('중복 출근과 출근 없는 퇴근을 저장하고 표시한다', async () => {
    let now = T0;
    const api = createMockPunchApi(() => now);
    expect((await api.punch('OUT')).check).toBe('OUT_WITHOUT_IN');
    now += 60_000;
    expect((await api.punch('IN')).check).toBeNull();
    expect((await api.punch('IN')).check).toBe('DUPLICATE_IN');
    now += 60 * 60000;
    expect((await api.punch('OUT')).check).toBeNull();
    const t = await api.today();
    expect(t.punches).toHaveLength(4);
    expect(t.firstInAt).toBe('2099-03-02T09:01:00+09:00');
    expect(t.lastOutAt).toBe('2099-03-02T10:01:00+09:00');
    expect(t.working).toBe(false);
    expect(t.elapsedMinutes).toBe(60);
  });
});

describe('대시보드 출퇴근 위젯', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.useRealTimers(); });

  const deemedApi = (serverNow: string, deemed: DeemedToday): PunchApi => ({
    today: async () => ({ serverNow, workDate: '2099-03-02', firstInAt: null, lastOutAt: null, working: false,
      elapsedMinutes: null, punches: [], deemed }),
    punch: async () => { throw new Error('간주'); },
  });

  it('간주 날은 서버 시각 기준으로 근무일정부터 휴게를 빼고 세고 간주근로 표시를 붙인다', async () => {
    // 단말 시계가 30분 늦어도 서버 시각(14:00)으로 센다.
    const device = at('13:30');
    await act(async () => root.render(<PunchWidget api={deemedApi('2099-03-02T14:00:00+09:00', DEEMED)} now={() => device} />));
    await flush();
    expect(byLabel(host, '근무 경과 시간')).toBe('4시간 0분');
    expect(byLabel(host, '오늘 근무일정')).toBe('09:00~18:00');
    expect(host.textContent).toContain('간주근로');
    expect(host.textContent).not.toContain('출근 전');
  });

  it('정규 일정 뒤에 조기 연장근로가 와도 전체 범위와 경과 시간을 표시한다', async () => {
    const early = { start: '2099-03-02T07:00:00+09:00', end: '2099-03-02T09:00:00+09:00' };
    const api = deemedApi('2099-03-02T08:00:00+09:00', { ...DEEMED, works: [...DEEMED.works, early] });
    await act(async () => root.render(<PunchWidget api={api} now={() => at('08:00')} />));
    await flush();
    expect(byLabel(host, '오늘 근무일정')).toBe('07:00~18:00');
    expect(byLabel(host, '근무 경과 시간')).toBe('1시간 0분');
  });

  it('간주 날 시작 전·휴게 중·종료 후·근무일 아님을 표시한다', async () => {
    const show = async (server: string, deemed: DeemedToday = DEEMED) => {
      const n = Date.parse(server);
      await act(async () => root.render(<PunchWidget key={server} api={deemedApi(server, deemed)} now={() => n} />));
      await flush();
      return byLabel(host, '근무 경과 시간');
    };
    expect(await show('2099-03-02T08:30:00+09:00')).toBe('시작 전');
    expect(await show('2099-03-02T12:10:00+09:00')).toBe('3시간 0분 · 휴게 중');
    expect(await show('2099-03-02T21:00:00+09:00')).toBe('8시간 0분');
    expect(await show('2099-03-02T10:00:00+09:00', { workday: false, works: [], breaks: [], contractMinutes: 0 })).toBe('근무일 아님');
  });

  it('출근하면 오늘 출근 시각과 경과 시간을 보여 준다', async () => {
    let now = T0;
    const api = createMockPunchApi(() => now);
    await act(async () => root.render(<PunchWidget showButtons api={api} now={() => now} />));
    await flush();
    expect(byLabel(host, '오늘 출근 시각')).toBe('—');
    expect(host.textContent).toContain('출근 전');
    await act(async () => buttonByText(host, '출근').click());
    await flush();
    expect(byLabel(host, '오늘 출근 시각')).toBe('09:00');
    expect(host.textContent).toContain('근무 중');
    expect(host.querySelector('[role="status"]')?.textContent).toContain('출근 09:00 기록했어요');
    now += 125 * 60000;
    await act(async () => root.render(<PunchWidget showButtons api={api} now={() => now} />));
    await flush();
    expect(byLabel(host, '근무 경과 시간')).toBe('2시간 5분');
  });

  it('출근 → 퇴근 → 퇴근 취소(다시 퇴근) 흐름을 Spring 응답 상태로 보여 준다 (#78)', async () => {
    let now = T0;
    const api = createMockPunchApi(() => now);
    await act(async () => root.render(<PunchWidget showButtons api={api} now={() => now} />));
    await flush();
    expect(host.textContent).toContain('출근 전');
    await act(async () => buttonByText(host, '출근').click());
    await flush();
    expect(host.textContent).toContain('근무 중');
    now += 60 * 60000;
    await act(async () => buttonByText(host, '퇴근').click());
    await flush();
    expect(host.textContent).toContain('퇴근');
    expect(host.textContent).not.toContain('근무 중');
    expect(byLabel(host, '퇴근 시각')).toBe('10:00');
    // 원시 기록은 지우지 않으므로 잘못 누른 퇴근은 다시 퇴근해 마지막 퇴근으로 바꾼다.
    expect(host.querySelector('[aria-label="퇴근 취소 안내"]')).not.toBeNull();
    now += 2 * 60 * 60000;
    await act(async () => buttonByText(host, '퇴근').click());
    await flush();
    expect(byLabel(host, '퇴근 시각')).toBe('12:00');
    expect(byLabel(host, '근무 경과 시간')).toBe('3시간 0분');
    expect(host.querySelector('[role="status"]')?.textContent).toContain('퇴근 12:00 기록했어요');
    expect((await api.today()).punches.map((p) => p.type)).toEqual(['IN', 'OUT', 'OUT']);
  });

  it('단말 시계가 틀려도 서버 시각 기준으로 경과 시간을 센다', async () => {
    const server = createMockPunchApi(() => T0);
    await server.punch('IN');
    const api: PunchApi = { today: () => server.today(), punch: (t) => server.punch(t) };
    // 단말은 서버보다 3시간 빠르다.
    const device = () => T0 + 3 * 3600_000;
    await act(async () => root.render(<PunchWidget showButtons api={api} now={device} />));
    await flush();
    expect(byLabel(host, '근무 경과 시간')).toBe('0분');
  });

  it('출근 없이 퇴근하면 서버 안내 문구를 보여 준다', async () => {
    const api = createMockPunchApi(() => T0);
    await act(async () => root.render(<PunchWidget showButtons api={api} now={() => T0} />));
    await flush();
    await act(async () => buttonByText(host, '퇴근').click());
    await flush();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('출근 기록이 없어');
  });

  it('출퇴근 저장 후 주간 현황 갱신 콜백을 호출한다', async () => {
    const api = createMockPunchApi(() => T0);
    const onPunched = vi.fn();
    await act(async () => root.render(<PunchWidget showButtons api={api} now={() => T0} onPunched={onPunched} />));
    await flush();
    await act(async () => buttonByText(host, '출근').click());
    await flush();
    expect(onPunched).toHaveBeenCalledOnce();
  });

  it('타각 없이 화면을 열어 둬도 다음 30초 갱신 때 수동 통지를 확인할 수 있다', async () => {
    vi.useFakeTimers();
    const now = () => Date.parse('2099-01-01T09:00:00+09:00');
    const admin = createMockRefusalApi([{ empId: 1, empNo: 'TEST', name: '가상사원', firstInAt: null, notice: null }]);
    let mine = createMockRefusalApi();
    const refusalApi = {
      refusalMine: () => mine.refusalMine(),
      ackRefusal: (id: number) => mine.ackRefusal(id),
    };
    await act(async () => root.render(<PunchWidget showButtons api={createMockPunchApi(now)} now={now} refusalApi={refusalApi} />));
    expect(byLabel(host, '연차 사용 시기 지정일 통지')).toBeUndefined();
    const notice = await admin.manualRefusal(1);
    mine = createMockRefusalApi([], notice);
    await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
    expect(byLabel(host, '연차 사용 시기 지정일 통지')).toContain(notice.noticeText);
    await act(async () => buttonByText(host, '확인했어요').click());
    expect(byLabel(host, '통지 확인 시각')).toContain('09:05');
  });

  it('자정이 지나면 서버의 새 날짜 기록을 다시 보여 준다', async () => {
    vi.useFakeTimers();
    let ms = Date.parse('2099-03-02T23:59:45+09:00');
    const api = createMockPunchApi(() => ms);
    await api.punch('IN');
    const now = () => ms;
    await act(async () => root.render(<PunchWidget showButtons api={api} now={now} />));
    expect(host.textContent).toContain('2099-03-02');
    expect(host.textContent).toContain('근무 중');
    ms += 30_000;
    await act(async () => { await vi.advanceTimersByTimeAsync(30_000); });
    expect(host.textContent).toContain('2099-03-03');
    expect(host.textContent).toContain('출근 전');
    expect(byLabel(host, '오늘 출근 시각')).toBe('—');
  });

  it('불러오기에 실패하면 오류와 다시 불러오기를 보여 주고 버튼을 잠근다', async () => {
    const api: PunchApi = { today: () => Promise.reject(new Error('사원과 연결된 계정만 출퇴근을 기록할 수 있어요')), punch: () => Promise.reject(new Error('x')) };
    await act(async () => root.render(<PunchWidget showButtons api={api} />));
    await flush();
    expect(host.querySelector('[role="alert"]')?.textContent).toContain('사원과 연결된 계정만');
    expect(buttonByText(host, '출근').disabled).toBe(true);
  });

  const GPS = { enabled: true, consented: false, consentVersion: 'v1', accuracyLimitM: 100, outsideAllowed: true };
  const LOC = { latitude: 37.5, longitude: 127.0, accuracy: 20, measuredAt: '2099-03-02T00:00:00Z' };
  const labels = () => Array.from(host.querySelectorAll('button')).map((b) => b.textContent);

  it('휴대폰 GPS 정책이 아니면 휴대폰 화면에도 버튼이 없다 (#73)', async () => {
    const api = createMockPunchApi(() => T0);
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone />));
    await flush();
    expect(labels()).not.toContain('출근');
  });

  it('휴대폰 GPS 정책이어도 PC 화면에는 버튼 없이 안내만 보인다 (#73)', async () => {
    const api = createMockPunchApi(() => T0, { ...GPS, consented: true });
    const locate = vi.fn();
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone={false} showButtons locate={locate} />));
    await flush();
    expect(labels()).not.toContain('출근');
    expect(host.querySelector('[aria-label="휴대폰 출퇴근 안내"]')).not.toBeNull();
    expect(locate).not.toHaveBeenCalled();
  });

  it('철회 후 오늘 조회가 실패해도 위치 없이 기록한다', async () => {
    const api = createMockPunchApi(() => T0, { ...GPS, consented: true });
    const locate = vi.fn();
    const mobile = vi.spyOn(api, 'punchMobile');
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone locate={locate} />));
    vi.spyOn(api, 'today').mockRejectedValueOnce(new Error('조회 실패'));
    await act(async () => buttonByText(host, '위치정보 동의 철회').click());
    expect(host.textContent).toContain('조회 실패');
    await act(async () => buttonByText(host, '출근').click());
    expect(locate).not.toHaveBeenCalled();
    expect(mobile).toHaveBeenCalledWith(expect.objectContaining({ location: null, locationError: 'NO_CONSENT' }));
  });

  it('동의서 조회 중과 실패 시 동의를 막고 위치 없이 출근하거나 문안을 다시 받을 수 있다', async () => {
    const api = createMockPunchApi(() => T0, { ...GPS });
    const locate = vi.fn();
    let fail!: () => void;
    api.consent = vi.fn(api.consent!).mockImplementationOnce(() => new Promise((_, reject) => {
      fail = () => reject(new Error('조회 실패'));
    }));
    const save = vi.spyOn(api, 'setConsent');
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone locate={locate} />));
    expect(buttonByText(host, '동의').disabled).toBe(true);
    await act(async () => fail());
    expect(buttonByText(host, '동의').disabled).toBe(true);
    await act(async () => buttonByText(host, '동의').click());
    expect(save).not.toHaveBeenCalled();
    await act(async () => buttonByText(host, '출근').click());
    expect(locate).not.toHaveBeenCalled();
    expect(host.textContent).toContain('동의하지 않아');
    await act(async () => buttonByText(host, '동의서 다시 불러오기').click());
    expect(host.textContent).toContain('위도·경도·정확도·측정 시각');
    expect(buttonByText(host, '동의').disabled).toBe(false);
  });

  it('타각 위치 지도를 켠 법인에서만 동의 문안에 지도 제공자 전달 문장과 변경일을 보인다 (#448)', async () => {
    const off = createMockPunchApi(() => T0, { ...GPS });
    await act(async () => root.render(<PunchWidget api={off} now={() => T0} phone locate={vi.fn()} />));
    await flush();
    const box = () => host.querySelector('[aria-label="위치정보 수집 동의"]')?.textContent ?? '';
    expect(box()).not.toContain('OpenStreetMap');
    expect(box()).not.toContain('문안 변경일');
    expect(box()).not.toContain('다시 동의');

    const on = createMockPunchApi(() => T0, { ...GPS });
    const base = await on.consent!();
    on.consent = vi.fn(async () => ({ ...base, version: 'v2',
      history: [{ consentId: 1, version: 'v1', action: 'AGREE' as const, actedAt: '2026-12-01T09:00:00' }],
      text: `${base.text}\n5. 관리자가 타각 위치를 지도로 볼 때 지도 제공자(OpenStreetMap)에 좌표가 전달돼요.`, textChangedOn: '2026-12-26' }));
    await act(async () => root.render(<></>));
    await act(async () => root.render(<PunchWidget api={on} now={() => T0} phone locate={vi.fn()} />));
    await flush();
    expect(box()).toContain('지도 제공자(OpenStreetMap)에 좌표가 전달돼요');
    expect(box()).toContain('문안 변경일: 2026-12-26');
    expect(box()).toContain('(v2)');
    expect(box()).toContain('동의서 문안이 바뀌어 다시 동의해야 위치가 기록돼요');
  });

  it('화면을 연 동안 문안 버전이 바뀌면 새 문안을 다시 불러오고 그 전에는 동의를 막는다 (#448)', async () => {
    vi.useFakeTimers();
    const tick = (ms: number) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
    const gps = { ...GPS };
    const api = createMockPunchApi(() => T0, gps);
    const base = await api.consent!();
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone locate={vi.fn()} />));
    await tick(0);
    const box = () => host.querySelector('[aria-label="위치정보 수집 동의"]')?.textContent ?? '';
    expect(box()).toContain('(v1)');

    // 관리자가 지도를 켜 문안이 v2 로 바뀜 → 다음 30초 갱신에서 버전이 달라진 것을 안다
    let resolve!: (c: typeof base) => void;
    api.consent = vi.fn(() => new Promise<typeof base>((r) => { resolve = r; }));
    gps.consentVersion = 'v2';
    await tick(30_000);
    expect(api.consent).toHaveBeenCalledTimes(1);
    expect(box()).not.toContain('(v1)');
    expect(buttonByText(host, '동의').disabled).toBe(true);

    await act(async () => resolve({ ...base, version: 'v2', text: `${base.text}\n5. 지도 제공자(OpenStreetMap)에 좌표가 전달돼요.` }));
    await tick(0);
    expect(box()).toContain('(v2)');
    expect(box()).toContain('OpenStreetMap');
    expect(buttonByText(host, '동의').disabled).toBe(false);
  });

  it('동의할 때 보여 준 문안 버전을 보내고, 서버가 409(문안 바뀜)면 새 문안을 다시 불러온다 (#448)', async () => {
    const gps = { ...GPS };
    const api = createMockPunchApi(() => T0, gps);
    const base = await api.consent!();
    const save = vi.fn(async () => { throw new ApiError(409, '동의 문안이 바뀌었어요. 새 문안을 읽고 다시 동의해 주세요'); });
    api.setConsent = save;
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone locate={vi.fn()} />));
    await flush();
    const box = () => host.querySelector('[aria-label="위치정보 수집 동의"]')?.textContent ?? '';
    expect(box()).toContain('(v1)');

    // 그사이 관리자가 지도를 켬 — 서버는 v2 를 요구한다
    gps.consentVersion = 'v2';
    api.consent = vi.fn(async () => ({ ...base, version: 'v2', text: `${base.text}\n5. 지도 제공자(OpenStreetMap)에 좌표가 전달돼요.` }));
    await act(async () => buttonByText(host, '동의').click());
    await flush();
    expect(save).toHaveBeenCalledWith(true, 'v1');
    expect(host.textContent).toContain('동의 문안이 바뀌었어요');
    expect(box()).toContain('(v2)');
    expect(box()).toContain('OpenStreetMap');
  });

  it('동의 전에는 위치를 요청하지 않고 위치 없이 기록한다 (#73)', async () => {
    const api = createMockPunchApi(() => T0, { ...GPS });
    const locate = vi.fn(async () => ({ location: LOC, error: null }));
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone locate={locate} />));
    await flush();
    expect(host.querySelector('[aria-label="위치정보 수집 동의"]')?.textContent).toContain('위도·경도·정확도·측정 시각');
    await act(async () => buttonByText(host, '출근').click());
    await flush();
    expect(locate).not.toHaveBeenCalled();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('동의하지 않아');
    expect((await api.today()).punches[0].geoStatus).toBe('NO_CONSENT');
  });

  it('동의하면 위치를 재서 보내고, 철회하면 다시 요청하지 않는다 (#73)', async () => {
    let now = T0;
    const api = createMockPunchApi(() => now, { ...GPS });
    const locate = vi.fn(async () => ({ location: LOC, error: null }));
    await act(async () => root.render(<PunchWidget api={api} now={() => now} phone locate={locate} />));
    await flush();
    await act(async () => buttonByText(host, '동의').click());
    await flush();
    await act(async () => buttonByText(host, '출근').click());
    await flush();
    expect(locate).toHaveBeenCalledOnce();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('출근 09:00 기록했어요');
    await act(async () => buttonByText(host, '위치정보 동의 철회').click());
    await flush();
    now += 60_000;
    await act(async () => buttonByText(host, '퇴근').click());
    await flush();
    expect(locate).toHaveBeenCalledOnce();
    const c = await api.consent!();
    expect(c.history.map((h) => h.action)).toEqual(['WITHDRAW', 'AGREE']);
    expect((await api.today()).punches.map((p) => p.geoStatus)).toEqual(['INSIDE', 'NO_CONSENT']);
  });

  it('위치 권한이 거부되면 UNAVAILABLE 로 기록한다 (#73)', async () => {
    const api = createMockPunchApi(() => T0, { ...GPS, consented: true });
    const locate = vi.fn(async () => ({ location: null, error: 'PERMISSION_DENIED' }));
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone locate={locate} />));
    await flush();
    await act(async () => buttonByText(host, '출근').click());
    await flush();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('위치를 받지 못해');
  });

  it('정확도가 기준보다 나쁘면 재측정을 안내하고, 다시 재면 기록한다 (#73)', async () => {
    const api = createMockPunchApi(() => T0, { ...GPS, consented: true });
    const locate = vi.fn(async () => ({ location: { ...LOC, accuracy: 350 }, error: null }));
    await act(async () => root.render(<PunchWidget api={api} now={() => T0} phone locate={locate} />));
    await flush();
    await act(async () => buttonByText(host, '출근').click());
    await flush();
    expect(host.querySelector('[role="status"]')?.textContent).toContain('다시 측정');
    expect((await api.today()).punches).toHaveLength(0);
    await act(async () => buttonByText(host, '다시 측정해서 기록').click());
    await flush();
    expect(locate).toHaveBeenCalledTimes(2);
    expect((await api.today()).punches[0].geoStatus).toBe('UNCERTAIN');
    expect(labels()).not.toContain('다시 측정해서 기록');
  });

  it('기본(웹 화면)은 출근·퇴근 버튼을 숨기고 기록 현황만 보여 준다 (#285)', async () => {
    const server = createMockPunchApi(() => T0);
    await server.punch('IN');
    await act(async () => root.render(<PunchWidget api={server} now={() => T0} />));
    await flush();
    expect(byLabel(host, '오늘 출근 시각')).toBe('09:00');
    const labels = Array.from(host.querySelectorAll('button')).map((b) => b.textContent);
    expect(labels).not.toContain('출근');
    expect(labels).not.toContain('퇴근');
  });
});
