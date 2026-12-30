import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  createMockPayrollInputApi, httpPayrollInputApi, sourceKind, validateManual, type ManualForm,
} from '../api/payrollInputs';
import { createMockEmployeeSearchApi } from '../api/employeeSearch';
import type { EmployeeSummary } from '../api/org';
import { canManagePayrollInputs, navGroupsFor } from '../nav';
import { PayrollInputLedger } from './PayrollInputsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #302 급여 입력 원장 화면. 사람·월은 모두 가짜 값(2099년). API 는 createMockPayrollInputApi 로 모킹한다. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: HTMLElement, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)!;
function setValue(el: HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}
const field = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector('input, select, textarea') as HTMLInputElement;
const listRows = (host: HTMLElement) => [...host.querySelectorAll('[aria-label="원장 목록"] tbody tr')];

const form = (p: Partial<ManualForm> = {}): ManualForm =>
  ({ empId: '1', itemCode: 'OVERTIME_MIN', retro: false, originalMonth: '', amount: '', quantity: '30', reason: '누락분', ...p });

describe('급여 입력 원장 메뉴', () => {
  it('PAYROLL_CLOSE 권한이 있을 때만 급여관리 아래에 보인다', () => {
    expect(canManagePayrollInputs(['PAYROLL_CLOSE'])).toBe(true);
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id) ?? [];
    expect(items(['PAYROLL_CLOSE'])).toContain('payrollInputs');
    expect(items(['EMP_WRITE', 'ATTENDANCE_CLOSE'])).not.toContain('payrollInputs');
    expect(navGroupsFor('EMPLOYEE', []).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id)).toEqual(['payroll']);
  });
});

describe('validateManual', () => {
  it('금액과 수량 중 하나만, 항목 단위에 맞는 칸, 근거 필수', () => {
    expect(validateManual(form(), '2099-03')).toEqual({ empId: 1, payMonth: '2099-03', itemCode: 'OVERTIME_MIN', value: 30, originalMonth: null, reason: '누락분' });
    expect(validateManual(form({ amount: '1000' }), '2099-03')).toBe('금액과 수량 중 하나만 입력해 주세요');
    expect(validateManual(form({ quantity: '' }), '2099-03')).toBe('금액과 수량 중 하나만 입력해 주세요');
    expect(validateManual(form({ quantity: '', amount: '1000' }), '2099-03')).toContain('수량(분)으로');
    expect(validateManual(form({ reason: '  ' }), '2099-03')).toBe('근거를 적어 주세요');
    expect(validateManual(form({ reason: 'x'.repeat(501) }), '2099-03')).toContain('500자');
    expect(validateManual(form({ quantity: '1.5' }), '2099-03')).toContain('정수');
    expect(validateManual(form({ empId: '' }), '2099-03')).toContain('사원');
  });
  it('연차 미사용 일수(일 단위)는 정수·소수·분수로 받아 분모를 함께 보낸다(#426)', () => {
    const day = (quantity: string) => validateManual(form({ itemCode: 'ANNUAL_LEAVE_UNUSED_DAY', quantity }), '2099-03');
    expect(day('2')).toEqual({ empId: 1, payMonth: '2099-03', itemCode: 'ANNUAL_LEAVE_UNUSED_DAY', value: 2, originalMonth: null, reason: '누락분' });
    expect(day('1.5')).toMatchObject({ value: 15, valueDen: 10 });
    expect(day('11/6')).toMatchObject({ value: 11, valueDen: 6 });
    expect(day('1/0')).toContain('분수');
    expect(day('1.23456')).toContain('분수');
  });
  it('음수는 앞 달 소급 조정에서만, 원래 월은 귀속월보다 앞', () => {
    expect(validateManual(form({ quantity: '-30' }), '2099-03')).toContain('소급 조정에서만');
    expect(validateManual(form({ quantity: '-30', retro: true, originalMonth: '2099-03' }), '2099-03')).toContain('귀속월보다 앞');
    expect(validateManual(form({ quantity: '-30', retro: true, originalMonth: '2099-02' }), '2099-03'))
      .toMatchObject({ value: -30, originalMonth: '2099-02' });
  });
  it('출처 구분: 수기 원래 월이 귀속월과 다르면 소급 조정', () => {
    expect(sourceKind({ sourceType: 'MANUAL', sourceRef: '209903', payMonth: '209903' })).toBe('MANUAL');
    expect(sourceKind({ sourceType: 'MANUAL', sourceRef: '209902', payMonth: '209903' })).toBe('RETRO');
    expect(sourceKind({ sourceType: 'ATTENDANCE', sourceRef: '209903', payMonth: '209903' })).toBe('ATTENDANCE');
    expect(sourceKind({ sourceType: 'COMP_LEAVE', sourceRef: '17', payMonth: '209903' })).toBe('COMP_LEAVE');
  });
});

