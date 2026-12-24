import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockAttendanceCodeApi } from '../api/attendanceCodes';
import { createMockCodeApi } from '../api/codes';
import { ATTENDANCE_CODE_GROUPS, ATTENDANCE_CODES } from '../data/attendanceCodes';
import { canManageAttendanceCodes, navGroupsFor } from '../nav';
import { AttendanceCodeManager } from './AttendanceCodesPage';
import { CodeManager } from './CodesPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}

const buttonByText = (host: Element, text: string) =>
  [...host.querySelectorAll('button')].find((b) => b.textContent?.includes(text))!;

describe('근태코드 관리 메뉴', () => {
  it('근태관리 아래, 인사담당자·관리자에게만', () => {
    expect(canManageAttendanceCodes('HR')).toBe(true);
    expect(canManageAttendanceCodes('ADMIN')).toBe(true);
    expect(canManageAttendanceCodes('EMPLOYEE')).toBe(false);
    expect(navGroupsFor('HR').find((g) => g.module.id === 'attendance')!.items.map((n) => n.id)).toContain('attendanceCodes');
  });
});

describe('AttendanceCodeManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount() {
    const api = createMockAttendanceCodeApi();
    const toast = vi.fn();
    await act(async () => { root.render(<AttendanceCodeManager api={api} usageApi={createMockCodeApi()} toast={toast} />); });
    await flush();
    await flush();
    return { api, toast };
  }
  const button = (label: string) => host.querySelector<HTMLButtonElement>(`[aria-label="${label}"]`)!;
  const submitModal = async () => {
    await act(async () => { host.querySelector<HTMLFormElement>('.modal form')!.requestSubmit(); });
    await flush();
    await flush();
  };
  const codesShown = () => [...host.querySelectorAll('tbody code')].map((c) => c.textContent);

  it('화면 저장·삭제 권한이 없으면 추가·수정·삭제 버튼을 숨긴다(#249)', async () => {
    await act(async () => {
      root.render(<AttendanceCodeManager api={createMockAttendanceCodeApi()} usageApi={createMockCodeApi()} toast={vi.fn()} canWrite={false} canDelete={false} />);
    });
    await flush();
    await flush();
    expect(codesShown().length).toBeGreaterThan(0);
    expect(buttonByText(host, '코드 추가')).toBeUndefined();
    expect(host.querySelector('[aria-label$=" 수정"]')).toBeNull();
    expect(host.querySelector('[aria-label$=" 삭제"]')).toBeNull();
    await act(async () => {
      root.render(<AttendanceCodeManager api={createMockAttendanceCodeApi()} usageApi={createMockCodeApi()} toast={vi.fn()} canWrite canDelete={false} />);
    });
    await flush();
    expect(buttonByText(host, '코드 추가')).toBeDefined();
    expect(host.querySelector('[aria-label$=" 수정"]')).not.toBeNull();
    expect(host.querySelector('[aria-label$=" 삭제"]')).toBeNull();
  });

  it('휴가 종류·근태 구분 탭', async () => {
    await mount();
    expect([...host.querySelectorAll('[role="tab"]')].map((t) => t.textContent)).toEqual(['휴가 종류', '근태 구분']);
    expect(codesShown()).toEqual(['ANNUAL', 'MATERNITY', 'SPOUSE_MATERNITY', 'MENSTRUAL', 'FAMILY_CARE', 'INFERTILITY_TREATMENT', 'CONDOLENCE', 'SICK', 'FOUNDATION_DAY',
      'MILITARY_TRAINING', 'CIVIC_DUTY', 'HEALTH_CHECKUP']);
    await act(async () => { buttonByText(host, '근태 구분').click(); });
    await flush();
    expect(codesShown()).toEqual(['BUSINESS_TRIP', 'OUTSIDE_WORK', 'REMOTE', 'EDUCATION', 'DISPATCH', 'FLEX_START', 'DAY_DUTY', 'NIGHT_DUTY',
      'MILITARY_TRAINING', 'CIVIC_DUTY', 'HEALTH_CHECKUP']);
  });

  it('근태 구분 속성 편집과 사용자 코드 추가 (#373)', async () => {
    const { api } = await mount();
    await act(async () => { buttonByText(host, '근태 구분').click(); });
    await flush();
    const tripRow = [...host.querySelectorAll('tbody tr')].find((r) => r.textContent?.includes('BUSINESS_TRIP'))!;
    expect(tripRow.textContent).toContain('근무일정대로 인정 · 종일·반일 · 출퇴근 기록 면제');

    await act(async () => { buttonByText(host, '코드 추가').click(); });
    const inputs = host.querySelectorAll<HTMLInputElement>('.modal input.input');
    await act(async () => {
      type(inputs[0], 'site_visit');
      type(inputs[1], '현장 방문');
      type(host.querySelector<HTMLInputElement>('[aria-label="근태표 표시 이름"]')!, '현장');
    });
    const recog = host.querySelector<HTMLSelectElement>('[aria-label="근무 인정 방식"]')!;
    await act(async () => { recog.value = 'SCHEDULE'; recog.dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => { button('출퇴근 기록 면제').click(); });
    await submitModal();
    const created = (await api.list('ATTENDANCE_TYPE')).find((c) => c.code === 'SITE_VISIT')!;
    expect(created).toMatchObject({ processType: 'WORK', leave: null });
    expect(created.work).toMatchObject({ workRecognition: 'SCHEDULE', unitDay: true, recordExempt: true, displayName: '현장' });

    // 단위를 모두 끄면 저장하지 않는다
    await act(async () => { button('현장 방문 수정').click(); });
    await act(async () => { button('종일 단위 사용').click(); });
    await submitModal();
    expect(host.querySelector('.modal [role="alert"]')!.textContent).toContain('사용 단위');
  });

  it('같은 이름 코드를 양쪽에서 켜면 경고 배지 (#373)', async () => {
    const api = createMockAttendanceCodeApi();
    const leaveCode = (await api.list('LEAVE_TYPE')).find((c) => c.code === 'HEALTH_CHECKUP')!;
    const attCode = (await api.list('ATTENDANCE_TYPE')).find((c) => c.code === 'HEALTH_CHECKUP')!;
    const on = (c: typeof attCode) => ({ name: c.name, description: c.description, sortOrder: c.sortOrder, active: true, processType: c.processType });
    await api.update('LEAVE_TYPE', 'HEALTH_CHECKUP', { ...on(leaveCode), leave: leaveCode.leave });
    await api.update('ATTENDANCE_TYPE', 'HEALTH_CHECKUP', { ...on(attCode), leave: null, work: attCode.work });
    await act(async () => { root.render(<AttendanceCodeManager api={api} usageApi={createMockCodeApi()} toast={vi.fn()} />); });
    await flush();
    await flush();
    const row = [...host.querySelectorAll('tbody tr')].find((r) => r.textContent?.includes('HEALTH_CHECKUP'))!;
    expect(row.textContent).toContain('근태 구분에도 켜짐');
  });

  it('휴대폰에서 행당 카드로 바뀌는 표(#260): 칸 이름은 data-label, 코드명이 주 칸', async () => {
    await mount();
    const table = host.querySelector('table')!;
    expect(table.classList.contains('table--cards')).toBe(true);
    const cells = [...table.querySelectorAll('tbody tr')][0].querySelectorAll('td');
    expect([...cells].map((td) => td.getAttribute('data-label'))).toEqual(['순서', '코드값', null, '처리방식', null, '사용 중', null]);
    expect(cells[2].classList.contains('table__main')).toBe(true);
    expect(cells[6].classList.contains('btn-row')).toBe(true);
  });

  it('리프레시 휴가(약정·유급·종일만·연간 5일) 추가 → 수정 → 삭제', async () => {
    const { api, toast } = await mount();
    await act(async () => { buttonByText(host, '코드 추가').click(); });
    const inputs = host.querySelectorAll<HTMLInputElement>('.modal input.input');
    await act(async () => {
      type(inputs[0], 'refresh');
      type(inputs[1], '리프레시 휴가');
      type(host.querySelector<HTMLInputElement>('[aria-label="연간 한도 일수"]')!, '5');
    });
    await submitModal();
    expect(toast).toHaveBeenCalledWith('근태코드 REFRESH를 추가했어요');
    const created = (await api.list('LEAVE_TYPE')).find((c) => c.code === 'REFRESH')!;
    expect(created).toMatchObject({ processType: 'COMPANY', system: false });
    expect(created.leave).toMatchObject({ unitDay: true, unitHalfDay: false, unitHour: false, paid: true, annualLimitDays: 5 });

    await act(async () => { button('리프레시 휴가 수정').click(); });
    await act(async () => { type(host.querySelector<HTMLInputElement>('[aria-label="연간 한도 일수"]')!, '3'); });
    await submitModal();
    expect(toast).toHaveBeenCalledWith('근태코드 REFRESH를 수정했어요');
    expect((await api.list('LEAVE_TYPE')).find((c) => c.code === 'REFRESH')!.leave!.annualLimitDays).toBe(3);

    await act(async () => { button('리프레시 휴가 삭제').click(); });
    await act(async () => { buttonByText(host.querySelector('.modal')!, '삭제').click(); });
    await flush();
    await flush();
    expect(toast).toHaveBeenCalledWith('근태코드 REFRESH를 삭제했어요');
    expect(codesShown()).not.toContain('REFRESH');
  });

  it('법정휴가 기본 코드는 삭제 불가, 일수는 법령 기준값만 보인다', async () => {
    await mount();
    expect(button('출산전후휴가 삭제').disabled).toBe(true);
    expect(button('출산전후휴가 삭제').parentElement!.title).toBe('기본 코드라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요');
    expect(button('경조사 삭제').disabled).toBe(false);
    await act(async () => { button('출산전후휴가 수정').click(); });
    expect(host.querySelector('[aria-label="연간 한도 일수"]')).toBeNull();
    expect(host.querySelector<HTMLSelectElement>('.modal select')!.disabled).toBe(true);
    const legal = host.querySelector('[aria-label="법정 기준값"]')!.textContent;
    expect(legal).toContain('유급 일수');
    expect(legal).toContain('기준값 미등록');
  });

  it('법정휴가도 팀원 표시 이름·연속 사용 일수는 고친다, 최소 > 최대면 저장 안 함 (#162)', async () => {
    const { api } = await mount();
    const row = [...host.querySelectorAll('tbody tr')].find((tr) => tr.textContent?.includes('난임치료휴가'))!;
    expect(row.textContent).toContain("팀원에게 '휴가'");
    expect(row.textContent).toContain('사유 숨김');
    await act(async () => { button('난임치료휴가 수정').click(); });
    const field = (label: string) => host.querySelector<HTMLInputElement>(`.modal [aria-label="${label}"]`)!;
    expect(field('팀원에게 보일 이름').value).toBe('휴가');
    await act(async () => {
      type(field('팀원에게 보일 이름'), '개인 휴가');
      type(field('최소 연속 사용 일수'), '3');
      type(field('최대 연속 사용 일수'), '2');
    });
    await submitModal();
    expect(host.querySelector('.modal [role="alert"]')!.textContent).toBe('최소 연속 사용 일수는 최대 연속 사용 일수보다 클 수 없어요');
    await act(async () => { type(field('최소 연속 사용 일수'), '1'); });
    await submitModal();
    const saved = (await api.list('LEAVE_TYPE')).find((c) => c.code === 'INFERTILITY_TREATMENT')!.leave!;
    expect(saved).toMatchObject({ displayName: '개인 휴가', minConsecutiveDays: 1, maxConsecutiveDays: 2, hideReason: true });
    expect(host.textContent).toContain('연속 1~2일');
  });
});

describe('공통코드 화면의 근태코드 그룹', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('LEAVE_TYPE 은 편집 버튼 없이 근태관리 링크만', async () => {
    const api = createMockCodeApi({
      groups: ATTENDANCE_CODE_GROUPS,
      codes: ATTENDANCE_CODES.map(({ groupCode, code, name, description, sortOrder, active, system, processType }) =>
        ({ groupCode, code, name, description, sortOrder, active, system, sysType: processType })),
    });
    await act(async () => { root.render(<CodeManager api={api} toast={vi.fn()} />); });
    await flush();
    await flush();
    const link = host.querySelector<HTMLAnchorElement>('a[href="#attendanceCodes"]')!;
    expect(link.textContent).toContain('근태코드 관리에서 편집');
    expect(buttonByText(host, '코드 추가')).toBeUndefined();
    expect(host.querySelector('[aria-label="연차 수정"]')).toBeNull();
    expect(host.querySelector('[aria-label="연차 삭제"]')).toBeNull();
    expect(host.querySelector('[aria-label="연차 사용"]')).toBeNull();
  });
});
