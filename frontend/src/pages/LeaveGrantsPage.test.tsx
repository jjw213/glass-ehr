import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockAttendanceCodeApi } from '../api/attendanceCodes';
import { createMockCodeApi } from '../api/codes';
import {
  createMockLeaveGrantApi, daysText, entrySourceLabel, grantImportTemplate, readText, splitImportError, stripBom, validateRule, type LeaveGrantRuleInput,
} from '../api/leaveGrants';
import { createMockOrgApi } from '../api/org';
import { createMockTargetRuleApi } from '../api/targetRules';
import { navGroupsFor } from '../nav';
import { canManageLeaveGrants, LeaveGrantManager } from './LeaveGrantsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('input', { bubbles: true }));
}
function pick(el: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event('change', { bubbles: true }));
}
const buttonByText = (host: Element, text: string) =>
  [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)!;

describe('휴가 부여 관리 메뉴', () => {
  it('LEAVE_GRANT_MANAGE 가 있으면 근태관리의 근태코드 관리 바로 위에 보인다', () => {
    const items = navGroupsFor('HR', ['LEAVE_GRANT_MANAGE', 'CODE_WRITE']).find((g) => g.module.id === 'attendance')!.items.map((n) => n.id);
    expect(items.indexOf('leaveGrants')).toBe(items.indexOf('attendanceCodes') - 1);
    expect(canManageLeaveGrants(['LEAVE_GRANT_MANAGE'])).toBe(true);
  });
  it('권한이 없으면 메뉴가 안 보인다', () => {
    const items = navGroupsFor('HR', ['CODE_WRITE']).flatMap((g) => g.items.map((n) => n.id));
    expect(items).not.toContain('leaveGrants');
    expect(canManageLeaveGrants([])).toBe(false);
  });
});

describe('validateRule', () => {
  const base: LeaveGrantRuleInput = {
    leaveTypeCode: 'CONDOLENCE', ruleName: '리프레시', grantCycle: 'HIRE_ANNIVERSARY', periodStart: null, periodEnd: null,
    validityType: 'MONTHS', validityMonths: 12, target: null, carryOver: false, carryOverLimitDays: null,
    validFrom: '2026-01-01', validTo: null, active: true, steps: [{ minServiceMonths: 0, days: 1 }],
  };
  it('주기·유효기간에 맞지 않는 칸과 잘못된 값을 막는다', () => {
    expect(validateRule(base)).toBeNull();
    expect(validateRule({ ...base, grantCycle: 'PERIOD', validityType: 'PERIOD_END', validityMonths: null, periodStart: '0229', periodEnd: '0831' }))
      .toContain('MMDD');
    expect(validateRule({ ...base, validityType: 'PERIOD_END', validityMonths: null })).toContain('기간 한정');
    expect(validateRule({ ...base, steps: [{ minServiceMonths: 0, days: 1.3 }] })).toContain('0.5일');
    expect(validateRule({ ...base, steps: [{ minServiceMonths: 0, days: 1 }, { minServiceMonths: 0, days: 2 }] })).toContain('두 번');
    expect(validateRule({ ...base, carryOver: true, carryOverLimitDays: null })).toContain('이월 한도');
    expect(validateRule({ ...base, validTo: '2025-12-31' })).toContain('종료일');
  });
});

