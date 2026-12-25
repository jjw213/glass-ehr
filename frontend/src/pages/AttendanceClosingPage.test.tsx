import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockAttendanceCloseApi, httpAttendanceCloseApi, recentMonths, validateSchedule, type CheckItem } from '../api/attendanceClose';
import { canAdvanceAttendanceClose, canRevertAttendanceClose, canViewAttendanceClose, navGroupsFor } from '../nav';
import { AttendanceClosing, closingHref, readClosingQuery } from './AttendanceClosingPage';
import { AttendanceMonthCloseTab } from './AttendanceMonthCloseTab';
import { ReadOnlyCtx } from '../state/readOnly';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #301 근태 월 마감 화면. 사람·월은 모두 가짜 값(2099년). API 는 createMockAttendanceCloseApi 로 모킹한다. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const buttons = (root: ParentNode, text: string) => [...root.querySelectorAll('button')].filter((b) => b.textContent?.trim() === text);
const button = (root: ParentNode, text: string) => buttons(root, text)[0];
function setValue(el: HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}
const field = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector('input, select, textarea') as HTMLInputElement;
const dialog = () => document.querySelector('[role=dialog]') ?? document.body;

const BLOCKER: CheckItem = { kind: 'MISSING_OUT', refId: null, empId: 2, empNo: 'E0002', empName: '가짜사원B', workDate: '2099-03-14', resolved: false };
const ALL = ['ATTENDANCE_CLOSE', 'ATTENDANCE_CLOSE_REVERT'];

describe('근태 마감 메뉴·권한', () => {
  const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'attendance')?.items.map((n) => n.id) ?? [];
  it('ATTENDANCE_CLOSE 나 ATTENDANCE_CLOSE_REVERT 가 있을 때만 근태관리 아래에 보인다', () => {
    expect(items(['ATTENDANCE_CLOSE'])).toContain('attendanceClosing');
    expect(items(['ATTENDANCE_CLOSE_REVERT'])).toContain('attendanceClosing');
    expect(items(['EMP_WRITE', 'PAYROLL_CLOSE'])).not.toContain('attendanceClosing');
    expect(navGroupsFor('EMPLOYEE', []).find((g) => g.module.id === 'attendance')?.items.map((n) => n.id)).not.toContain('attendanceClosing');
  });
  it('진행은 ATTENDANCE_CLOSE, 되돌리기는 ATTENDANCE_CLOSE_REVERT', () => {
    expect(canViewAttendanceClose(['ATTENDANCE_CLOSE_REVERT'])).toBe(true);
    expect(canAdvanceAttendanceClose(['ATTENDANCE_CLOSE_REVERT'])).toBe(false);
    expect(canRevertAttendanceClose(['ATTENDANCE_CLOSE'])).toBe(false);
  });
});

describe('도우미', () => {
  it('최근 12개월은 해를 넘겨 거슬러 간다', () => {
    const m = recentMonths('2099-02');
    expect(m).toHaveLength(12);
    expect(m.slice(0, 3)).toEqual(['2099-02', '2099-01', '2098-12']);
    expect(m[11]).toBe('2098-03');
  });
  it('일정 검사: 1~28일, 검토 시작일 ≤ 마감일', () => {
    expect(validateSchedule('5', '10', false)).toEqual({ reviewDay: 5, closeDay: 10, autoAdvance: false });
    expect(validateSchedule('', '10', true)).toContain('검토 시작일');
    expect(validateSchedule('5', '29', true)).toContain('마감일');
    expect(validateSchedule('11', '10', true)).toContain('늦을 수 없어요');
  });
  it('주소의 탭·월을 읽는다', () => {
    expect(readClosingQuery('#attendanceClosing?tab=close&month=2099-03')).toEqual({ tab: 'close', month: '2099-03' });
    expect(readClosingQuery('#attendanceClosing?month=2099-13')).toEqual({ tab: null, month: null });
    expect(closingHref('summary', '2099-03')).toBe('#attendanceClosing?tab=summary&month=2099-03');
  });
});

