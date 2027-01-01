import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockPayItemApi, itemsForMonth, limitText, validatePayItem, type PayItemSave } from '../api/payItems';
import { createMockPayrollInputApi } from '../api/payrollInputs';
import { createMockBonusRuleApi, validateBonusRule } from '../api/bonusRules';
import { createMockLeaveRateApi, validateLeaveRate } from '../api/leaveRates';
import { createMockEmployeeSearchApi } from '../api/employeeSearch';
import { navGroupsFor } from '../nav';
import { PayItemManager } from './PayItemsPage';
import { PayrollInputLedger } from './PayrollInputsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #297 급여항목 관리 화면. 항목·날짜는 모두 가짜 값(2099년). */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)!;
function setValue(el: HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : el instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}
const field = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector('input, select, textarea') as HTMLInputElement;
const rows = (host: HTMLElement) => [...host.querySelectorAll('[aria-label="급여항목 목록"] tbody tr')];

const save = (p: Partial<PayItemSave> = {}): PayItemSave => ({
  itemCode: 'MEAL_PAY', itemName: '식대', itemKind: 'PAY', taxType: 'TAXABLE', nontaxKind: null, insurance: false, ordinaryWage: false,
  averageWage: false, use: true, effectiveFrom: '2099-01-01', effectiveTo: null,
  calcMethod: 'INPUT', formula: null, premiumKind: null, prorate: false, payDuringLeave: false, ...p,
});

describe('급여항목 메뉴·검사', () => {
  it('PAYROLL_CLOSE 권한이 있을 때만 급여관리 아래에 보인다', () => {
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id) ?? [];
    expect(items(['PAYROLL_CLOSE'])).toContain('payItems');
    expect(items(['EMP_WRITE'])).not.toContain('payItems');
  });
  it('기본값은 과세, 비과세는 종류 필수, 공제는 과세 구분·포함 여부 없음, 기간 순서', () => {
    expect(validatePayItem(save(), true)).toBeNull();
    expect(validatePayItem(save({ itemCode: 'meal' }), true)).toContain('항목 코드');
    expect(validatePayItem(save({ itemCode: 'meal' }), false)).toBeNull();
    expect(validatePayItem(save({ taxType: 'NONTAX' }), true)).toContain('비과세 종류');
    expect(validatePayItem(save({ itemKind: 'DEDUCT', insurance: true }), true)).toContain('공제 항목');
    expect(validatePayItem(save({ effectiveTo: '2098-12-31' }), true)).toContain('종료일');
    expect(validatePayItem(save({ itemName: ' ' }), true)).toContain('이름');
  });
  it('계산 방식 검사(#417): 공제는 원장 금액·계산식만, 계산식·가산수당 필수 칸, 가산수당은 통상임금 제외·일할 안 함', () => {
    expect(validatePayItem(save({ calcMethod: 'WAGE', prorate: true }), true)).toBeNull();
    expect(validatePayItem(save({ itemKind: 'DEDUCT', calcMethod: 'FIXED' }), true)).toContain('공제 항목');
    // 공제는 원장 금액 또는 계산식(비율 공제, 2026-12-28)
    expect(validatePayItem(save({ itemKind: 'DEDUCT', calcMethod: 'FORMULA', formula: 'floor(ITEM_BASE_PAY * 0.01, 0)' }), true)).toBeNull();
    expect(validatePayItem(save({ calcMethod: 'FORMULA', formula: ' ' }), true)).toContain('계산식');
    expect(validatePayItem(save({ calcMethod: 'PREMIUM' }), true)).toContain('가산수당');
    expect(validatePayItem(save({ calcMethod: 'PREMIUM', premiumKind: 'OVERTIME_MIN', ordinaryWage: true }), true)).toContain('통상임금');
    expect(validatePayItem(save({ calcMethod: 'PREMIUM', premiumKind: 'OVERTIME_MIN', prorate: true }), true)).toContain('일할');
    expect(validatePayItem(save({ calcMethod: 'PREMIUM', premiumKind: 'NIGHT_MIN' }), true)).toBeNull();
  });
  it('귀속월 말일에 적용되는 사용 중인 버전만 원장 항목으로 쓴다', () => {
    const v = [
      { ...save({ effectiveTo: '2099-03-30' }), payItemId: 1 },
      { ...save({ effectiveFrom: '2099-03-31' }), payItemId: 2 },
      { ...save({ itemCode: 'OFF', use: false }), payItemId: 3 },
    ];
    expect(itemsForMonth(v, '2099-03').map((i) => i.payItemId)).toEqual([2]);
    expect(itemsForMonth(v, '2099-02').map((i) => i.payItemId)).toEqual([1]);
  });
  it('비과세 한도 표시: 한도 없음·미등록·월/연 금액', () => {
    const k = { kindCode: 'K', kindName: 'k', legalBasis: 'b', limitPeriod: 'MONTH' as const, limitItemCode: 'L', limitWon: 200000, limitMissing: false };
    expect(limitText(k)).toBe('월 200,000원');
    expect(limitText({ ...k, limitPeriod: 'YEAR' })).toBe('연 200,000원');
    expect(limitText({ ...k, limitWon: null, limitMissing: true })).toBe('한도 미등록');
    expect(limitText({ ...k, limitItemCode: null, limitPeriod: null, limitWon: null })).toBe('한도 없음');
  });
});