describe('LeaveGrantManager 발생 규칙 탭', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(opts: Parameters<typeof createMockLeaveGrantApi>[0] = {}, perms: { canWrite?: boolean; canDelete?: boolean } = {}) {
    const api = createMockLeaveGrantApi(opts);
    const toast = vi.fn();
    await act(async () => {
      root.render(<LeaveGrantManager api={api} codeApi={createMockAttendanceCodeApi()} toast={toast} today="2026-12-23"
        targetApi={createMockTargetRuleApi()} orgApi={createMockOrgApi()} commonCodeApi={createMockCodeApi()} {...perms} />);
    });
    await flush();
    await flush();
    return { api, toast };
  }
  const el = <T extends Element>(label: string) => host.querySelector<T>(`[aria-label="${label}"]`)!;
  const click = async (b: Element) => { await act(async () => { (b as HTMLElement).click(); }); await flush(); await flush(); };
  const submit = async () => {
    await act(async () => { host.querySelector<HTMLFormElement>('.modal form')!.requestSubmit(); });
    await flush();
    await flush();
  };
  const ruleNames = () => [...host.querySelectorAll('tbody .table__main')].map((c) => c.firstChild?.textContent);

  it('목록에 규칙 이름·휴가 종류 이름·주기·유효기간·대상·사용 여부·적용 기간과 법정 연차 안내를 보여 준다', async () => {
    await mount();
    expect(host.querySelector('[role="tab"][aria-selected="true"]')!.textContent).toBe('발생 규칙');
    expect(host.textContent).toContain('근로기준법 제60조');
    expect(ruleNames()).toEqual(['근속 리프레시 휴가', '여름휴가']);
    const text = host.querySelector('tbody')!.textContent!;
    expect(text).toContain('경조사');
    expect(text).toContain('기간 한정 (7월 1일 ~ 8월 31일)');
    expect(text).toContain('발생일부터 12개월');
    expect(text).toContain('모든 재직 사원');
    expect(text).toContain('2026-01-01 ~ 계속');
  });

  it('권한이 없으면 추가·수정·삭제 버튼을 숨기고 사용처 보기만 남긴다', async () => {
    await mount({}, { canWrite: false, canDelete: false });
    expect(buttonByText(host, '규칙 추가')).toBeUndefined();
    expect(host.querySelector('[aria-label="여름휴가 수정"]')).toBeNull();
    expect(host.querySelector('[aria-label="여름휴가 삭제"]')).toBeNull();
    expect(host.querySelector('[aria-label="여름휴가 사용처"]')).not.toBeNull();
  });

  it('규칙을 추가하고, 기간 한정일 때만 MMDD 칸을 보이며, 근속 단계 행을 늘리고 줄인다', async () => {
    const { api, toast } = await mount({ rules: [] });
    expect(host.textContent).toContain('등록된 발생 규칙이 없어요');
    await click(buttonByText(host, '규칙 추가'));
    expect(host.querySelector('[aria-label="기간 시작"]')).toBeNull();
    // 휴가 종류는 회사 약정휴가·무급휴가 근태코드만
    const opts = [...el<HTMLSelectElement>('휴가 종류').options].map((o) => o.value);
    expect(opts).toContain('CONDOLENCE');
    expect(opts).not.toContain('ANNUAL');
    await act(async () => { pick(el('휴가 종류'), 'FOUNDATION_DAY'); });
    await act(async () => { type(el('규칙 이름'), '여름 특별휴가'); });
    await act(async () => { pick(el('발생 주기'), 'PERIOD'); });
    expect(host.querySelector('[aria-label="기간 시작"]')).not.toBeNull();
    await act(async () => { pick(el('유효기간'), 'PERIOD_END'); });
    expect(host.querySelector('[aria-label="유효 개월 수"]')).toBeNull();
    await act(async () => { type(el('기간 시작'), '0701'); type(el('기간 끝'), '0831'); });
    await click(buttonByText(host, '구간 추가'));
    await act(async () => {
      type(el('1번째 구간 일수'), '2');
      type(el('2번째 구간 최소 근속월수'), '36');
      type(el('2번째 구간 일수'), '3.5');
    });
    await click(buttonByText(host, '구간 추가'));
    await click(el('3번째 구간 삭제'));
    expect(host.querySelector('[aria-label="3번째 구간 일수"]')).toBeNull();
    await click(el('이월'));
    await act(async () => { type(el('이월 한도 일수'), '1'); });
    await submit();
    expect(toast).toHaveBeenCalledWith("발생 규칙 '여름 특별휴가'을 추가했어요");
    const [saved] = await api.rules();
    expect(saved).toMatchObject({
      leaveTypeCode: 'FOUNDATION_DAY', grantCycle: 'PERIOD', periodStart: '0701', periodEnd: '0831', validityType: 'PERIOD_END',
      validityMonths: null, target: null, carryOver: true, carryOverLimitDays: 1, validFrom: '2026-12-23',
      steps: [{ minServiceMonths: 0, days: 2 }, { minServiceMonths: 36, days: 3.5 }],
    });
    expect(ruleNames()).toEqual(['여름 특별휴가']);
  });

  it('잘못된 입력은 저장하지 않고 안내한다', async () => {
    const { api } = await mount({ rules: [] });
    await click(buttonByText(host, '규칙 추가'));
    await act(async () => { type(el('규칙 이름'), '빈 일수'); });
    await submit();
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('일수');
    expect(await api.rules()).toEqual([]);
  });

  it('규칙을 수정한다(휴가 종류는 바꿀 수 없다)', async () => {
    const { api, toast } = await mount();
    await click(el('근속 리프레시 휴가 수정'));
    expect(el<HTMLSelectElement>('휴가 종류').disabled).toBe(true);
    await act(async () => { type(el('유효 개월 수'), '24'); });
    await click(el('사용 여부'));
    await submit();
    expect(toast).toHaveBeenCalledWith("발생 규칙 '근속 리프레시 휴가'을 수정했어요");
    const r = (await api.rules()).find((x) => x.ruleId === 1)!;
    expect(r.validityMonths).toBe(24);
    expect(r.active).toBe(false);
    expect(host.textContent).toContain('사용 안 함');
  });

  it('원장에 안 쓰인 규칙은 삭제한다', async () => {
    const { api } = await mount();
    await click(el('여름휴가 삭제'));
    await click(buttonByText(host.querySelector('.modal')!, '삭제'));
    expect((await api.rules()).map((r) => r.ruleId)).toEqual([1]);
  });

  it('원장에 쓰인 규칙은 409 안내와 사용처 보기를 띄운다', async () => {
    const { api } = await mount();
    await click(el('근속 리프레시 휴가 삭제'));
    await click(buttonByText(host.querySelector('.modal')!, '삭제'));
    expect(host.querySelector('[role="alert"]')!.textContent).toContain('원장에 쓰인 규칙이라 삭제할 수 없어요. 사용 안 함으로 바꿔 주세요');
    expect((await api.rules()).length).toBe(2);
    await click(buttonByText(host, '사용처 보기'));
    expect(host.textContent).toContain('휴가 원장');
    await click(el('휴가 원장 목록'));
    expect(host.textContent).toContain('김예시');
  });

  it('전체 사원 조회 권한이 없으면 사용처는 건수만 보여 준다', async () => {
    await mount({ rowsVisible: false });
    await click(el('근속 리프레시 휴가 사용처'));
    expect(host.textContent).toContain('1건');
    expect(host.querySelector('[aria-label="휴가 원장 목록"]')).toBeNull();
    expect(host.textContent).toContain('건수만 보여 드려요');
  });
});

