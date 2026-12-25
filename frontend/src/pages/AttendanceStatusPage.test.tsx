import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { AppData } from '../api';
import { createMockAttendanceStatusApi, punchQueryString, weekOf } from '../api/attendanceStatus';
import { seoulToday } from '../lib/orgTree';
import css from '../styles/global.css?raw';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #40 근태 현황 화면. 사람·시각은 모두 가짜 값(2099년). */
const data: AppData = {
  me: { loginId: 'emp1', empId: 1, name: '가짜사원', dept: '', role: 'EMPLOYEE', roles: [], permissions: [], enterCd: 'C001', enterName: '가짜법인', homeEnterCd: 'C001' }, companies: [],
  depts: [], dashboard: null, payslips: [], threads: [],
};
const toast = vi.fn();
vi.mock('../state/store', () => ({ useStore: () => ({ toast, go: vi.fn() }), useData: () => data }));
/** #448: Leaflet 대신 호출만 기록하는 가짜(테스트에서 실제 타일 요청을 하지 않는다). */
const leaflet = vi.hoisted(() => {
  const layer = () => { const l = { addTo: () => l, bindTooltip: () => l }; return l; };
  const latLng = (lat: number, lng: number) => ({ lat, lng, toBounds: () => ({}) });
  return {
    latLng: vi.fn(latLng),
    latLngBounds: vi.fn(() => { const b = { extend: () => b }; return b; }),
    map: vi.fn(() => ({ fitBounds: vi.fn(), remove: vi.fn() })),
    tileLayer: vi.fn<(url: string, opts: { attribution: string }) => ReturnType<typeof layer>>(() => layer()),
    circle: vi.fn<(c: unknown, o: unknown) => ReturnType<typeof layer>>(() => layer()),
    circleMarker: vi.fn<(c: unknown, o: unknown) => ReturnType<typeof layer>>(() => layer()),
  };
});
vi.mock('leaflet', () => ({ default: leaflet, ...leaflet }));

const { AttendanceStatusPage } = await import('./AttendanceStatusPage');
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: HTMLElement, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.includes(text))!;