describe('PayItemManager', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('최저임금 점검 항목은 대상 조건만 저장하고 개별 명단과 사원 예외를 숨긴다', async () => {
    const api = createMockPayItemApi();
    act(() => root.render(<PayItemManager api={api} toast={vi.fn()} />));
    await flush();
    await act(async () => button(rows(host)[0], '조건·예외').click());
    await flush();
    const dialog = document.querySelector('[role="dialog"]')!;
    expect(button(dialog, '사원 예외')).toBeUndefined();
    act(() => button(dialog, '대상 조건').click());
    expect(dialog.textContent).not.toContain('항상 제외');
    act(() => {
      setValue(field(dialog, '종료일'), '2099-12-31');
      setValue(field(dialog, '사유'), '예시 조건');
    });
    await act(async () => button(dialog, '저장').click());
    await flush();
    expect(await api.history(1)).toMatchObject([{ rule: { kind: 'INCLUDE', reason: '예시 조건', end: '2099-12-31' } }]);
  });

  it.each(['day', 'night'])('390px %s 조건·예외 이력에 금액을 표시하고 취소 기록을 남긴다', async (theme) => {
    host.className = 'theme ' + theme;
    host.style.width = '390px';
    const api = createMockPayItemApi();
    await api.addRule(2, { kind: 'AMOUNT', empId: 1, target: null, amount: 12345,
      start: '2099-01-01', end: '2099-01-31', reason: '예시 금액' });
    act(() => root.render(<PayItemManager api={api} toast={vi.fn()} />));
    await flush();
    await act(async () => button(rows(host)[1], '조건·예외').click());
    await flush();
    const dialog = document.querySelector('[role="dialog"]')!;
    expect(dialog.textContent).toContain('12,345원');
    expect(dialog.textContent).toContain('예시 금액');
    act(() => button(dialog, '등록 취소').click());
    await act(async () => button(dialog, '등록 취소 확정').click());
    await flush();
    expect(dialog.textContent).toContain('취소 2099-01-01');
    expect(button(dialog, '등록 취소')).toBeUndefined();
    act(() => button(dialog, '사원 예외').click());
    act(() => setValue(field(dialog, '적용 방식'), 'AMOUNT'));
    expect(field(dialog, '지정 금액').type).not.toBe('number');
    await act(async () => button(dialog, '저장').click());
    expect(dialog.querySelector('[role="alert"]')?.textContent).toContain('사유');
  });

  it('새 항목은 과세로 등록되고, 같은 코드의 겹치는 기간은 서버 오류를 보여 준다', async () => {
    const api = createMockPayItemApi();
    const toast = vi.fn();
    act(() => root.render(<PayItemManager api={api} toast={toast} asOf="2099-03-01" />));
    await flush();
    expect(rows(host)).toHaveLength(2);
    act(() => button(host, '신규 등록').click());
    const dlg = document.querySelector('[aria-label="급여항목 저장"]')!;
    expect((field(dlg, '과세 구분') as unknown as HTMLSelectElement).value).toBe('TAXABLE');
    act(() => { setValue(field(dlg, '항목 코드'), 'meal_pay'); setValue(field(dlg, '항목 이름'), '식대'); setValue(field(dlg, '적용 시작일'), '2099-01-01'); });
    await act(async () => { button(dlg, '저장').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('저장했어요');
    const created = (await api.list()).find((i) => i.itemCode === 'MEAL_PAY')!;
    expect(created).toMatchObject({ taxType: 'TAXABLE', nontaxKind: null });

    // 같은 코드의 새 기간이 기존 기간과 겹치면 409 문구
    const row = rows(host).find((r) => r.textContent?.includes('MEAL_PAY'))!;
    act(() => button(row, '새 기간').click());
    const dlg2 = document.querySelector('[aria-label="급여항목 저장"]')!;
    expect(field(dlg2, '항목 코드').disabled).toBe(true);
    act(() => setValue(field(dlg2, '적용 시작일'), '2099-06-01'));
    await act(async () => { button(dlg2, '저장').click(); });
    await flush();
    expect(dlg2.querySelector('[role="alert"]')?.textContent).toContain('겹쳐요');
  });

  it('비과세를 고르면 종류를 골라야 저장된다', async () => {
    const api = createMockPayItemApi();
    act(() => root.render(<PayItemManager api={api} toast={vi.fn()} asOf="2099-03-01" />));
    await flush();
    act(() => button(host, '신규 등록').click());
    const dlg = document.querySelector('[aria-label="급여항목 저장"]')!;
    act(() => { setValue(field(dlg, '항목 코드'), 'TUITION'); setValue(field(dlg, '항목 이름'), '본인 학자금'); });
    act(() => setValue(field(dlg, '과세 구분'), 'NONTAX'));
    await act(async () => { button(dlg, '저장').click(); });
    expect(dlg.querySelector('[role="alert"]')?.textContent).toContain('비과세 종류');
    act(() => setValue(field(dlg, '비과세 종류'), 'DEMO_NONTAX'));
    await act(async () => { button(dlg, '저장').click(); });
    await flush();
    expect((await api.list()).find((i) => i.itemCode === 'TUITION')).toMatchObject({ taxType: 'NONTAX', nontaxKind: 'DEMO_NONTAX' });
  });

  it('고정 수당은 휴직 중 지급이 기본 꺼짐이고 켜면 저장된다', async () => {
    const api = createMockPayItemApi();
    act(() => root.render(<PayItemManager api={api} toast={vi.fn()} asOf="2099-03-01" />));
    await flush();
    act(() => button(host, '신규 등록').click());
    const dlg = document.querySelector('[aria-label="급여항목 저장"]')!;
    act(() => {
      setValue(field(dlg, '항목 코드'), 'TEAM');
      setValue(field(dlg, '항목 이름'), '직책수당');
      setValue(field(dlg, '적용 시작일'), '2099-01-01');
      setValue(field(dlg, '계산 방식'), 'FIXED');
    });
    const toggle = dlg.querySelector<HTMLButtonElement>('[aria-label="휴직 중 지급"]')!;
    expect(toggle.getAttribute('aria-checked')).toBe('false');
    act(() => toggle.click());
    await act(async () => { button(dlg, '저장').click(); });
    await flush();
    expect((await api.list()).find((i) => i.itemCode === 'TEAM')?.payDuringLeave).toBe(true);
  });

  it('권한이 없으면 신규·수정·삭제 버튼이 없다', async () => {
    act(() => root.render(<PayItemManager api={createMockPayItemApi()} toast={vi.fn()} canWrite={false} canDelete={false} />));
    await flush();
    expect(button(host, '신규 등록')).toBeUndefined();
    expect(button(host, '삭제')).toBeUndefined();
  });

  it('급여 입력 원장 수기 입력에서 급여항목을 금액 항목으로 고를 수 있다', async () => {
    const inputs = createMockPayrollInputApi();
    const manual = vi.spyOn(inputs, 'manual');
    const empSearch = createMockEmployeeSearchApi([{
      empId: 1, empNo: 'F1', name: '가짜사원1', currentDeptId: null, jobGradeCode: null,
      jobTitleCode: null, employmentTypeCode: 'REGULAR', hireDate: '2099-01-01', retireDate: null,
    }], {});
    act(() => root.render(<PayrollInputLedger api={inputs} toast={vi.fn()} initialMonth="2099-03" payItems={createMockPayItemApi()}
      employeeSearchApi={empSearch} />));
    await flush();
    act(() => button(host, '수기 입력').click());
    const dlg = document.querySelector('[aria-label="수기 입력"]')!;
    expect([...(field(dlg, '항목') as unknown as HTMLSelectElement).options].map((o) => o.value)).toContain('BASE_PAY');
    // 사원 칸: 사원 선택 부품(#393)에서 사번으로 찾아 고른다.
    const find = dlg.querySelector<HTMLInputElement>('input[aria-label="사원 사원 찾기"]')!;
    await act(async () => { find.focus(); setValue(find, 'F1'); });
    await act(async () => { await new Promise((r) => setTimeout(r, 300)); });
    const pick = [...dlg.querySelectorAll('.emp-picker__row')].find((l) => l.textContent?.includes('가짜사원1(F1)'))!;
    await act(async () => pick.querySelector('input')!.click());
    act(() => {
      setValue(field(dlg, '항목'), 'BASE_PAY');
      setValue(field(dlg, '금액'), '100000'); setValue(field(dlg, '근거') as HTMLInputElement, '누락분');
    });
    await act(async () => { button(dlg, '넣기').click(); });
    await flush();
    expect(manual).toHaveBeenCalledWith(expect.objectContaining({ itemCode: 'BASE_PAY', value: 100000 }));
  });
});

describe('상여 규칙 탭(2026-12-27)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('검사: 항목·이름·지급률·지급월·기간', () => {
    const ok = { itemCode: 'BONUS', ruleName: '정기상여', ratePct: 100, payMonths: [1, 7], effectiveFrom: '2099-01-01', effectiveTo: null, use: true, memo: null };
    expect(validateBonusRule(ok)).toBeNull();
    expect(validateBonusRule({ ...ok, itemCode: '' })).toContain('급여항목');
    expect(validateBonusRule({ ...ok, ruleName: ' ' })).toContain('이름');
    expect(validateBonusRule({ ...ok, ratePct: 0 })).toContain('지급률');
    expect(validateBonusRule({ ...ok, ratePct: 1.00001 })).toContain('지급률');
    expect(validateBonusRule({ ...ok, payMonths: [] })).toContain('지급월');
    expect(validateBonusRule({ ...ok, effectiveTo: '2098-12-31' })).toContain('종료일');
  });

  it('원장 금액 지급 항목에 지급월·지급률을 정해 저장하고, 겹치는 규칙은 서버 오류를 보인다', async () => {
    const api = createMockPayItemApi();
    await api.create(save({ itemCode: 'BONUS', itemName: '상여' }));
    const bonusApi = createMockBonusRuleApi();
    const toast = vi.fn();
    act(() => root.render(<PayItemManager api={api} bonusApi={bonusApi} toast={toast} asOf="2099-03-01" />));
    await flush();
    act(() => button(host, '상여 규칙').click());
    await flush();
    expect(host.textContent).toContain('등록된 상여 규칙이 없어요');
    act(() => button(host, '규칙 추가').click());
    const dlg = document.querySelector('[aria-label="상여 규칙 저장"]')!;
    // 원장 금액 지급 항목만(기본급 WAGE·공제 제외)
    expect([...(field(dlg, '급여항목') as unknown as HTMLSelectElement).options].map((o) => o.value)).toEqual(['BONUS']);
    act(() => { setValue(field(dlg, '규칙 이름'), '정기상여'); setValue(field(dlg, '지급률'), '50'); });
    act(() => { button(dlg, '7월').click(); button(dlg, '1월').click(); });
    await act(async () => { button(dlg, '저장').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('상여 규칙을 저장했어요');
    expect(host.querySelector('[aria-label="상여 규칙"]')!.textContent).toContain('1월, 7월');
    expect((await bonusApi.list())[0]).toMatchObject({ itemCode: 'BONUS', ratePct: 50, payMonths: [1, 7] });

    act(() => button(host, '규칙 추가').click());
    const dlg2 = document.querySelector('[aria-label="상여 규칙 저장"]')!;
    act(() => { setValue(field(dlg2, '규칙 이름'), '추가상여'); button(dlg2, '7월').click(); });
    await act(async () => { button(dlg2, '저장').click(); });
    await flush();
    expect(dlg2.querySelector('[role="alert"]')?.textContent).toContain('겹치는');
  });
});