describe('daysText·entrySourceLabel', () => {
  it('분수 일수를 소수로 보여 주고 원장 출처를 구분한다', () => {
    expect(daysText('11/2')).toBe('5.5');
    expect(daysText('-1')).toBe('-1');
    expect(entrySourceLabel({ entryType: 'GRANT', source: 'RULE' })).toBe('규칙 배치');
    expect(entrySourceLabel({ entryType: 'GRANT', source: 'MANUAL' })).toBe('수동 부여');
    expect(entrySourceLabel({ entryType: 'GRANT', source: 'IMPORT' })).toBe('CSV 일괄');
    expect(entrySourceLabel({ entryType: 'ADJUST', source: 'MANUAL' })).toBe('조정');
    expect(entrySourceLabel({ entryType: 'USE', source: 'LEAVE' })).toBe('사용');
    expect(entrySourceLabel({ entryType: 'EXPIRE', source: 'BATCH' })).toBe('소멸');
  });
});

describe('LeaveGrantManager 직원별 부여·잔여 탭', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount() {
    const api = createMockLeaveGrantApi();
    const summary = vi.spyOn(api, 'ledgerSummary');
    await act(async () => {
      root.render(<LeaveGrantManager api={api} codeApi={createMockAttendanceCodeApi()} toast={vi.fn()} today="2026-12-23"
        targetApi={createMockTargetRuleApi()} orgApi={createMockOrgApi()} commonCodeApi={createMockCodeApi()} />);
    });
    await flush();
    await act(async () => { buttonByText(host, '직원별 부여·잔여').click(); });
    await flush();
    await flush();
    return { api, summary };
  }

  it('직원별 부여·사용·잔여와 결재 중을 보여 주고 행을 누르면 원장 상세가 열린다', async () => {
    const { summary } = await mount();
    expect(summary).toHaveBeenLastCalledWith(expect.objectContaining({ status: 'EMPLOYED', page: 0 }));
    expect(host.textContent).toContain('김예시');
    expect(host.textContent).toContain('부여 5 · 사용 0.5 · 잔여 4.5');
    expect(host.textContent).toContain('결재 중 1');
    expect(host.textContent).toContain('부여 없음');
    expect(host.textContent).toContain('총 2명');

    await act(async () => { host.querySelector<HTMLElement>('[aria-label="김예시 원장 보기"]')!.click(); });
    await flush();
    const grants = document.querySelector('[aria-label="발생분별 잔여"]')!;
    expect(grants.textContent).toContain('2026-03-02 ~ 2027-03-01');
    expect(grants.textContent).toContain('사용 가능');
    const entries = document.querySelector('[aria-label="원장 기록"]')!;
    expect([...entries.querySelectorAll('tbody tr')].map((r) => r.textContent)).toEqual([
      expect.stringContaining('규칙 배치'), expect.stringContaining('사용'),
    ]);
  });

  it('이름·사번 검색과 재직 상태 조건으로 다시 조회한다', async () => {
    const { summary } = await mount();
    const input = host.querySelector<HTMLInputElement>('[aria-label="이름·사번 검색"]')!;
    await act(async () => { type(input, 'E0002'); });
    await act(async () => { host.querySelector<HTMLFormElement>('form[role="search"]')!.requestSubmit(); });
    await flush();
    expect(summary).toHaveBeenLastCalledWith(expect.objectContaining({ q: 'E0002', page: 0 }));
    expect(host.textContent).toContain('이예시');
    expect(host.textContent).not.toContain('김예시');

    await act(async () => { pick(host.querySelector<HTMLSelectElement>('[aria-label="재직 상태"]')!, 'RETIRED'); });
    await flush();
    expect(summary).toHaveBeenLastCalledWith(expect.objectContaining({ status: 'RETIRED' }));
    expect(host.textContent).toContain('조건에 맞는 직원이 없어요');
  });
});