describe('httpAttendanceCloseApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('서버 경로를 부르고 법인 코드를 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify([]), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpAttendanceCloseApi.advance('2099-03', 'REVIEW');
    await httpAttendanceCloseApi.revert('2099-03', 'CLOSED', '누락 정정');
    await httpAttendanceCloseApi.closeView('2099-03');
    await httpAttendanceCloseApi.corrections('APPROVED');
    await httpAttendanceCloseApi.resolve(11, 'RETRO', '');
    await httpAttendanceCloseApi.schedule('2099-03');
    await httpAttendanceCloseApi.saveSchedule({ reviewDay: 3, closeDay: 7, autoAdvance: true });
    await httpAttendanceCloseApi.deleteSchedule();
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls.map((c) => `${c[1].method} ${c[0]}`)).toEqual([
      'POST /api/work-periods/ATTENDANCE_MONTH/2099-03/advance', 'POST /api/work-periods/ATTENDANCE_MONTH/2099-03/revert',
      'GET /api/attendance/month-close/2099-03', 'GET /api/work-periods/corrections?status=APPROVED',
      'POST /api/work-periods/corrections/11/resolve', 'GET /api/work-periods/ATTENDANCE_MONTH/schedule?month=2099-03',
      'PUT /api/work-periods/ATTENDANCE_MONTH/schedule', 'DELETE /api/work-periods/ATTENDANCE_MONTH/schedule',
    ]);
    expect(JSON.parse(String(calls[0][1].body))).toEqual({ from: 'REVIEW', reason: null });
    expect(JSON.parse(String(calls[1][1].body))).toEqual({ from: 'CLOSED', reason: '누락 정정' });
    expect(calls.some((c) => String(c[1].body ?? '').includes('enterCd'))).toBe(false);
  });

  it('급여 연계 자료는 근태 모듈 경로로 시간 표시·외부 사번을 보내고 파일 이름을 읽는다(#427)', async () => {
    const fetchMock = vi.fn(async () => new Response('x', { status: 200, headers: { 'Content-Disposition': 'attachment; filename="payroll-link-2099-03.csv"' } }));
    vi.stubGlobal('fetch', fetchMock);
    const f = await httpAttendanceCloseApi.payrollExport('2099-03', 'HOUR', true);
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    expect(calls[0][0]).toBe('/api/attendance/month-close/2099-03/payroll-export?unit=HOUR&externalNo=true');
    expect(f.filename).toBe('payroll-link-2099-03.csv');
  });
});