describe('httpPayrollInputApi', () => {
  afterEach(() => vi.unstubAllGlobals());
  it('서버 경로를 부르고 법인 코드를 보내지 않는다', async () => {
    const fetchMock = vi.fn(async () => new Response(JSON.stringify([]), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpPayrollInputApi.list('2099-03', true);
    await httpPayrollInputApi.cancel(7, '중복');
    await httpPayrollInputApi.collectCompLeave('2099-03');
    await httpPayrollInputApi.collectAnnualLeave('2099-03');
    await httpPayrollInputApi.period('PAYROLL_MONTH', '2099-03');
    await httpPayrollInputApi.period('ATTENDANCE_MONTH', '2099-03');
    const calls = fetchMock.mock.calls as unknown as [string, RequestInit][];
    // 급여 월 단계는 급여 모듈 API(#287: 근태를 구독하지 않은 고객사도 403 없이), 근태 월은 작업 흐름 API
    expect(calls.map((c) => c[0])).toEqual([
      '/api/payroll-inputs/2099-03?includeCancelled=true', '/api/payroll-inputs/7/cancel',
      '/api/payroll-inputs/2099-03/comp-leave-expired', '/api/payroll-inputs/2099-03/annual-leave-unused',
      '/api/payroll-inputs/2099-03/period',
      '/api/work-periods/ATTENDANCE_MONTH/2099-03',
    ]);
    expect(JSON.parse(String(calls[1][1].body))).toEqual({ reason: '중복' });
  });
});

describe('PayrollInputLedger', () => {
  let host: HTMLDivElement;
  let root: Root;
  const toast = vi.fn();
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); toast.mockClear(); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  const render = async (api = createMockPayrollInputApi()) => {
    await act(async () => root.render(<PayrollInputLedger api={api} toast={toast} initialMonth="2099-03" employeeSearchApi={empSearch} />));
    await flush();
    return api;
  };
  // 사원 선택 부품(#393)용 가짜 사원 두 명.
  const fakeEmp = (empId: number): EmployeeSummary => ({
    empId, empNo: `F${empId}`, name: `가짜사원${empId}`, currentDeptId: null, jobGradeCode: null,
    jobTitleCode: null, employmentTypeCode: 'REGULAR', hireDate: '2099-01-01', retireDate: null,
  });
  const empSearch = createMockEmployeeSearchApi([fakeEmp(1), fakeEmp(2)], {});

  it('목록·단계·근태 마감을 보여 주고 사원·항목·출처로 거른다', async () => {
    await render();
    expect(host.querySelector('[aria-label="급여 단계"]')?.textContent).toContain('입력');
    expect(host.textContent).toContain('근태 마감됨');
    expect(listRows(host)).toHaveLength(2);
    expect(listRows(host)[0].textContent).toContain('가짜사원A(E0001)');
    expect(listRows(host)[0].textContent).toContain('180분');
    expect(listRows(host)[0].textContent).toContain('근태 마감 자동');

    // 사원 필터는 select 가 아니라 이름·사번 검색칸(2026-12-30)
    const empFilter = host.querySelector<HTMLInputElement>('input[aria-label="사원 필터"]')!;
    await act(async () => { empFilter.focus(); setValue(empFilter, 'E0002'); });
    const opt = [...host.querySelectorAll('[aria-label="사원 후보"] [role="option"]')];
    expect(opt).toHaveLength(1);
    await act(async () => { opt[0].dispatchEvent(new MouseEvent('mousedown', { bubbles: true })); });
    expect(listRows(host)).toHaveLength(1);
    expect(listRows(host)[0].textContent).toContain('야간근로');
    await act(async () => setValue(host.querySelector<HTMLSelectElement>('[aria-label="항목 필터"]')!, 'OVERTIME_MIN'));
    expect(listRows(host)).toHaveLength(0);
    await act(async () => setValue(host.querySelector<HTMLInputElement>('input[aria-label="사원 필터"]')!, ''));
    await act(async () => setValue(host.querySelector<HTMLSelectElement>('[aria-label="항목 필터"]')!, ''));
    await act(async () => setValue(host.querySelector<HTMLSelectElement>('[aria-label="출처 필터"]')!, 'MANUAL'));
    expect(listRows(host)).toHaveLength(0);
  });

  it('근태를 구독하지 않은 고객사(#287)는 근태 월 단계를 부르지 않고 "근태 연계 없음"으로 보인다', async () => {
    const api = createMockPayrollInputApi();
    const period = vi.spyOn(api, 'period');
    await act(async () => root.render(<PayrollInputLedger api={api} toast={toast} initialMonth="2099-03" attendanceLinked={false} />));
    await flush();
    expect(period.mock.calls.map((c) => c[0])).toEqual(['PAYROLL_MONTH']);
    expect(host.querySelector('[aria-label="급여 단계"]')?.textContent).toContain('입력');
    expect(host.textContent).toContain('근태 연계 없음');
    expect(host.querySelector('[aria-label="근태 단계"]')).toBeNull();
    expect(host.textContent).not.toContain('근태 마감 전');
    expect(host.textContent).not.toContain('근태 마감됨');
    expect(host.textContent).not.toContain('단계를 확인할 수 없어요');
  });

  it('근태를 중간 해지한 고객사(#430)는 종료 뒤 달을 서버 응답대로 "근태 연계 없음, 엑셀·수기 입력"으로 보인다', async () => {
    const api = createMockPayrollInputApi();
    const original = api.period.bind(api);
    vi.spyOn(api, 'period').mockImplementation(async (kind, month) => {
      const p = await original(kind, month);
      return kind === 'PAYROLL_MONTH' ? { ...p, attendanceLinked: false } : p;
    });
    await act(async () => root.render(<PayrollInputLedger api={api} toast={toast} initialMonth="2099-03" attendanceLinked />));
    await flush();
    expect(host.textContent).toContain('근태 연계 없음');
    expect(host.textContent).toContain('엑셀·수기 입력분으로');
    expect(host.querySelector('[aria-label="근태 단계"]')).toBeNull();
    expect(host.textContent).not.toContain('근태 마감 전');
    expect(host.textContent).not.toContain('근태 마감됨');
  });

  it('수기 입력: 금액·수량 둘 다 넣거나 근거가 없으면 막고, 맞으면 넣은 뒤 다시 읽는다', async () => {
    const api = await render();
    const manual = vi.spyOn(api, 'manual');
    await act(async () => button(host, '수기 입력').click());
    const dlg = host.querySelector<HTMLFormElement>('form[aria-label="수기 입력"]')!;
    // 사원 칸: 검색 칸에서 사번으로 찾아 고른다(#393).
    const find = dlg.querySelector<HTMLInputElement>('input[aria-label="사원 사원 찾기"]')!;
    await act(async () => { find.focus(); setValue(find, 'F2'); });
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });
    const pick = [...dlg.querySelectorAll('.emp-picker__row')].find((l) => l.textContent?.includes('가짜사원2(F2)'))!;
    await act(async () => pick.querySelector('input')!.click());
    expect(dlg.textContent).toContain('가짜사원2(F2)');
    await act(async () => {
      setValue(field(dlg, '금액'), '1000');
      setValue(field(dlg, '수량'), '30');
      setValue(field(dlg, '근거'), '누락 연장근로');
    });
    await act(async () => button(dlg, '넣기').click());
    expect(dlg.querySelector('[role=alert]')?.textContent).toBe('금액과 수량 중 하나만 입력해 주세요');
    await act(async () => { setValue(field(dlg, '금액'), ''); setValue(field(dlg, '근거'), ''); });
    await act(async () => button(dlg, '넣기').click());
    expect(dlg.querySelector('[role=alert]')?.textContent).toBe('근거를 적어 주세요');
    expect(manual).not.toHaveBeenCalled();

    await act(async () => setValue(field(dlg, '근거'), '누락 연장근로'));
    await act(async () => button(dlg, '넣기').click());
    await flush();
    expect(manual).toHaveBeenCalledWith({ empId: 2, payMonth: '2099-03', itemCode: 'OVERTIME_MIN', value: 30, originalMonth: null, reason: '누락 연장근로' });
    expect(host.querySelector('form[aria-label="수기 입력"]')).toBeNull();
    expect(listRows(host)).toHaveLength(3);
    expect(listRows(host)[2].textContent).toContain('수기');
    expect(listRows(host)[2].textContent).toContain('누락 연장근로');
  });

  it('취소: 사유 필수, 자동 적재분 안내, 취소 건 보기 토글', async () => {
    const api = await render();
    const cancel = vi.spyOn(api, 'cancel');
    await act(async () => button(listRows(host)[0] as HTMLElement, '취소').click());
    const dlg = host.querySelector<HTMLFormElement>('form[aria-label="원장 값 취소"]')!;
    expect(dlg.textContent).toContain('근태를 되돌려 다시 마감하면 다시 계산돼요');
    await act(async () => button(dlg, '취소하기').click());
    expect(dlg.querySelector('[role=alert]')?.textContent).toBe('취소 사유를 적어 주세요');
    expect(cancel).not.toHaveBeenCalled();
    await act(async () => setValue(field(dlg, '취소 사유'), '중복 적재'));
    await act(async () => button(dlg, '취소하기').click());
    await flush();
    expect(cancel).toHaveBeenCalledWith(1, '중복 적재');
    expect(listRows(host)).toHaveLength(1);

    const toggle = host.querySelector<HTMLButtonElement>('[role="switch"][aria-label="취소 건 보기"]')!;
    await act(async () => toggle.click());
    await flush();
    expect(listRows(host)).toHaveLength(2);
    expect(listRows(host)[0].textContent).toContain('취소');
    expect(listRows(host)[0].textContent).toContain('중복 적재');
    expect(button(listRows(host)[0] as HTMLElement, '취소')).toBeUndefined();
  });

  it('귀속월을 바꾸면 이전 원장과 취소 대상을 지우고 새 원장을 기다린다', async () => {
    const api = await render();
    await act(async () => button(listRows(host)[0] as HTMLElement, '취소').click());
    expect(host.querySelector('form[aria-label="원장 값 취소"]')).not.toBeNull();

    let resolveList: (rows: Awaited<ReturnType<typeof api.list>>) => void = () => undefined;
    vi.spyOn(api, 'list').mockImplementationOnce(() => new Promise((resolve) => { resolveList = resolve; }));
    await act(async () => setValue(host.querySelector<HTMLInputElement>('[aria-label="귀속월"]')!, '2099-04'));

    expect(host.querySelector('form[aria-label="원장 값 취소"]')).toBeNull();
    expect(listRows(host)).toHaveLength(0);
    expect(host.textContent).toContain('불러오는 중이에요');
    await act(async () => resolveList([]));
    expect(host.textContent).toContain('이 달 원장에 들어온 값이 없어요');
  });

  it('화면 저장 권한이 없으면 입력·반영 버튼을, 삭제 권한이 없으면 취소 버튼을 숨긴다(#250)', async () => {
    await act(async () => root.render(<PayrollInputLedger api={createMockPayrollInputApi()} toast={toast} initialMonth="2099-03" canWrite={false} />));
    await flush();
    expect(button(host, '수기 입력')).toBeUndefined();
    expect(button(host, '보상휴가 기한 경과분 반영')).toBeUndefined();
    expect(button(listRows(host)[0] as HTMLElement, '취소')).toBeTruthy();
    await act(async () => root.render(<PayrollInputLedger api={createMockPayrollInputApi()} toast={toast} initialMonth="2099-03" canDelete={false} />));
    await flush();
    expect(button(host, '수기 입력')).toBeTruthy();
    expect(button(listRows(host)[0] as HTMLElement, '취소')).toBeUndefined();
  });

  it('급여 월이 확정 이후면 입력·취소·반영 버튼을 끄고 이유를 보여 준다', async () => {
    await render(createMockPayrollInputApi({ payrollStage: 'CONFIRMED', attendanceStage: 'CLOSED' }));
    expect(host.querySelector('[role=note]')?.textContent).toContain('급여가 확정된 달이라 입력·취소할 수 없어요');
    expect(button(host, '수기 입력').disabled).toBe(true);
    expect(button(host, '보상휴가 기한 경과분 반영').disabled).toBe(true);
    expect(button(listRows(host)[0] as HTMLElement, '취소').disabled).toBe(true);
  });

  it('근태 마감 전 표시, 보상휴가 기한 경과분 반영 결과 건수', async () => {
    const api = createMockPayrollInputApi({ attendanceStage: 'REVIEW' });
    vi.spyOn(api, 'collectCompLeave').mockResolvedValueOnce({ month: '2099-03', asOf: '2099-03-31', outcomes: { INSERTED: 2, UNCHANGED: 1 }, skippedPosted: 1 });
    await render(api);
    expect(host.textContent).toContain('근태 마감 전');
    await act(async () => button(host, '보상휴가 기한 경과분 반영').click());
    await flush();
    expect(host.querySelector('[role=status]')?.textContent).toBe('보상휴가 기한 경과분 반영(기준일 2099-03-31): 새로 넣음 2건 · 그대로 1건 · 다른 달에 이미 반영 1건');
  });

  it('연차 미사용 일수 반영 결과에 제61조 촉진 완료 제외 건수를 보여 준다', async () => {
    const api = createMockPayrollInputApi();
    vi.spyOn(api, 'collectAnnualLeave').mockResolvedValueOnce({ month: '2099-03', asOf: '2099-03-31', outcomes: { INSERTED: 2 }, skippedPosted: 0, promotionExempt: 1 });
    await render(api);
    await act(async () => button(host, '연차 미사용 일수 반영').click());
    await flush();
    expect(host.querySelector('[role=status]')?.textContent).toBe('연차 미사용 일수 반영(기준일 2099-03-31): 새로 넣음 2건 · 사용 촉진 완료로 제외 1건(근로기준법 제61조)');
  });

  it('근태 미구독이면 연차 미사용 일수를 분수로 수기 입력하고 합계는 일수로 보여 준다', async () => {
    const api = createMockPayrollInputApi();
    await api.manual({ empId: 1, payMonth: '2099-03', itemCode: 'ANNUAL_LEAVE_UNUSED_DAY', value: 3, valueDen: 2, originalMonth: null, reason: '연차 1.5일 미사용' });
    await render(api);
    expect(listRows(host).find((r) => r.textContent?.includes('연차 미사용'))?.textContent).toContain('1.5일');
  });

  it('사원별 합계: 사원·항목별로 유효 값을 더한다', async () => {
    const api = createMockPayrollInputApi();
    await api.manual({ empId: 1, payMonth: '2099-03', itemCode: 'OVERTIME_MIN', value: -30, originalMonth: '2099-02', reason: '2월 과다 적재' });
    await render(api);
    expect(listRows(host).find((r) => r.textContent?.includes('소급 조정'))?.textContent).toContain('2099-02분');
    const seg = [...host.querySelectorAll<HTMLButtonElement>('[role=tab]')].find((b) => b.textContent === '사원별 합계')!;
    await act(async () => seg.click());
    const rows = [...host.querySelectorAll('[aria-label="사원별 합계"] tbody tr')].map((r) => r.textContent);
    expect(rows).toEqual(['가짜사원A(E0001)연장근로150분', '가짜사원B(E0002)야간근로60분']);
  });

  it('원장 조회가 실패하면 오류를 보여 준다', async () => {
    const api = createMockPayrollInputApi();
    vi.spyOn(api, 'list').mockRejectedValueOnce(new Error('구독하지 않은 기능이에요'));
    await render(api);
    expect(host.querySelector('[role=alert]')?.textContent).toBe('구독하지 않은 기능이에요');
  });
});