describe('AttendanceStatusPage (#40)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    data.me.permissions = []; toast.mockClear();
    Object.values(leaflet).forEach((f) => f.mockClear());
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('개인 캘린더: 일별 근무시간·연장·휴가를 표시하고 날짜를 누르면 상세를 보여 준다', async () => {
    const api = createMockAttendanceStatusApi();
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await flush();
    const day2 = host.querySelector<HTMLButtonElement>('[aria-label^="2099-03-02"]')!;
    expect(day2.textContent).toContain('9:00');
    expect(day2.textContent).toContain('+1:00');
    expect(host.querySelector('[aria-label^="2099-03-03"]')?.textContent).toContain('연차');
    expect(host.querySelector('.att-totals')?.textContent).toContain('1일');
    // 팀 권한이 없으면 팀 탭이 없다
    expect(button(host, '팀 현황')).toBeUndefined();

    await act(async () => day2.click());
    const detail = host.querySelector('[aria-label="일별 상세"]')!;
    expect(host.textContent).toContain('2099-03-02 상세');
    expect(detail.textContent).toContain('출근08:55');
    expect(detail.textContent).toContain('퇴근19:05');
    expect(detail.textContent).toContain('연장근로1:00');
    expect(day2.getAttribute('aria-selected')).toBe('true');
  });

  it('미확정(계산 전) 간주 값은 흐리게 표시하고 합계에 섞였음을 안내한다 (#333)', async () => {
    const api = createMockAttendanceStatusApi();
    const mine = api.mine.bind(api);
    vi.spyOn(api, 'mine').mockImplementation(async (month) => {
      const m = await mine(month);
      m.days[4] = { ...m.days[4], calculated: false, provisional: true, workedMinutes: 480, overtimeMinutes: 0 };
      m.totals = { ...m.totals, provisional: true };
      return m;
    });
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await flush();
    const day5 = host.querySelector<HTMLButtonElement>('[aria-label^="2099-03-05"]')!;
    expect(day5.classList.contains('provisional')).toBe(true);
    expect(day5.getAttribute('aria-label')).toContain('미확정(계산 전)');
    expect(day5.textContent).toContain('8:00');
    expect(host.querySelector('.att-totals .provisional')).not.toBeNull();
    expect(host.querySelector('[role=note]')?.textContent).toContain('합계에도 포함');
    await act(async () => day5.click());
    expect(host.textContent).toContain('흐린 값은 미확정(계산 전)이에요');
    expect(css).toContain('.att-cal__day.provisional .att-cal__h');
  });

  it('팀 월간 표: 미확정 값 칸과 합계를 흐리게 표시한다 (#333)', async () => {
    data.me.permissions = ['EMP_READ_DEPT'];
    const api = createMockAttendanceStatusApi();
    const teamMonth = api.teamMonth.bind(api);
    vi.spyOn(api, 'teamMonth').mockImplementation(async (deptId, month) => {
      const r = await teamMonth(deptId, month);
      r.employees[0].days[4] = { ...r.employees[0].days[4], workedMinutes: 480, provisional: true };
      r.employees[0].totals = { ...r.employees[0].totals, provisional: true };
      return r;
    });
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '팀 현황').click());
    await flush();
    const cells = host.querySelectorAll('.att-month tbody tr')[0].querySelectorAll('td');
    expect(cells[4].classList.contains('provisional')).toBe(true);
    expect(cells[4].textContent).toContain('8:00');
    expect(host.querySelector('.att-month tbody tr td.provisional[title="미확정 값 포함"]')).not.toBeNull();
    expect(host.textContent).toContain('흐린 값은 미확정(계산 전)이에요');
  });

  it('개인 캘린더 조회가 실패하면 오류를 보여 준다', async () => {
    const api = createMockAttendanceStatusApi();
    vi.spyOn(api, 'mine').mockRejectedValueOnce(new Error('사원과 연결된 계정만 볼 수 있어요'));
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await flush();
    expect(host.querySelector('[role=alert]')?.textContent).toBe('사원과 연결된 계정만 볼 수 있어요');
  });

  it('팀 현황: 오늘 상태 요약과 월간 표를 보여 주고, 부서를 바꾸면 그 부서로 다시 읽는다', async () => {
    data.me.permissions = ['EMP_READ_DEPT'];
    const api = createMockAttendanceStatusApi();
    const teamMonth = vi.spyOn(api, 'teamMonth');
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '팀 현황').click());
    await flush();
    const summary = host.querySelector('[aria-label="오늘 상태 요약"]')!;
    expect(summary.textContent).toContain('근무 중1');
    expect(summary.textContent).toContain('휴가1');
    expect(summary.textContent).toContain('미출근1');
    expect(host.textContent).toContain('가상직원C');
    const table = host.querySelector('.att-month')!;
    expect(table.querySelectorAll('tbody tr')).toHaveLength(2);
    expect(table.textContent).toContain('9:00 (1:00)');
    expect(table.textContent).toContain('연차');

    const select = host.querySelector<HTMLSelectElement>('select[aria-label="부서"]')!;
    await act(async () => { select.value = '11'; select.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    expect(teamMonth).toHaveBeenLastCalledWith(11, expect.stringMatching(/^\d{4}-\d{2}$/));
  });

  it('팀 월간 표: 반차일의 휴가와 실제 근무·연장 시간을 함께 표시한다', async () => {
    data.me.permissions = ['EMP_READ_DEPT'];
    const api = createMockAttendanceStatusApi();
    const teamMonth = api.teamMonth.bind(api);
    vi.spyOn(api, 'teamMonth').mockImplementation(async (deptId, month) => {
      const result = await teamMonth(deptId, month);
      result.employees[1].days[2] = {
        ...result.employees[1].days[2],
        workedMinutes: 240,
        overtimeMinutes: 30,
      };
      return result;
    });

    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '팀 현황').click());
    await flush();

    const halfDayCell = host.querySelectorAll('.att-month tbody tr')[1].querySelectorAll('td')[2];
    expect(halfDayCell.textContent).toContain('4:00 (0:30)');
    expect(halfDayCell.textContent).toContain('연차');
  });

  it('내 달력 날짜 상세: 그날 내 타각 목록과 GPS 판정을 보여 준다 (#394)', async () => {
    const api = createMockAttendanceStatusApi();
    const spy = vi.spyOn(api, 'punches');
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await flush();
    await act(async () => host.querySelector<HTMLButtonElement>('[aria-label^="2099-03-02"]')!.click());
    await flush();
    expect(spy).toHaveBeenLastCalledWith({ from: '2099-03-02', to: '2099-03-02', empId: 1 }, 0);
    const list = host.querySelector('[aria-label="그날 타각"]')!;
    expect(list.querySelectorAll('li')).toHaveLength(3);
    expect(list.textContent).toContain('08:55 출근');
    expect(list.textContent).toContain('반경 밖');
    expect(list.textContent).toContain('거리 850m');
    expect(list.textContent).toContain('중복 출근');
    expect(list.textContent).not.toContain('가상직원B');
  });

  it('타각 기록 탭: 첫 화면은 이번 주, 빠른 필터·출처 필터·쪽 넘기기·CSV (#394)', async () => {
    data.me.permissions = ['EMP_READ_ALL'];
    const api = createMockAttendanceStatusApi();
    const orig = api.punches.bind(api);
    // 가짜 데이터는 2099-03 이라 기간만 바꿔서 돌려준다(요청 조건은 그대로 확인).
    const spy = vi.spyOn(api, 'punches').mockImplementation((q, p) => orig({ ...q, from: '2099-03-01', to: '2099-03-08' }, p));
    const save = vi.fn();
    await act(async () => root.render(<AttendanceStatusPage api={api} save={save} />));
    await act(async () => button(host, '타각 기록').click());
    await flush();
    expect(spy.mock.calls[0][0]).toMatchObject(weekOf(seoulToday()));
    const table = () => host.querySelector('table[aria-label="타각 기록"]')!;
    expect(table().querySelectorAll('tbody tr')).toHaveLength(5);
    expect(table().textContent).toContain('위치 조작 의심');
    expect(table().textContent).toContain('정정 반영');
    expect(table().classList.contains('table--cards')).toBe(true);
    // 휴대폰 카드 첫 줄 = 사원·날짜
    expect(table().querySelector('tbody tr td.table__main')?.textContent).toContain('데모사원');
    expect(table().querySelector('tbody tr td.table__main')?.textContent).toContain('2099-03-02');

    await act(async () => button(host, '반경 밖·정확도 미달만').click());
    await flush();
    expect(spy).toHaveBeenLastCalledWith(expect.objectContaining({ geo: ['OUTSIDE', 'UNCERTAIN'] }), 0);
    expect([...table().querySelectorAll('tbody tr')].map((r) => r.querySelector('td:nth-child(5)')?.textContent)).toEqual(['반경 밖', '정확도 미달']);

    const sel = host.querySelector<HTMLSelectElement>('select[aria-label="출처"]')!;
    await act(async () => { sel.value = 'MOBILE'; sel.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    expect(spy).toHaveBeenLastCalledWith(expect.objectContaining({ source: 'MOBILE', geo: ['OUTSIDE', 'UNCERTAIN'] }), 0);
    expect(table().querySelectorAll('tbody tr')).toHaveLength(2);

    const exportSpy = vi.spyOn(api, 'exportPunches');
    await act(async () => button(host, '내려받기').click());
    await flush();
    expect(exportSpy).toHaveBeenCalledWith(expect.objectContaining({ source: 'MOBILE', geo: ['OUTSIDE', 'UNCERTAIN'] }));
    expect(save).toHaveBeenCalledTimes(1);
    expect(toast).toHaveBeenLastCalledWith('내려받았어요. 내려받기 기록이 남아요');
  });

  it('위치 보기: 권한이 없으면 본인 타각에만 버튼이 있고 사유 없이 바로 연다 (#395)', async () => {
    data.me.permissions = ['EMP_READ_ALL'];
    const api = createMockAttendanceStatusApi();
    const orig = api.punches.bind(api);
    vi.spyOn(api, 'punches').mockImplementation((q, p) => orig({ ...q, from: '2099-03-01', to: '2099-03-08' }, p));
    const loc = vi.spyOn(api, 'punchLocation');
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '타각 기록').click());
    await flush();
    const rows = [...host.querySelectorAll('table[aria-label="타각 기록"] tbody tr')];
    // 좌표가 있는 행: 2·3(본인), 4(다른 사원). 권한이 없으면 4번엔 버튼이 없다
    expect(rows.map((r) => r.textContent?.includes('위치 보기'))).toEqual([false, true, true, false, false]);
    await act(async () => [...rows[1].querySelectorAll('button')].find((b) => b.textContent === '위치 보기')!.click());
    await flush();
    expect(loc).toHaveBeenCalledWith(2, null);
    expect(host.querySelector('textarea[aria-label="열람 사유"]')).toBeNull();
    const dl = host.querySelector('[aria-label="타각 좌표"]')!;
    expect(dl.textContent).toContain('1.234567');
    expect(dl.textContent).toContain('2099-03-02 09:10:00');
    expect(dl.textContent).toContain('40m');
    // 외부 지도 링크는 없다
    expect(host.querySelector('[role=dialog] a, .modal a')).toBeNull();
    // #448: 지도 설정이 꺼져 있으면(기본) 지도도, 외부 타일 요청(Leaflet)도 없다
    await flush();
    expect(host.querySelector('.att-punch-map')).toBeNull();
    expect(leaflet.map).not.toHaveBeenCalled();
    expect(leaflet.tileLayer).not.toHaveBeenCalled();
    expect(host.textContent).not.toContain('카카오맵');
  });

  it('위치 보기: 지도 설정을 켠 법인은 사유 입력·열기 뒤에만 지도·반경 원·외부 지도 앱 버튼을 보인다 (#448)', async () => {
    data.me.permissions = ['EMP_READ_ALL', 'PUNCH_LOCATION_VIEW'];
    const api = createMockAttendanceStatusApi();
    const orig = api.punches.bind(api);
    vi.spyOn(api, 'punches').mockImplementation((q, p) => orig({ ...q, from: '2099-03-01', to: '2099-03-08' }, p));
    vi.spyOn(api, 'punchLocation').mockResolvedValue({
      punchId: 4, empId: 2, status: 'AVAILABLE', latitude: 1.234567, longitude: 2.345678, accuracyM: 30, measuredAt: '2099-03-02T08:40:00', distanceM: 120,
      mapEnabled: true, site: { latitude: 1.2335, longitude: 2.3449, radiusM: 200 },
    });
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '타각 기록').click());
    await flush();
    const rows = [...host.querySelectorAll('table[aria-label="타각 기록"] tbody tr')];
    await act(async () => [...rows[3].querySelectorAll('button')].find((b) => b.textContent === '위치 보기')!.click());
    await flush();
    // 다른 사람 타각: 사유 입력 전에는 지도·외부 요청 없음
    expect(host.querySelector('.att-punch-map')).toBeNull();
    expect(leaflet.map).not.toHaveBeenCalled();
    const area = host.querySelector<HTMLTextAreaElement>('textarea[aria-label="열람 사유"]')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(area, '반경 밖 이의 확인');
      area.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => button(host, '위치 열기').click());
    await flush();
    await flush();
    expect(host.querySelector('.att-punch-map')).not.toBeNull();
    expect(leaflet.map).toHaveBeenCalledTimes(1);
    // OSM 타일 + 저작권 문구
    expect(leaflet.tileLayer).toHaveBeenCalledWith('https://tile.openstreetmap.org/{z}/{x}/{y}.png', expect.objectContaining({
      attribution: expect.stringContaining('OpenStreetMap'),
    }));
    expect(leaflet.tileLayer.mock.calls[0][1].attribution).toContain('https://www.openstreetmap.org/copyright');
    // 사업장 허용 반경 원(200m)과 정확도 원(30m), 사업장 기준점·타각 위치 점
    expect(leaflet.circle).toHaveBeenCalledWith(expect.objectContaining({ lat: 1.2335, lng: 2.3449 }), expect.objectContaining({ radius: 200 }));
    expect(leaflet.circle).toHaveBeenCalledWith(expect.objectContaining({ lat: 1.234567, lng: 2.345678 }), expect.objectContaining({ radius: 30 }));
    expect(leaflet.circleMarker).toHaveBeenCalledTimes(2);
    // 외부 지도 앱: 새 탭, 주소에 좌표
    const links = [...host.querySelectorAll<HTMLAnchorElement>('a[target="_blank"]')];
    const kakao = links.find((a) => a.textContent?.includes('카카오맵'))!;
    const naver = links.find((a) => a.textContent?.includes('네이버 지도'))!;
    expect(kakao.href).toContain('map.kakao.com');
    expect(kakao.href).toContain('1.234567,2.345678');
    expect(naver.href).toContain('map.naver.com');
    // 네이버 지도 URL 중심 좌표는 EPSG:3857(m) — 되돌리면 타각 경위도가 나와야 한다
    const [x, y] = new URL(naver.href).searchParams.get('c')!.split(',').map(Number);
    expect(x).toBeCloseTo(261119.7, 0);
    expect((x / 6378137) * (180 / Math.PI)).toBeCloseTo(2.345678, 5);
    expect((2 * Math.atan(Math.exp(y / 6378137)) - Math.PI / 2) * (180 / Math.PI)).toBeCloseTo(1.234567, 5);
    expect(kakao.rel).toContain('noopener');
    expect(host.textContent).toContain('누를 때만 그 서비스로 좌표가 전달돼요');
    expect(button(host, '좌표 복사')).toBeDefined();
    expect(css).toContain('.att-punch-map');
  });

  it('위치 보기: PUNCH_LOCATION_VIEW 가 있으면 다른 사원도 사유(2자 이상) 입력 뒤에만 열고, 지워진 좌표는 안내한다 (#395)', async () => {
    data.me.permissions = ['EMP_READ_ALL', 'PUNCH_LOCATION_VIEW'];
    const api = createMockAttendanceStatusApi();
    const orig = api.punches.bind(api);
    vi.spyOn(api, 'punches').mockImplementation((q, p) => orig({ ...q, from: '2099-03-01', to: '2099-03-08' }, p));
    const loc = vi.spyOn(api, 'punchLocation').mockResolvedValue({
      punchId: 4, empId: 2, status: 'PURGED', latitude: null, longitude: null, accuracyM: 300, measuredAt: '2099-03-02T08:40:00', distanceM: 120,
      mapEnabled: true, site: null,
    });
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '타각 기록').click());
    await flush();
    const rows = [...host.querySelectorAll('table[aria-label="타각 기록"] tbody tr')];
    expect(rows.map((r) => r.textContent?.includes('위치 보기'))).toEqual([false, true, true, true, false]);
    await act(async () => [...rows[3].querySelectorAll('button')].find((b) => b.textContent === '위치 보기')!.click());
    expect(loc).not.toHaveBeenCalled();
    const area = host.querySelector<HTMLTextAreaElement>('textarea[aria-label="열람 사유"]')!;
    const setValue = (v: string) => act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(area, v);
      area.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await setValue(' 가 ');
    expect(button(host, '위치 열기').disabled).toBe(true);
    await setValue('반경 밖 이의 확인');
    expect(button(host, '위치 열기').disabled).toBe(false);
    await act(async () => button(host, '위치 열기').click());
    await flush();
    expect(loc).toHaveBeenCalledWith(4, '반경 밖 이의 확인');
    expect(host.textContent).toContain('보관 기간이 지나 지워졌어요');
    expect(button(host, '좌표 복사')).toBeUndefined();
    // #448: 지워진 좌표는 지도 설정이 켜져 있어도 지도·외부 버튼 없음
    expect(host.querySelector('.att-punch-map')).toBeNull();
    expect(host.textContent).not.toContain('카카오맵');
    expect(leaflet.map).not.toHaveBeenCalled();
  });

  it('위치 보기: 서버가 거절하면(403·범위 밖) 오류를 보여 준다 (#395)', async () => {
    data.me.permissions = ['EMP_READ_ALL', 'PUNCH_LOCATION_VIEW'];
    const api = createMockAttendanceStatusApi();
    const orig = api.punches.bind(api);
    vi.spyOn(api, 'punches').mockImplementation((q, p) => orig({ ...q, from: '2099-03-01', to: '2099-03-08' }, p));
    vi.spyOn(api, 'punchLocation').mockRejectedValue(new Error('볼 수 없는 사원이에요'));
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '타각 기록').click());
    await flush();
    const rows = [...host.querySelectorAll('table[aria-label="타각 기록"] tbody tr')];
    await act(async () => [...rows[3].querySelectorAll('button')].find((b) => b.textContent === '위치 보기')!.click());
    const area = host.querySelector<HTMLTextAreaElement>('textarea[aria-label="열람 사유"]')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(area, '부정 타각 조사');
      area.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => button(host, '위치 열기').click());
    await flush();
    expect(host.querySelector('[role=alert]')?.textContent).toContain('볼 수 없는 사원이에요');
    expect(css).toContain('.att-punch-location');
  });

  it('타각 조건은 쿼리로 바뀌고, 이번 주는 월~일이다 (#394)', () => {
    expect(punchQueryString({ from: '2099-03-01', to: '2099-03-31', deptId: 10, source: 'WEB', geo: ['OUTSIDE', 'UNCERTAIN'], check: 'ANY' }))
      .toBe('from=2099-03-01&to=2099-03-31&deptId=10&source=WEB&geo=OUTSIDE&geo=UNCERTAIN&check=ANY');
    expect(punchQueryString({ from: '2099-03-01', to: '2099-03-01', empId: 1 })).toBe('from=2099-03-01&to=2099-03-01&empId=1');
    expect(weekOf('2099-03-04')).toEqual({ from: '2099-03-02', to: '2099-03-08' });
    expect(weekOf('2099-03-08')).toEqual({ from: '2099-03-02', to: '2099-03-08' });
    expect(weekOf('2099-03-02')).toEqual({ from: '2099-03-02', to: '2099-03-08' });
  });

  it('팀 권한이 없는 사원도 타각 기록 탭에서 본인 기록을 조회·내려받는다 (#394)', async () => {
    const api = createMockAttendanceStatusApi();
    const spy = vi.spyOn(api, 'punches');
    const exportSpy = vi.spyOn(api, 'exportPunches');
    const save = vi.fn();
    await act(async () => root.render(<AttendanceStatusPage api={api} save={save} />));
    await flush();
    expect(button(host, '팀 현황')).toBeUndefined();
    await act(async () => button(host, '타각 기록').click());
    await flush();
    // 범위는 서버가 본인으로 가른다: 화면은 empId·deptId 없이 조건만 보낸다.
    expect(spy.mock.calls[0][0]).toMatchObject({ ...weekOf(seoulToday()), deptId: null });
    expect(spy.mock.calls[0][0]).not.toHaveProperty('empId');
    expect(host.querySelector('select[aria-label="출처"]')).not.toBeNull();
    await act(async () => button(host, '내려받기').click());
    await flush();
    expect(exportSpy).toHaveBeenCalledTimes(1);
    expect(save).toHaveBeenCalledTimes(1);
  });

  it('사원 정보가 없는 계정은 팀 권한이 없으면 타각 기록 탭이 없다 (#394)', async () => {
    data.me.empId = null;
    try {
      await act(async () => root.render(<AttendanceStatusPage api={createMockAttendanceStatusApi()} />));
      await flush();
      expect(button(host, '타각 기록')).toBeUndefined();
    } finally {
      data.me.empId = 1;
    }
  });

  it('엑셀 내려받기: 서버 파일을 저장하고(서버가 다운로드 로그를 남김), 거절되면 오류를 알린다', async () => {
    data.me.permissions = ['EMP_READ_ALL'];
    const api = createMockAttendanceStatusApi();
    const save = vi.fn();
    await act(async () => root.render(<AttendanceStatusPage api={api} save={save} />));
    await act(async () => button(host, '팀 현황').click());
    await flush();
    await act(async () => button(host, '내려받기').click());
    await flush();
    expect(save).toHaveBeenCalledTimes(1);
    expect(save.mock.calls[0][0].filename).toMatch(/^attendance-\d{4}-\d{2}\.csv$/);
    expect(toast).toHaveBeenLastCalledWith('내려받았어요. 내려받기 기록이 남아요');

    vi.spyOn(api, 'exportTeamMonth').mockRejectedValueOnce(new Error('권한이 없어요'));
    await act(async () => button(host, '내려받기').click());
    await flush();
    expect(save).toHaveBeenCalledTimes(1);
    expect(toast).toHaveBeenLastCalledWith('권한이 없어요');
  });

  it('팀 조회가 403이면 오류를 보여 준다', async () => {
    data.me.permissions = ['EMP_READ_DEPT'];
    const api = createMockAttendanceStatusApi();
    vi.spyOn(api, 'teamToday').mockRejectedValueOnce(new Error('맡은 부서가 없어요'));
    await act(async () => root.render(<AttendanceStatusPage api={api} />));
    await act(async () => button(host, '팀 현황').click());
    await flush();
    expect(host.querySelector('[role=alert]')?.textContent).toBe('맡은 부서가 없어요');
  });

  it('모바일 레이아웃: 한 열 캘린더·작은 칸, 월간 표는 가로 스크롤과 이름 열 고정', () => {
    const mobile = css.slice(css.indexOf('@media (max-width: 899px) {'));
    expect(mobile).toContain('.grid--att-status { grid-template-columns: minmax(0, 1fr); }');
    expect(mobile).toContain('.att-cal__day { min-height: 52px;');
    expect(css).toContain('.att-month__name { position: sticky; left: 0;');
    expect(css).toContain('.table-wrap { max-width: 100%; overflow-x: auto;');
  });
});