describe('LeaveGrantManager 수동 부여·조정·CSV 일괄 부여(#345)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  async function mount(canWrite = true) {
    const api = createMockLeaveGrantApi();
    const toast = vi.fn();
    await act(async () => {
      root.render(<LeaveGrantManager api={api} codeApi={createMockAttendanceCodeApi()} toast={toast} today="2026-12-23" canWrite={canWrite}
        targetApi={createMockTargetRuleApi()} orgApi={createMockOrgApi()} commonCodeApi={createMockCodeApi()} />);
    });
    await flush();
    await act(async () => { buttonByText(host, '직원별 부여·잔여').click(); });
    await flush();
    await flush();
    return { api, toast };
  }
  const q = <T extends Element>(sel: string) => document.querySelector<T>(sel)!;
  const submitForm = async (label: string) => {
    await act(async () => { q<HTMLFormElement>(`form[aria-label="${label}"]`).requestSubmit(); });
    await flush();
    await flush();
  };
  async function openLedger(name: string) {
    await act(async () => { host.querySelector<HTMLElement>(`[aria-label="${name} 원장 보기"]`)!.click(); });
    await flush();
  }
  async function chooseFile(content: string) {
    const input = q<HTMLInputElement>('[aria-label="일괄 부여 파일"]');
    Object.defineProperty(input, 'files', { configurable: true, value: [new File([content], 'grants.csv', { type: 'text/csv' })] });
    await act(async () => { input.dispatchEvent(new Event('change', { bubbles: true })); });
    await act(async () => { buttonByText(document.body, '올려서 부여').click(); });
    await flush();
    await flush();
  }

  it('오른쪽 위 부여 버튼으로 직원을 찾아 부여하고 목록을 새로 읽는다. 필수 칸이 비면 막는다', async () => {
    const { api, toast } = await mount();
    const grant = vi.spyOn(api, 'grant');
    await act(async () => { buttonByText(host, '부여').click(); });
    await act(async () => { type(q('[aria-label="부여할 직원 검색"]'), '이예시'); });
    await act(async () => { buttonByText(document.body, '찾기').click(); });
    await flush();
    expect(q<HTMLSelectElement>('[aria-label="부여할 직원"]').value).toBe('2');
    await act(async () => { pick(q('[aria-label="부여할 휴가 종류"]'), 'CONDOLENCE'); });
    await act(async () => { type(q('[aria-label="부여 일수"]'), '2'); });
    await submitForm('휴가 부여');
    expect(q('[role="alert"]').textContent).toBe('시작일과 종료일을 넣어 주세요');
    expect(grant).not.toHaveBeenCalled();

    await act(async () => { type(q('[aria-label="종료일"]'), '2027-06-30'); });
    await act(async () => { type(q('[aria-label="메모"]'), '포상 휴가'); });
    await submitForm('휴가 부여');
    expect(grant).toHaveBeenCalledWith({ empId: 2, leaveTypeCode: 'CONDOLENCE', days: 2, validFrom: '2026-12-23', validTo: '2027-06-30', memo: '포상 휴가' });
    expect(toast).toHaveBeenCalledWith('이예시님에게 경조사 2일을 부여했어요');
    expect(document.querySelector('form[aria-label="휴가 부여"]')).toBeNull();
    expect(host.textContent).toContain('경조사 부여 2 · 사용 0 · 잔여 2');
  });

  it.each(['없는직원', 'E000'])('재검색 결과가 없거나 여러 명이면 이전 직원에게 부여하지 않는다 (%s)', async (query) => {
    const { api } = await mount();
    const grant = vi.spyOn(api, 'grant');
    await act(async () => { buttonByText(host, '부여').click(); });
    const search = async (keyword: string) => {
      await act(async () => { type(q('[aria-label="부여할 직원 검색"]'), keyword); });
      await act(async () => { buttonByText(document.body, '찾기').click(); });
      await flush();
    };
    await search('이예시');
    expect(q<HTMLSelectElement>('[aria-label="부여할 직원"]').value).toBe('2');
    await act(async () => { type(q('[aria-label="부여 일수"]'), '2'); });
    await act(async () => { type(q('[aria-label="종료일"]'), '2027-06-30'); });
    await search(query);
    if (query === '없는직원') expect(document.body.textContent).toContain('찾은 직원이 없어요');
    else expect(q<HTMLSelectElement>('[aria-label="부여할 직원"]').value).toBe('');
    await submitForm('휴가 부여');
    expect(q('[role="alert"]').textContent).toBe('직원을 골라 주세요');
    expect(grant).not.toHaveBeenCalled();
  });

  it('원장 상세에서 부여를 열면 직원이 미리 채워지고, 서버 오류 문구를 그대로 보여 준다', async () => {
    const { api } = await mount();
    vi.spyOn(api, 'grant').mockRejectedValueOnce(new Error('사용하지 않는 휴가 종류예요'));
    await openLedger('김예시');
    await act(async () => { q<HTMLButtonElement>('[aria-label="원장 동작"] button').click(); });
    const form = q('form[aria-label="휴가 부여"]');
    expect(form.textContent).toContain('김예시(E0001)');
    expect(form.querySelector('[aria-label="부여할 직원 검색"]')).toBeNull();
    await act(async () => { pick(q('[aria-label="부여할 휴가 종류"]'), 'CONDOLENCE'); });
    await act(async () => { type(q('[aria-label="부여 일수"]'), '1.5'); });
    await act(async () => { type(q('[aria-label="종료일"]'), '2027-12-31'); });
    await submitForm('휴가 부여');
    expect(q('[role="alert"]').textContent).toBe('사용하지 않는 휴가 종류예요');

    await submitForm('휴가 부여');
    expect(document.querySelector('form[aria-label="휴가 부여"]')).toBeNull();
    expect(q('[aria-label="원장 기록"]').textContent).toContain('수동 부여');
  });

  it('발생분 조정: 사유가 없으면 막고, 잔여보다 많이 빼면 서버 문구를 보여 주며, 저장 후 상세를 새로 읽는다', async () => {
    const { api, toast } = await mount();
    const adjust = vi.spyOn(api, 'adjust');
    await openLedger('김예시');
    await act(async () => { q<HTMLButtonElement>('[aria-label="경조사 2026-03-02 발생분 조정"]').click(); });
    await act(async () => { pick(q('[aria-label="조정 방향"]'), '-1'); });
    await act(async () => { type(q('[aria-label="조정 일수"]'), '5'); });
    await submitForm('발생분 조정');
    expect(q('[role="alert"]').textContent).toBe('조정 사유를 넣어 주세요');
    expect(adjust).not.toHaveBeenCalled();

    await act(async () => { type(q('[aria-label="조정 사유"]'), '잘못 부여'); });
    await submitForm('발생분 조정');
    expect(adjust).toHaveBeenCalledWith(10, { days: -5, memo: '잘못 부여' });
    expect(q('[role="alert"]').textContent).toBe('남은 일수(9/2일)보다 많이 줄일 수 없어요');

    await act(async () => { pick(q('[aria-label="조정 방향"]'), '1'); });
    await act(async () => { type(q('[aria-label="조정 일수"]'), '1'); });
    await submitForm('발생분 조정');
    expect(toast).toHaveBeenCalledWith('경조사 발생분을 1일 더했어요');
    expect(q('[aria-label="발생분별 잔여"]').textContent).toContain('5.5');
    expect(q('[aria-label="원장 기록"]').textContent).toContain('잘못 부여');
    expect(host.textContent).toContain('부여 6 · 사용 0.5 · 잔여 5.5');
  });

  it('CSV 일괄 부여: 틀린 행은 줄별 오류로 보여 주고, 맞으면 부여 건수를 보여 주며 목록을 새로 읽는다', async () => {
    const { toast } = await mount();
    await act(async () => { buttonByText(host, 'CSV 일괄 부여').click(); });
    await chooseFile('사번,휴가코드,일수,시작일,종료일,메모\n#E0001,CONDOLENCE,3,2027-01-01,2027-12-31,예시\nE9999,CONDOLENCE,1,2027-01-01,2027-12-31,\nE0002,CONDOLENCE,1.3,2027-01-01,2027-12-31,\n');
    const err = q('[aria-label="일괄 부여 오류"]');
    expect(err.querySelector('[role="alert"]')!.textContent).toBe('틀린 행이 2개 있어 하나도 넣지 않았어요.');
    expect([...err.querySelectorAll('li')].map((li) => li.textContent)).toEqual(['3행: 없는 사번이에요', '4행: 일수는 0.5일 단위 양수로 넣어 주세요']);

    await chooseFile('﻿사번,휴가코드,일수,시작일,종료일,메모\nE0002,CONDOLENCE,3,2027-01-01,2027-12-31,여름\n');
    expect(q('[role="status"]').textContent).toContain('부여 1건');
    expect(toast).toHaveBeenCalledWith('휴가 1건을 일괄 부여했어요');
    expect(host.textContent).toContain('경조사 부여 3 · 사용 0 · 잔여 3');
  });

  it('양식은 머리줄과 예시 주석 줄을 담고, 저장 권한이 없으면 부여·조정·CSV 버튼이 없다', async () => {
    const text = await readText(grantImportTemplate());
    expect(stripBom(text).split('\r\n').slice(0, 2)).toEqual([
      '사번,휴가코드,일수,시작일,종료일,메모', expect.stringMatching(/^#E0001,CONDOLENCE,3,2027-01-01,2027-12-31,/),
    ]);
    expect(splitImportError('첫 줄은 사번,휴가코드 이어야 해요')).toEqual({ summary: '첫 줄은 사번,휴가코드 이어야 해요', rows: [] });

    await mount(false);
    expect(buttonByText(host, '부여')).toBeUndefined();
    expect(buttonByText(host, 'CSV 일괄 부여')).toBeUndefined();
    await openLedger('김예시');
    expect(document.querySelector('[aria-label="경조사 2026-03-02 발생분 조정"]')).toBeNull();
  });
});