describe('급여 입력 일괄 업로드(2026-12-27)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('업로드 API 가 있으면 파일로 올리기 창을 열고, 서버 경로는 /payroll-inputs/import 아래', async () => {
    const imports = {
      template: vi.fn(), preview: vi.fn(), confirm: vi.fn(), batches: vi.fn(async () => []), undo: vi.fn(),
    };
    const api = { ...createMockPayrollInputApi(), imports };
    const empSearch = createMockEmployeeSearchApi([], {});
    await act(async () => root.render(<PayrollInputLedger api={api} toast={vi.fn()} initialMonth="2099-03" employeeSearchApi={empSearch} />));
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    act(() => button(host, '파일로 올리기').click());
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    expect(document.body.textContent).toContain('급여 입력 일괄 업로드');

    const fetchMock = vi.fn(async () => new Response(JSON.stringify([]), { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    await httpPayrollInputApi.imports!.batches();
    expect((fetchMock.mock.calls as unknown as [string][])[0][0]).toBe('/api/payroll-inputs/import/batches');
    vi.unstubAllGlobals();
  });

  it('데모(업로드 API 없음)에는 버튼이 없다', async () => {
    const empSearch = createMockEmployeeSearchApi([], {});
    await act(async () => root.render(<PayrollInputLedger api={createMockPayrollInputApi()} toast={vi.fn()} initialMonth="2099-03" employeeSearchApi={empSearch} />));
    await act(async () => { await new Promise((r) => setTimeout(r, 0)); });
    expect(button(host, '파일로 올리기')).toBeUndefined();
  });
});