describe('휴직 지급률 탭(#571)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('검사: 유형·항목·지급률 0~100 소수 둘째 자리·기간', () => {
    const ok = { leaveTypeCode: 'SICK', itemCode: 'BASE_PAY', ratePct: 50, effectiveFrom: '2099-01-01', effectiveTo: null, memo: null };
    expect(validateLeaveRate(ok)).toBeNull();
    expect(validateLeaveRate({ ...ok, ratePct: 0 })).toBeNull();
    expect(validateLeaveRate({ ...ok, ratePct: 100 })).toBeNull();
    expect(validateLeaveRate({ ...ok, leaveTypeCode: '' })).toContain('휴직 유형');
    expect(validateLeaveRate({ ...ok, itemCode: '' })).toContain('급여항목');
    expect(validateLeaveRate({ ...ok, ratePct: 100.01 })).toContain('지급률');
    expect(validateLeaveRate({ ...ok, ratePct: -1 })).toContain('지급률');
    expect(validateLeaveRate({ ...ok, ratePct: 12.345 })).toContain('지급률');
    expect(validateLeaveRate({ ...ok, effectiveTo: '2098-12-31' })).toContain('종료일');
  });

  it('월 금액 지급 항목만 골라 저장하고, 같은 유형·항목의 겹치는 기간은 서버 오류를 보인다', async () => {
    const api = createMockPayItemApi();
    await api.create(save({ itemCode: 'BONUS', itemName: '상여' }));
    const leaveApi = createMockLeaveRateApi();
    const toast = vi.fn();
    act(() => root.render(<PayItemManager api={api} leaveRateApi={leaveApi} toast={toast} asOf="2099-03-01" />));
    await flush();
    act(() => button(host, '휴직 지급률').click());
    await flush();
    expect(host.textContent).toContain('등록된 휴직 지급률이 없어요');
    act(() => button(host, '지급률 추가').click());
    const dlg = document.querySelector('[aria-label="휴직 지급률 저장"]')!;
    const codes = [...(field(dlg, '급여항목') as unknown as HTMLSelectElement).options].map((o) => o.value);
    expect(codes.length).toBeGreaterThan(0);
    expect(codes).not.toContain('BONUS'); // 원장 금액(INPUT) 제외
    act(() => { setValue(field(dlg, '지급률'), '50'); setValue(field(dlg, '적용 시작일'), '2099-01-01'); });
    await act(async () => { button(dlg, '저장').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('휴직 지급률을 저장했어요');
    expect(host.querySelector('[aria-label="휴직 지급률"]')!.textContent).toContain('질병휴직');
    expect((await leaveApi.list()).rules[0]).toMatchObject({ leaveTypeCode: 'SICK', itemCode: codes[0], ratePct: 50 });

    act(() => button(host, '지급률 추가').click());
    const dlg2 = document.querySelector('[aria-label="휴직 지급률 저장"]')!;
    act(() => { setValue(field(dlg2, '지급률'), '101'); });
    await act(async () => { button(dlg2, '저장').click(); });
    expect(dlg2.querySelector('[role="alert"]')?.textContent).toContain('0~100%');
    act(() => { setValue(field(dlg2, '지급률'), '30'); setValue(field(dlg2, '적용 시작일'), '2099-06-01'); });
    await act(async () => { button(dlg2, '저장').click(); });
    await flush();
    expect(dlg2.querySelector('[role="alert"]')?.textContent).toContain('겹치는');
    // 육아휴직은 법정 휴직 안내
    act(() => setValue(field(dlg2, '휴직 유형') as unknown as HTMLSelectElement, 'PARENTAL'));
    expect(dlg2.textContent).toContain('회사가 추가로 주는');
  });

  it('쓰기 권한이 없으면 추가 버튼이 없다', async () => {
    act(() => root.render(<PayItemManager api={createMockPayItemApi()} leaveRateApi={createMockLeaveRateApi()} toast={vi.fn()}
      canWrite={false} canDelete={false} asOf="2099-03-01" />));
    await flush();
    act(() => button(host, '휴직 지급률').click());
    await flush();
    expect(button(host, '지급률 추가')).toBeUndefined();
  });
});

