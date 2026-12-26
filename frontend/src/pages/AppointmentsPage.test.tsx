import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import css from '../styles/global.css?raw';
import {
  createMockAppointmentApi, emptyNewHire, hireDraftFromApplicant, reasonLabel, searchQuery, toAppointmentBody, toNewHireEmployee, validateAppointment, validateNewHire,
  type AppointmentApi, type AppointmentInput,
} from '../api/appointments';
import { createMockCodeApi, type Code, type CodeApi, type ReasonRule } from '../api/codes';
import { CODE_GROUPS, CODES, LEAVE_OF_ABSENCE_CODES, LEAVE_OF_ABSENCE_GROUP } from '../data/codes';
import { createMockEmployeeApi, type DeptNode, type EmployeeApi } from '../api/employees';
import { EMP_SEED } from '../data/employees';
import { createMockEmployeeSearchApi } from '../api/employeeSearch';
import { canManageAppointments, canScreen, navFor } from '../nav';
import { AppointmentWorkspace } from './AppointmentsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TODAY = '2026-11-18';
const flush = () => act(async () => { for (let i = 0; i < 4; i++) await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
function choose(el: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('change', { bubbles: true }));
}
const byText = (host: ParentNode, sel: string, text: string) =>
  [...host.querySelectorAll<HTMLElement>(sel)].find((b) => b.textContent?.trim() === text)!;
const fieldOf = (form: HTMLElement, label: string) =>
  byText(form, '.field__label', label).parentElement!.querySelector<HTMLInputElement & HTMLSelectElement & HTMLTextAreaElement>('input, select, textarea')!;

const base: AppointmentInput = {
  apptTypeCode: 'TRANSFER', effectiveDate: '2026-12-01', afterDeptId: 3, afterJobGradeCode: 'G9', afterJobTitleCode: 'T9',
  reason: ' 조직 개편 ', leaveStartDate: '2026-12-01', leaveEndDate: '2026-12-31', leaveTypeCode: 'PERSONAL',
};
const active = EMP_SEED.filter((e) => !e.retireDate || e.retireDate >= TODAY);

describe('인사발령 메뉴 권한', () => {
  it('인사담당자·관리자에게만 보인다(일반 사원은 인사기록카드에서 본인 이력만)', () => {
    expect(canManageAppointments('HR')).toBe(true);
    expect(canManageAppointments('ADMIN')).toBe(true);
    expect(canManageAppointments('EMPLOYEE')).toBe(false);
    expect(navFor('EMPLOYEE').map((n) => n.id)).not.toContain('appointments');
  });

  it('화면 권한이 오면 그것만 보고, 없으면(데모·이전 서버) 기존 역할 규칙을 쓴다(#248)', () => {
    const screens = { appointments: ['VIEW', 'WRITE'] };
    expect(canScreen(screens, 'appointments', 'WRITE', false)).toBe(true);
    expect(canScreen(screens, 'appointments', 'DELETE', true)).toBe(false);
    expect(canScreen(screens, 'retirements', 'VIEW', true)).toBe(false);
    expect(canScreen(undefined, 'appointments', 'DELETE', canManageAppointments('HR'))).toBe(true);
    expect(canScreen(undefined, 'appointments', 'VIEW', canManageAppointments('EMPLOYEE'))).toBe(false);
  });
});

const LAW = '근로기준법 제23조 제1항';
const codeOf = (code: string, sysType: string, reasonRule: ReasonRule, lawRef: string | null = null): Code => ({
  groupCode: 'APPOINTMENT_TYPE', code, name: code, description: null, sortOrder: 0, active: true, system: false, sysType, reasonRule, lawRef,
});
const TRANSFER = codeOf('TRANSFER', 'TRANSFER', 'REQUIRED', LAW);
const PROMOTION = codeOf('PROMOTION', 'GRADE_CHANGE', 'CONDITIONAL', LAW);
const RETURN = codeOf('RETURN', 'RETURN', 'OPTIONAL');
const LEAVE = codeOf('LEAVE', 'LEAVE', 'REQUIRED', LAW);

describe('발령 입력 검사·요청 본문', () => {
  it('사유는 규칙이 필수일 때만 막고, 근거 문구를 붙인다(#142)', () => {
    expect(validateAppointment({ ...base, reason: '  ' }, TRANSFER)).toBe(`발령 사유를 입력해 주세요(${LAW})`);
    expect(validateAppointment({ ...base, reason: '  ' }, codeOf('X', 'TRANSFER', 'REQUIRED'))).toBe('발령 사유를 입력해 주세요');
    expect(validateAppointment({ ...base, apptTypeCode: 'RETURN', reason: '' }, RETURN)).toBeNull();
    // 조건부(직급 하향 등)는 이전 직급이 필요해 서버가 판단한다
    expect(validateAppointment({ ...base, apptTypeCode: 'PROMOTION', reason: '' }, PROMOTION)).toBeNull();
    expect(validateAppointment({ ...base, apptTypeCode: '' }, undefined)).toBe('발령 유형을 선택해 주세요');
    expect(validateAppointment({ ...base, afterDeptId: null }, TRANSFER)).toBe('전보할 부서를 선택해 주세요');
    expect(validateAppointment({ ...base, apptTypeCode: 'PROMOTION', afterJobGradeCode: null }, PROMOTION)).toBe('발령 직급을 선택해 주세요');
    expect(validateAppointment(base, TRANSFER)).toBeNull();
  });

  it('사유란 이름은 규칙을 따른다', () => {
    expect(reasonLabel(TRANSFER)).toBe(`발령 사유 (${LAW})`);
    expect(reasonLabel(RETURN)).toBe('발령 사유 (선택)');
    expect(reasonLabel(codeOf('X', 'TRANSFER', 'REQUIRED'))).toBe('발령 사유 (필수)');
  });

  it('휴직은 시작·종료 예정일이 필수이고 순서가 맞아야 한다', () => {
    const leave = { ...base, apptTypeCode: 'LEAVE' };
    // #115 휴직 유형(연차 출근율 처리를 가른다)도 필수
    expect(validateAppointment({ ...leave, leaveTypeCode: null }, LEAVE)).toBe('휴직 발령은 휴직 유형을 선택해 주세요');
    expect(validateAppointment({ ...leave, leaveEndDate: null }, LEAVE)).toBe('휴직 발령은 휴직 시작일과 종료 예정일을 입력해 주세요');
    expect(validateAppointment({ ...leave, leaveStartDate: '2026-11-30' }, LEAVE)).toBe('휴직 시작일은 발령일 이후여야 해요');
    expect(validateAppointment({ ...leave, leaveEndDate: '2026-11-30' }, LEAVE)).toBe('휴직 종료 예정일은 휴직 시작일 이후여야 해요');
    expect(validateAppointment(leave, LEAVE)).toBeNull();
  });

  it('처리방식이 바꾸지 않는 항목은 비워서 보낸다', () => {
    expect(toAppointmentBody(base, 'TRANSFER')).toEqual({
      apptTypeCode: 'TRANSFER', effectiveDate: '2026-12-01', afterDeptId: 3, afterJobGradeCode: null, afterJobTitleCode: null,
      reason: '조직 개편', leaveStartDate: null, leaveEndDate: null, retireReasonCode: null, leaveTypeCode: null,
    });
    expect(toAppointmentBody({ ...base, apptTypeCode: 'LEAVE' }, 'LEAVE').leaveTypeCode).toBe('PERSONAL');
    expect(toAppointmentBody({ ...base, apptTypeCode: 'TITLE_CHANGE', afterJobTitleCode: '' }, 'TITLE_CHANGE').afterJobTitleCode).toBeNull();
    expect(toAppointmentBody({ ...base, apptTypeCode: 'REWARD' }, 'RECORD_ONLY')).toMatchObject({ afterDeptId: null, afterJobGradeCode: null, leaveStartDate: null });
  });

  it('신규 입사자(#446): 사원 등록 규칙과 입사 발령 부서·직급을 검사하고, 합격자 정보로 입력을 미리 채운다', () => {
    const hire = { ...base, apptTypeCode: 'HIRE', effectiveDate: '2026-12-01' };
    const n = { ...emptyNewHire(), name: '예시입사자', gender: 'M' as const, birthDate: '2000-02-29', employmentTypeCode: 'REGULAR', address: '가상시 예시구 샘플로 3', jobDescription: '영업 지원' };
    expect(validateNewHire(n, hire)).toBeNull();
    expect(validateNewHire({ ...n, name: ' ' }, hire)).toBe('성명을 입력해 주세요');
    expect(validateNewHire({ ...n, siteCode: 'X1' }, hire)).toBe('사업장코드는 S01 형식이에요');
    expect(validateNewHire({ ...n, birthDate: '2026-12-01' }, hire)).toBe('생년월일은 입사일(발령일)보다 앞이어야 해요');
    expect(validateNewHire(n, { ...hire, afterDeptId: null })).toBe('입사 발령은 소속 부서를 선택해 주세요');
    expect(validateNewHire(n, { ...hire, afterJobGradeCode: null })).toBe('입사 발령은 직급을 선택해 주세요');
    // 기간제(·단시간) 고용형태는 계약기간이 있어야 한다(서버 EmployeeService.validate 와 같음)
    const fixed = { ...n, employmentTypeCode: 'FIXED_TERM' };
    expect(validateNewHire(fixed, hire, 'FIXED_TERM')).toBe('기간제 근로자는 계약기간(시작일·종료일)을 입력해 주세요');
    expect(validateNewHire({ ...fixed, contractStartDate: '2026-12-01' }, hire, 'FIXED_TERM_PART_TIME')).toBe('기간제 근로자는 계약기간(시작일·종료일)을 입력해 주세요');
    expect(validateNewHire({ ...fixed, contractStartDate: '2026-12-01', contractEndDate: '2027-11-30' }, hire, 'FIXED_TERM')).toBeNull();
    expect(validateNewHire({ ...fixed, contractStartDate: '2026-12-01', contractEndDate: '2026-11-30' }, hire, 'FIXED_TERM')).toBe('계약 종료일이 시작일보다 빨라요');
    expect(toNewHireEmployee({ ...fixed, contractStartDate: '2026-12-01', contractEndDate: '2027-11-30' }, '2026-12-01'))
      .toMatchObject({ contractStartDate: '2026-12-01', contractEndDate: '2027-11-30' });
    expect(toNewHireEmployee(n, '2026-12-01')).toMatchObject({ contractStartDate: null, contractEndDate: null });
    expect(toNewHireEmployee({ ...n, siteCode: 's02', workEmail: ' ' }, '2026-12-01')).toMatchObject({
      siteCode: 'S02', hireDate: '2026-12-01', deptId: null, jobGradeCode: null, jobTitleCode: null, rrn: null, workEmail: null,
    });
    expect(hireDraftFromApplicant({ name: ' 예시합격자 ', birthDate: '1999-01-01', gender: 'F', employmentTypeCode: 'REGULAR' }))
      .toEqual({ ...emptyNewHire(), name: '예시합격자', birthDate: '1999-01-01', gender: 'F', employmentTypeCode: 'REGULAR' });
  });

  it('목록 조회는 입력한 조건만 쿼리에 담는다', () => {
    expect(searchQuery({ confirmed: null, type: '', from: '', to: '', deptId: null })).toBe('');
    expect(searchQuery({ confirmed: false, type: 'LEAVE', from: '2026-01-01', to: '2026-12-31', deptId: 7 }))
      .toBe('?confirmed=false&type=LEAVE&from=2026-01-01&to=2026-12-31&deptId=7');
  });
});

describe('AppointmentWorkspace (발령 목록·등록·확정·취소·일괄 발령)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(api: AppointmentApi, employees: EmployeeApi = createMockEmployeeApi({ employees: EMP_SEED }), codes: CodeApi = createMockCodeApi(),
    can: { canWrite?: boolean; canDelete?: boolean } = {}) {
    await act(async () => {
      root.render(<AppointmentWorkspace api={api} employees={employees} codes={codes} today={TODAY} {...can}
        employeeSearch={createMockEmployeeSearchApi(EMP_SEED)} />);
    });
    await flush();
  }

  it('화면 권한(#248): 조회만이면 등록·확정·삭제·취소가 없고, 저장이면 등록·확정만, 삭제까지면 삭제·취소도 보인다', async () => {
    const api = createMockAppointmentApi();
    const emp = active[0].empId;
    await api.bulk([emp], { ...base, reason: '미확정' }, false);
    await api.bulk([emp], { ...base, effectiveDate: '2026-11-01', reason: '확정' }, true);
    const buttons = () => [...host.querySelectorAll('.appt-actions button')].map((b) => b.textContent?.trim());

    await mount(api, undefined, undefined, { canWrite: false, canDelete: false });
    expect(form()).toBeNull();
    expect(buttons()).toEqual([]);

    await mount(api, undefined, undefined, { canWrite: true, canDelete: false });
    expect(form()).not.toBeNull();
    expect(buttons()).toEqual(['확정']);

    await mount(api, undefined, undefined, { canWrite: true, canDelete: true });
    expect(buttons().sort()).toEqual(['삭제', '취소 발령', '확정'].sort());
  });
  const form = () => host.querySelector<HTMLFormElement>('form[aria-label="발령 등록"]')!;
  // 사원 선택 부품(#393): 검색 칸에 사번을 넣고 결과 상자에서 고른다.
  const searchRows = async (needle: string) => {
    const find = host.querySelector<HTMLInputElement>('input[aria-label="대상 사원 사원 찾기"]')!;
    await act(async () => { find.focus(); type(find, needle); });
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });
    return [...host.querySelectorAll<HTMLLabelElement>('.emp-picker__row')];
  };
  const pick = async (e: { name: string; empNo: string }) => {
    const row = (await searchRows(e.empNo)).find((l) => l.textContent?.includes(`${e.name}(${e.empNo})`))!;
    await act(async () => { row.querySelector('input')!.click(); });
  };
  const chips = () => host.querySelector('[aria-label="대상 사원 고른 사원"]')?.textContent ?? '';
  const submit = async () => { await act(async () => { form().requestSubmit(); }); await flush(); };
  const rowsText = () => [...host.querySelectorAll('.appt-table tbody tr')].map((r) => r.textContent ?? '');

  it('전체 사원으로 이름을 표시하고 발령일에 재직 중인 사원만 대상으로 보여 준다', async () => {
    const retired = EMP_SEED.find((e) => e.retireDate === '2025-06-30')!;
    const retiring = EMP_SEED.find((e) => e.retireDate === '2099-12-31')!;
    const api = createMockAppointmentApi();
    await api.bulk([retired.empId], { ...base, apptTypeCode: 'RETURN', effectiveDate: '2025-01-01', reason: '과거 복직' }, false);
    const employees = createMockEmployeeApi({ employees: EMP_SEED });
    const list = vi.spyOn(employees, 'list');

    await mount(api, employees);

    expect(list).toHaveBeenCalledWith(true);
    expect(rowsText()[0]).toContain(`${retired.name}(${retired.empNo})`);
    expect((await searchRows(retiring.empNo)).some((l) => l.textContent?.includes(retiring.name))).toBe(true);
    expect((await searchRows(retired.empNo)).some((l) => l.textContent?.includes(retired.name))).toBe(false);

    await act(async () => { type(fieldOf(form(), '발령일'), '2025-06-30'); });
    await flush();
    expect((await searchRows(retired.empNo)).some((l) => l.textContent?.includes(retired.name))).toBe(true);
  });

  it('발령일이 바뀌면 그 날짜의 조직을 조회해 발령 부서 선택지를 갱신한다', async () => {
    const futureDept: DeptNode = {
      deptId: 99, deptCode: 'FUTURE', name: '미래신설팀(예시)', parentDeptId: null, headEmpId: null,
      sortOrder: 99, validFrom: '2027-01-01', validTo: null, children: [],
    };
    const employees = createMockEmployeeApi({ employees: EMP_SEED });
    const originalOrgTree = employees.orgTree.bind(employees);
    const orgTree = vi.spyOn(employees, 'orgTree').mockImplementation(async (date) => {
      const tree = await originalOrgTree(date);
      return date >= '2027-01-01' ? { ...tree, roots: [...tree.roots, futureDept] } : tree;
    });

    await mount(createMockAppointmentApi(), employees);
    await act(async () => { choose(fieldOf(form(), '발령 유형'), 'TRANSFER'); });
    expect([...fieldOf(form(), '발령 부서').querySelectorAll('option')].some((o) => o.textContent?.includes(futureDept.name))).toBe(false);

    await act(async () => { type(fieldOf(form(), '발령일'), '2027-01-01'); });
    await flush();

    expect(orgTree).toHaveBeenCalledWith('2027-01-01');
    expect([...fieldOf(form(), '발령 부서').querySelectorAll('option')].some((o) => o.textContent?.includes(futureDept.name))).toBe(true);
  });

  it('여러 사원을 골라 한 번에 등록·확정하고, 일부 실패하면 사원별 결과와 실패 사원 선택을 남긴다', async () => {
    const [a, b] = active;
    // b 만 실패시키는 가짜 서버(예: 휴직 중 사원 승진 불가 같은 서버 규칙)
    const api = createMockAppointmentApi([], active.filter((e) => e !== b).map((e) => e.empId));
    const bulk = vi.spyOn(api, 'bulk');
    await mount(api, undefined, createMockCodeApi({ groups: [...CODE_GROUPS, LEAVE_OF_ABSENCE_GROUP], codes: [...CODES, ...LEAVE_OF_ABSENCE_CODES] }));

    await pick(a);
    await pick(b);
    await act(async () => { choose(fieldOf(form(), '발령 유형'), 'LEAVE'); });
    await act(async () => { choose(fieldOf(form(), '휴직 유형'), 'PARENTAL_LEAVE'); });
    await act(async () => {
      type(fieldOf(form(), '발령일'), '2026-12-01');
      type(fieldOf(form(), '휴직 시작일'), '2026-12-01');
      type(fieldOf(form(), '휴직 종료 예정일'), '2027-05-31');
      type(fieldOf(form(), `발령 사유 (${LAW})`), '육아휴직 신청');
      byText(form(), 'label', '등록하면서 바로 확정').querySelector<HTMLButtonElement>('[role="switch"]')!.click();
    });
    expect(byText(form(), 'button', '2명 일괄 발령')).toBeTruthy();
    await submit();

    expect(bulk).toHaveBeenCalledWith([a.empId, b.empId], expect.objectContaining({ apptTypeCode: 'LEAVE', reason: '육아휴직 신청', leaveTypeCode: 'PARENTAL_LEAVE' }), true);
    const result = host.querySelector<HTMLElement>('[aria-label="발령 결과"]')!;
    expect(result.textContent).toContain('등록·확정 1명');
    expect(result.textContent).toContain('실패 1명');
    const items = [...result.querySelectorAll('li')];
    expect(items[0].textContent).toContain('성공');
    expect(items[1].textContent).toContain('실패');
    expect(items[1].textContent).toContain(`사원이 없어요: ${b.empId}`);
    // 성공한 사원은 선택이 풀리고 실패한 사원만 남는다
    expect(chips()).not.toContain(a.name);
    expect(chips()).toContain(b.name);
    // 목록이 새로 고쳐져 확정된 발령이 보인다
    expect(rowsText()).toHaveLength(1);
    expect(rowsText()[0]).toContain('확정');
    expect(rowsText()[0]).toContain('2026-12-01 ~ 2027-05-31');
  });

  it('발령일을 잘못 편집한 상태에서는 이전 날짜로 제출하지 않는다', async () => {
    const api = createMockAppointmentApi();
    const bulk = vi.spyOn(api, 'bulk');
    await mount(api);
    await pick(active[0]);
    await act(async () => {
      choose(fieldOf(form(), '발령 유형'), 'RETURN');
      type(fieldOf(form(), '발령일'), '2026-02-30');
    });

    await submit();

    expect(fieldOf(form(), '발령일').checkValidity()).toBe(false);
    expect(bulk).not.toHaveBeenCalled();
  });

  it('사원을 고르지 않거나 필수 사유가 없으면 서버에 보내지 않고, 사유 선택 유형은 사유 없이 보낸다', async () => {
    const api = createMockAppointmentApi();
    const bulk = vi.spyOn(api, 'bulk');
    await mount(api);
    await submit();
    expect(form().querySelector('[role="alert"]')?.textContent).toBe('발령할 사원을 선택해 주세요');
    await pick(active[0]);
    await act(async () => { choose(fieldOf(form(), '발령 유형'), 'TRANSFER'); });
    await submit();
    expect(form().querySelector('[role="alert"]')?.textContent).toBe(`발령 사유를 입력해 주세요(${LAW})`);
    expect(bulk).not.toHaveBeenCalled();

    await act(async () => { choose(fieldOf(form(), '발령 유형'), 'RETURN'); });
    expect(byText(form(), '.field__label', '발령 사유 (선택)')).toBeTruthy();
    await submit();
    expect(bulk).toHaveBeenCalledWith([active[0].empId], expect.objectContaining({ apptTypeCode: 'RETURN', reason: '' }), false);
    expect(host.querySelector('[aria-label="발령 결과"]')?.textContent).toContain('등록 1명');
  });

  it('관리자가 추가한 발령코드를 바로 등록에 쓰고, 입력 칸은 처리방식이 정한다(#142)', async () => {
    const codes = createMockCodeApi();
    const common = { description: null, sortOrder: 80, active: true };
    await codes.create('APPOINTMENT_TYPE', { ...common, code: 'DEMOTION', name: '강등', sysType: 'GRADE_CHANGE' });
    await codes.updateApptRule('DEMOTION', { reasonRule: 'REQUIRED', lawRef: LAW });
    await codes.create('APPOINTMENT_TYPE', { ...common, code: 'REWARD', name: '포상', sysType: 'RECORD_ONLY' });
    await mount(createMockAppointmentApi(), undefined, codes);

    const options = [...fieldOf(form(), '발령 유형').querySelectorAll('option')].map((o) => o.textContent);
    expect(options).toEqual(expect.arrayContaining(['강등', '포상']));
    // #446: 입사 처리방식도 이 화면에서 고른다(신규 입사자 사원을 함께 만들거나, 등록한 사원을 고른다)
    expect(options).toContain('입사');

    await act(async () => { choose(fieldOf(form(), '발령 유형'), 'DEMOTION'); });
    expect(byText(form(), '.field__label', '발령 직급')).toBeTruthy();
    expect(byText(form(), '.field__label', `발령 사유 (${LAW})`)).toBeTruthy();

    await act(async () => { choose(fieldOf(form(), '발령 유형'), 'REWARD'); });
    expect(byText(form(), '.field__label', '발령 직급')).toBeUndefined();
    expect(byText(form(), '.field__label', '발령 부서')).toBeUndefined();
    expect(byText(form(), '.field__label', '발령 사유 (선택)')).toBeTruthy();
  });

  it('입사 발령(#446): 신규 입사자 정보를 받아 사원과 입사 발령을 함께 저장하고, 이미 등록한 사원 방식도 남아 있다', async () => {
    const api = createMockAppointmentApi();
    const newHire = vi.spyOn(api, 'newHire');
    const bulk = vi.spyOn(api, 'bulk');
    await mount(api);
    await act(async () => { choose(fieldOf(form(), '발령 유형'), 'HIRE'); });
    // 신규 입사자가 기본: 사원 선택 대신 입사자 정보, 주민등록번호 칸은 없다
    expect(host.querySelector('input[aria-label="대상 사원 사원 찾기"]')).toBeNull();
    expect(form().textContent).not.toContain('주민등록번호 (');
    const dept = fieldOf(form(), '발령 부서').querySelectorAll('option')[1].getAttribute('value')!;
    const grade = fieldOf(form(), '발령 직급').querySelectorAll('option')[1].getAttribute('value')!;
    const empType = fieldOf(form(), '고용형태').querySelectorAll('option')[1].getAttribute('value')!;

    await submit();
    expect(form().querySelector('[role="alert"]')?.textContent).toBe('성명을 입력해 주세요');
    expect(newHire).not.toHaveBeenCalled();

    await act(async () => {
      type(fieldOf(form(), '성명'), '예시입사자');
      choose(fieldOf(form(), '성별'), 'F');
      type(fieldOf(form(), '생년월일'), '2000-02-29');
      choose(fieldOf(form(), '고용형태'), empType);
      type(fieldOf(form(), '주소'), '가상시 예시구 샘플로 3');
      type(fieldOf(form(), '종사 업무'), '영업 지원');
      type(fieldOf(form(), '회사 이메일 (선택)'), 'New.Hire@example.com');
      type(fieldOf(form(), '발령일 (입사일)'), '2026-12-01');
    });
    await flush();
    await act(async () => { choose(fieldOf(form(), '발령 부서'), dept); choose(fieldOf(form(), '발령 직급'), grade); });
    expect(byText(form(), 'button', '신규 입사 발령 등록')).toBeTruthy();

    // 기간제 고용형태를 고르면 계약기간 칸이 나오고, 비우면 막는다. 기간제가 아니면 칸이 없다
    expect(byText(form(), '.field__label', '계약 시작일')).toBeUndefined();
    await act(async () => { choose(fieldOf(form(), '고용형태'), 'FIXED_TERM'); });
    expect(byText(form(), '.field__label', '계약 종료일')).toBeTruthy();
    await submit();
    expect(form().querySelector('[role="alert"]')?.textContent).toBe('기간제 근로자는 계약기간(시작일·종료일)을 입력해 주세요');
    expect(newHire).not.toHaveBeenCalled();
    await act(async () => { type(fieldOf(form(), '계약 시작일'), '2026-12-01'); type(fieldOf(form(), '계약 종료일'), '2027-11-30'); });
    await act(async () => { choose(fieldOf(form(), '고용형태'), empType); });
    expect(byText(form(), '.field__label', '계약 시작일')).toBeUndefined();
    await act(async () => { choose(fieldOf(form(), '고용형태'), 'FIXED_TERM'); });
    // 기간제가 아닌 형태로 바꿨을 때 계약기간을 비웠으므로 다시 입력한다
    expect(fieldOf(form(), '계약 시작일').value).toBe('');
    await act(async () => { type(fieldOf(form(), '계약 시작일'), '2026-12-01'); type(fieldOf(form(), '계약 종료일'), '2027-11-30'); });
    await submit();

    expect(newHire).toHaveBeenCalledWith(
      expect.objectContaining({
        name: '예시입사자', gender: 'F', hireDate: '2026-12-01', deptId: null, jobGradeCode: null, rrn: null, workEmail: 'New.Hire@example.com',
        employmentTypeCode: 'FIXED_TERM', contractStartDate: '2026-12-01', contractEndDate: '2027-11-30',
      }),
      expect.objectContaining({ apptTypeCode: 'HIRE', effectiveDate: '2026-12-01', afterDeptId: Number(dept), afterJobGradeCode: grade }),
    );
    expect(host.querySelector('[role="status"]')?.textContent).toContain('예시입사자 신규 입사자를 등록하고 입사 발령');
    expect(rowsText()).toHaveLength(1);
    expect(rowsText()[0]).toContain('미확정');
    // 입력은 비워져 다음 입사자를 바로 넣을 수 있다
    expect(fieldOf(form(), '성명').value).toBe('');

    // 이미 등록한 사원 방식: 사원을 골라 기존 일괄 등록으로 보낸다
    await act(async () => { byText(form(), 'label', '이미 등록한 사원').querySelector('input')!.click(); });
    expect(host.querySelector('input[aria-label="대상 사원 사원 찾기"]')).not.toBeNull();
    expect(byText(form(), '.field__label', '성명')).toBeUndefined();
    await pick(active[0]);
    await act(async () => { type(fieldOf(form(), '발령일'), '2026-12-01'); });
    await flush();
    await act(async () => { choose(fieldOf(form(), '발령 부서'), dept); choose(fieldOf(form(), '발령 직급'), grade); });
    await submit();
    expect(bulk).toHaveBeenCalledWith([active[0].empId], expect.objectContaining({ apptTypeCode: 'HIRE' }), false);
    expect(newHire).toHaveBeenCalledTimes(1);
  });

  it('미확정 발령을 확정하고, 확정 발령은 사유를 적어 취소 발령을 만든다', async () => {
    const api = createMockAppointmentApi();
    await api.bulk([active[0].empId], { ...base, apptTypeCode: 'RETURN', reason: '복직 신청' }, false);
    await mount(api);
    expect(rowsText()[0]).toContain('미확정');

    await act(async () => { byText(host, '.appt-actions button', '확정').click(); });
    await flush();
    expect(rowsText()[0]).toContain('확정');

    // 취소 사유 필수 여부는 회사 설정(기본 필수)이라 서버가 거부한다
    await act(async () => { byText(host, '.appt-actions button', '취소 발령').click(); });
    await act(async () => { document.querySelector<HTMLFormElement>('form[aria-label="취소 발령"]')!.requestSubmit(); });
    await flush();
    expect(host.querySelector('.emp-list [role="alert"]')?.textContent).toBe('발령 사유를 입력해 주세요');

    await act(async () => { byText(host, '.appt-actions button', '취소 발령').click(); });
    const dialog = document.querySelector<HTMLFormElement>('form[aria-label="취소 발령"]')!;
    await act(async () => { type(fieldOf(dialog, '취소 사유'), '복직일 착오'); });
    await act(async () => { dialog.requestSubmit(); });
    await flush();

    const rows = rowsText();
    expect(rows).toHaveLength(2);
    expect(rows.some((t) => t.includes('복직 취소') && t.includes('미확정') && t.includes('복직일 착오'))).toBe(true);
    expect(rows.some((t) => t.includes('복직 신청') && t.includes('취소 대기'))).toBe(true);
    expect(byText(host, '.appt-actions button', '취소 발령')).toBeUndefined();

    await mount(api, undefined, undefined, { canWrite: true, canDelete: false });
    expect(byText(host, '.appt-actions button', '확정')).toBeUndefined();
    await mount(api, undefined, undefined, { canWrite: false, canDelete: true });
    await act(async () => { byText(host, '.appt-actions button', '확정').click(); });
    await flush();
    expect(rowsText().some((t) => t.includes('복직 신청') && t.includes('취소됨'))).toBe(true);
  });

  it('유형·확정 여부·기간 필터를 서버 조회 조건으로 보낸다', async () => {
    const api = createMockAppointmentApi();
    const search = vi.spyOn(api, 'search');
    await mount(api);
    await act(async () => { choose(host.querySelector<HTMLSelectElement>('select[aria-label="발령 유형"]')!, 'PROMOTION'); });
    await act(async () => { byText(host, '[role="radio"]', '미확정').click(); });
    await act(async () => { type(host.querySelector<HTMLInputElement>('input[aria-label="발령일 시작"]')!, '2026-01-01'); });
    await flush();
    expect(search).toHaveBeenLastCalledWith({ type: 'PROMOTION', confirmed: false, from: '2026-01-01', to: '', deptId: null });
    await act(async () => { type(host.querySelector<HTMLInputElement>('input[aria-label="발령일 끝"]')!, '2025-12-31'); });
    await flush();
    expect(host.querySelector('.emp-list [role="alert"]')?.textContent).toBe('조회 종료일은 시작일 이후여야 해요');
  });

  it('모바일에서는 발령 한 건이 카드 한 장으로, 처리 버튼은 아래 줄로 내려간다', () => {
    const mobile = css.slice(css.indexOf('@media (max-width: 899px)'));
    expect(mobile).toContain('.emp-table tbody tr {');
    expect(mobile).toContain('.appt-table .appt-actions { order: 4; flex: 1 0 100%;');
    expect(mobile).toContain('.appt-filters > .input { flex: 1 1 100%; }');
  });
});