describe('월 마감 탭', () => {
  let host: HTMLDivElement;
  let root: Root;
  const toast = vi.fn();
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); toast.mockClear(); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const render = async (api = createMockAttendanceCloseApi(), permissions: string[] = ALL) => {
    await act(async () => root.render(
      <AttendanceMonthCloseTab api={api} toast={toast} permissions={permissions} month="2099-03" onMonth={() => {}} today="2099-04-10" />,
    ));
    await flush();
    return api;
  };

  it('최근 12개월 목록에 근태·급여 단계와 마지막 변경을 보여 준다', async () => {
    await render(createMockAttendanceCloseApi({ stage: 'REVIEW' }));
    const rows = [...host.querySelectorAll('[aria-label="월 목록"] tbody tr')];
    expect(rows).toHaveLength(12);
    const march = rows.find((r) => r.textContent?.includes('2099-03'))!;
    expect(march.querySelector('[aria-label="2099-03 근태 단계"] .badge')?.textContent).toBe('검토');
    expect(march.textContent).toContain('2099-04-02 09:00 · demo-hr');
    expect(march.textContent).toContain('입력');
  });

  it('다음 단계로: 확인 창에 잠김 안내를 보이고 넘긴다', async () => {
    const api = await render(createMockAttendanceCloseApi({ stage: 'OPEN' }));
    const advance = vi.spyOn(api, 'advance');
    await act(async () => button(host, '다음 단계로').click());
    expect(dialog().textContent).toContain('정정을 새로 신청할 수 없어요');
    await act(async () => button(dialog(), '넘기기').click());
    await flush();
    expect(advance).toHaveBeenCalledWith('2099-03', 'OPEN');
    expect(host.querySelector('[aria-label="근태 단계"] .badge')?.textContent).toBe('검토');
    await act(async () => button(host, '다음 단계로').click());
    expect(dialog().textContent).toContain('출퇴근·정정·연장근로 승인이 잠기고');
  });

  it('마감이 거부되면 거부 문구와 차단 항목(사번·이름·날짜·종류)을 표로 보이고 근태 화면 링크를 둔다', async () => {
    await render(createMockAttendanceCloseApi({ stage: 'REVIEW', blockers: [BLOCKER] }));
    await act(async () => button(host, '다음 단계로').click());
    await act(async () => button(dialog(), '넘기기').click());
    await flush();
    expect(host.querySelector('[role=alert]')?.textContent).toContain('마감 전 처리할 항목이 1건');
    const row = host.querySelector('[aria-label="마감 차단 항목"] tbody tr')!;
    expect(row.textContent).toContain('가짜사원B(E0002)');
    expect(row.textContent).toContain('2099-03-14');
    expect(row.textContent).toContain('퇴근 누락');
    expect(row.querySelector('a')?.getAttribute('href')).toBe('#attendanceStatus');
    expect(host.querySelector('[aria-label="근태 단계"] .badge')?.textContent).toBe('검토');
  });

  it('마감된 달은 확정본 요약·사원별 표와 마감 이력을 보인다', async () => {
    await render(createMockAttendanceCloseApi({ stage: 'REVIEW' }));
    await act(async () => button(host, '다음 단계로').click());
    await act(async () => button(dialog(), '넘기기').click());
    await flush();
    expect(host.querySelector('[aria-label="확정본 요약"]')?.textContent).toBe('인원 2명 · 연장 4시간 30분 · 야간 2시간 · 휴일 0분');
    expect(host.querySelectorAll('[aria-label="사원별 확정본"] tbody tr')).toHaveLength(2);
    expect(host.querySelector('[aria-label="마감 이력"]')?.textContent).toContain('마감 1차');
  });

  it('급여 연계 자료: 마감된 달에 허용되면 시간 표시·외부 사번을 골라 내려받는다(#427)', async () => {
    const saveFile = vi.fn();
    const api = createMockAttendanceCloseApi({ stage: 'CLOSED' });
    const exp = vi.spyOn(api, 'payrollExport');
    await act(async () => root.render(
      <AttendanceMonthCloseTab api={api} toast={toast} permissions={ALL} month="2099-03" onMonth={() => {}} today="2099-04-10" saveFile={saveFile} />,
    ));
    await flush();
    const select = host.querySelector('[aria-label="급여 연계 자료 선택"] select') as HTMLSelectElement;
    await act(async () => { select.value = 'HOUR'; select.dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => (host.querySelector('[aria-label="급여 연계 자료 선택"] input[type=checkbox]') as HTMLInputElement).click());
    await act(async () => button(host, '급여 연계 자료').click());
    await flush();
    expect(exp).toHaveBeenCalledWith('2099-03', 'HOUR', true);
    expect(saveFile).toHaveBeenCalledWith(expect.objectContaining({ filename: 'payroll-link-2099-03.csv' }));
    expect(toast).toHaveBeenCalledWith('2099-03 급여 연계 자료를 내려받았어요');
  });

  it('급여 연계 자료: 막힌 회사·마감 전 달·마감 권한이 없으면 버튼을 숨긴다(#427)', async () => {
    await render(createMockAttendanceCloseApi({ stage: 'CLOSED', payrollExport: false }));
    expect([...host.querySelectorAll('button')].some((b) => b.textContent === '급여 연계 자료')).toBe(false);
    await render(createMockAttendanceCloseApi({ stage: 'REVIEW' }));
    expect([...host.querySelectorAll('button')].some((b) => b.textContent === '급여 연계 자료')).toBe(false);
    await render(createMockAttendanceCloseApi({ stage: 'CLOSED' }), ['ATTENDANCE_CLOSE_REVERT']);
    expect([...host.querySelectorAll('button')].some((b) => b.textContent === '급여 연계 자료')).toBe(false);
    await expect(createMockAttendanceCloseApi({ stage: 'REVIEW' }).payrollExport('2099-03', 'MINUTE', false)).rejects.toMatchObject({ status: 409 });
    await expect(createMockAttendanceCloseApi({ stage: 'CLOSED', payrollExport: false }).payrollExport('2099-03', 'MINUTE', false)).rejects.toMatchObject({ status: 403 });
  });

  it('근태 모듈이 읽기 전용이어도 급여 연계 자료 내려받기는 보인다(#428)', async () => {
    await act(async () => root.render(
      <ReadOnlyCtx.Provider value={{ module: 'attendance', until: '2099-12-31' }}>
        <AttendanceMonthCloseTab api={createMockAttendanceCloseApi({ stage: 'CLOSED' })} toast={toast} permissions={ALL} month="2099-03" onMonth={() => {}} today="2099-04-10" saveFile={vi.fn()} />
      </ReadOnlyCtx.Provider>,
    ));
    await flush();
    expect(button(host, '급여 연계 자료')).toBeDefined();
  });

  it('근태 읽기 전용 기간이라도 마지막 달 마감 안내가 있는 달은 다음 단계로 버튼을 보인다(#430)', async () => {
    const base = createMockAttendanceCloseApi({ stage: 'REVIEW' });
    const draw = async (notice: string | null) => {
      const api = { ...base, closeView: async (m: string) => {
        const v = await base.closeView(m);
        return { ...v, checklist: { ...v.checklist, notice } };
      } };
      await act(async () => root.render(
        <ReadOnlyCtx.Provider value={{ module: 'attendance', until: '2099-12-31' }}>
          <AttendanceMonthCloseTab api={api} toast={toast} permissions={ALL} month="2099-03" onMonth={() => {}} today="2099-04-10" saveFile={vi.fn()} />
        </ReadOnlyCtx.Provider>,
      ));
      await flush();
    };
    await draw(null);
    expect([...host.querySelectorAll('button')].some((b) => b.textContent === '다음 단계로')).toBe(false);
    await draw('마지막 달 마감 안내');
    expect(button(host, '다음 단계로')).toBeDefined();
  });

  it('되돌리기는 사유가 필수이고, 마감된 달에 급여가 입력 단계가 아니면 비활성 + 이유를 보인다', async () => {
    const api = await render(createMockAttendanceCloseApi({ stage: 'CLOSED', payrollStage: 'CALCULATED' }));
    const revert = button(host, '되돌리기');
    expect(revert.disabled).toBe(true);
    expect(revert.title).toContain('급여가 계산 단계라');
    expect(host.querySelector('[role=note]')?.textContent).toContain('급여를 입력 단계로 먼저');
    expect(api).toBeTruthy();

    act(() => root.unmount());
    root = createRoot(host);
    const ok = await render(createMockAttendanceCloseApi({ stage: 'CLOSED', payrollStage: 'INPUT' }));
    const spy = vi.spyOn(ok, 'revert');
    expect(button(host, '되돌리기').disabled).toBe(false);
    await act(async () => button(host, '되돌리기').click());
    const form = document.querySelector<HTMLFormElement>('form[aria-label="되돌리기"]')!;
    await act(async () => buttons(form, '되돌리기')[0].click());
    expect(form.querySelector('[role=alert]')?.textContent).toBe('되돌리는 사유를 적어 주세요');
    expect(spy).not.toHaveBeenCalled();
    await act(async () => setValue(field(form, '사유'), '연장근로 누락 정정'));
    await act(async () => buttons(form, '되돌리기')[0].click());
    await flush();
    expect(spy).toHaveBeenCalledWith('2099-03', 'CLOSED', '연장근로 누락 정정');
    expect(host.querySelector('[aria-label="근태 단계"] .badge')?.textContent).toBe('검토');
  });

  it('급여 조회 권한이 없어도 서버가 근태 되돌리기 가능 여부를 판단하게 한다', async () => {
    const api = createMockAttendanceCloseApi({ stage: 'CLOSED' });
    const period = api.period.bind(api);
    vi.spyOn(api, 'period').mockImplementation((kind, targetMonth) => (
      kind === 'PAYROLL_MONTH' ? Promise.reject(new Error('권한이 없습니다')) : period(kind, targetMonth)
    ));
    await render(api, ['ATTENDANCE_CLOSE_REVERT']);
    expect(button(host, '되돌리기').disabled).toBe(false);
    expect(host.querySelector('[role=note]')).toBeNull();
  });

  it('권한에 따라 버튼을 숨긴다: 되돌리기는 REVERT 만, 진행·수정 요청·일정 저장은 CLOSE 만', async () => {
    await render(createMockAttendanceCloseApi({ stage: 'REVIEW' }), ['ATTENDANCE_CLOSE']);
    expect(button(host, '다음 단계로')).toBeTruthy();
    expect(button(host, '되돌리기')).toBeUndefined();
    act(() => root.unmount());
    root = createRoot(host);
    await render(createMockAttendanceCloseApi({ stage: 'REVIEW' }), ['ATTENDANCE_CLOSE_REVERT']);
    expect(button(host, '다음 단계로')).toBeUndefined();
    expect(button(host, '되돌리기')).toBeTruthy();
    expect(host.textContent).not.toContain('마감 후 수정 요청');
    expect(button(host, '저장')).toBeUndefined();
  });

  it('마감 후 수정 요청: 근태 월만 보이고 승인 건을 처리한다', async () => {
    const api = await render();
    const resolve = vi.spyOn(api, 'resolve');
    const rows = host.querySelectorAll('[aria-label="수정 요청 목록"] tbody tr');
    expect(rows).toHaveLength(1);
    expect(rows[0].textContent).toContain('2월 10일 연장근로 누락');
    await act(async () => button(rows[0], '처리').click());
    const form = document.querySelector<HTMLFormElement>('form[aria-label="수정 요청 처리"]')!;
    await act(async () => form.querySelectorAll<HTMLInputElement>('input[type=radio]')[1].click());
    await act(async () => setValue(field(form, '메모'), '3월분 소급'));
    await act(async () => button(form, '처리하기').click());
    await flush();
    expect(resolve).toHaveBeenCalledWith(11, 'RETRO', '3월분 소급');
    expect(host.textContent).toContain('수정 요청이 없어요');
  });

  it('마감 일정: 검토일이 마감일보다 늦으면 막고, 저장·지우기를 한다', async () => {
    const api = await render();
    const save = vi.spyOn(api, 'saveSchedule');
    const del = vi.spyOn(api, 'deleteSchedule');
    const form = host.querySelector<HTMLFormElement>('form[aria-label="마감 일정"]')!;
    await act(async () => { setValue(field(form, '검토 시작일') as unknown as HTMLSelectElement, '10'); setValue(field(form, '마감일') as unknown as HTMLSelectElement, '5'); });
    await act(async () => button(form, '저장').click());
    expect(form.querySelector('[role=alert]')?.textContent).toContain('늦을 수 없어요');
    expect(save).not.toHaveBeenCalled();
    await act(async () => setValue(field(form, '마감일') as unknown as HTMLSelectElement, '15'));
    await act(async () => form.querySelector<HTMLButtonElement>('[role=switch]')!.click());
    await act(async () => button(form, '저장').click());
    await flush();
    expect(save).toHaveBeenCalledWith({ reviewDay: 10, closeDay: 15, autoAdvance: false });
    await act(async () => button(form, '지우기').click());
    await flush();
    expect(del).toHaveBeenCalled();
    expect(button(form, '지우기')).toBeUndefined();
  });
});

describe('근태 마감 탭 페이지', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); window.location.hash = ''; });

  it('권한이 없으면 탭을 숨기고 안내만 보인다', async () => {
    await act(async () => root.render(<AttendanceClosing permissions={['EMP_WRITE']} toast={() => {}} today="2099-04-10" />));
    expect(host.textContent).toContain('근태 마감 담당자만 볼 수 있어요');
    expect(host.querySelector('[aria-label="월 목록"]')).toBeNull();
  });

  it('주소의 월로 시작한다', async () => {
    window.location.hash = 'attendanceClosing?tab=close&month=2099-02';
    await act(async () => root.render(<AttendanceClosing permissions={['ATTENDANCE_CLOSE']} toast={() => {}} today="2099-04-10" />));
    await flush();
    expect(host.textContent).toContain('2099-02 근태 마감');
  });
});