describe('계산식 공제(2026-12-28)', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });

  it('공제 항목도 계산식을 골라 저장한다', async () => {
    const api = createMockPayItemApi();
    act(() => root.render(<PayItemManager api={api} toast={vi.fn()} asOf="2099-03-01" />));
    await flush();
    act(() => button(host, '신규 등록').click());
    const dlg = document.querySelector('[aria-label="급여항목 저장"]')!;
    act(() => { setValue(field(dlg, '항목 코드'), 'UNION_PCT'); setValue(field(dlg, '항목 이름'), '노조회비'); setValue(field(dlg, '적용 시작일'), '2099-01-01'); });
    act(() => setValue(field(dlg, '지급/공제') as unknown as HTMLSelectElement, 'DEDUCT'));
    act(() => setValue(dlg.querySelector('[aria-label="공제 계산 방식"]') as HTMLSelectElement, 'FORMULA'));
    act(() => setValue(field(dlg, '계산식'), 'floor(ITEM_BASE_PAY * 0.01, 0)'));
    await act(async () => { button(dlg, '저장').click(); });
    await flush();
    expect((await api.list()).find((i) => i.itemCode === 'UNION_PCT')).toMatchObject({ itemKind: 'DEDUCT', calcMethod: 'FORMULA', formula: 'floor(ITEM_BASE_PAY * 0.01, 0)' });
  });
});
