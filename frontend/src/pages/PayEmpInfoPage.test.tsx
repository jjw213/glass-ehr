import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockPayEmpInfoApi, validateSave, type PayEmpInfoApi } from '../api/payEmpInfo';
import { createMockPaySalaryTableApi } from '../api/paySalaryTables';
import { createMockPaySalaryRaiseApi } from '../api/paySalaryRaise';
import { navGroupsFor } from '../nav';
import { PayEmpInfoManager } from './PayEmpInfoPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** #415 사원 급여 정보 화면. 사원·금액·계좌번호는 모두 가짜 값(2099년). */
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
const rows = (host: HTMLElement, label: string) => [...host.querySelectorAll(`[aria-label="${label}"] tbody tr`)];

describe('사원 급여 정보 메뉴·검사', () => {
  it('PAYROLL_CLOSE 권한이 있을 때만 급여관리 아래에 보인다', () => {
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id) ?? [];
    expect(items(['PAYROLL_CLOSE'])).toContain('payEmpInfo');
    expect(items(['EMP_WRITE'])).not.toContain('payEmpInfo');
  });
  it('저장 전 형식 검사', () => {
    const p = { effectiveFrom: '2099-01-01', effectiveTo: null };
    expect(validateSave('wages', { ...p, wageType: 'MONTHLY', amount: 1, reason: null, sourceRef: null })).toBeNull();
    expect(validateSave('wages', { ...p, wageType: 'MONTHLY', amount: 1.5, reason: null, sourceRef: null })).toContain('원 단위');
    expect(validateSave('accounts', { ...p, bankCode: 'BANK_A', accountNo: '12-ab', holderName: '예시' })).toContain('계좌번호');
    expect(validateSave('tax-families', { ...p, familyCount: 1, childCount: 0, withholdingRatio: 0 })).toContain('원천징수');
    expect(validateSave('tax-families', { effectiveFrom: '2099-02-01', effectiveTo: '2099-01-01', familyCount: 1, childCount: 0, withholdingRatio: null }))
      .toContain('종료일');
  });
});

describe('사원 급여 정보 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: PayEmpInfoApi;
  const toast = vi.fn();

  beforeEach(() => {
    host = document.createElement('div');
    document.body.appendChild(host);
    root = createRoot(host);
    api = createMockPayEmpInfoApi();
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; toast.mockReset(); vi.useRealTimers(); });

  async function render() {
    await act(async () => { root.render(<PayEmpInfoManager api={api} salaryApi={createMockPaySalaryTableApi()} raiseApi={createMockPaySalaryRaiseApi()} toast={toast} />); });
    await flush();
    await act(async () => { setValue(field(host, '기준일'), '2099-06-01'); });
    await flush();
  }

  it('목록은 가린 계좌만 보이고, 정보가 빠진 사원만 볼 수 있다', async () => {
    await render();
    expect(rows(host, '사원 급여 정보 목록')).toHaveLength(2);
    expect(host.textContent).toContain('*******0000');
    expect(host.textContent).not.toContain('00000000000');
    await act(async () => { button(host, '정보가 빠진 사원만').click(); });
    await flush();
    const r = rows(host, '사원 급여 정보 목록');
    expect(r).toHaveLength(1);
    expect(r[0].textContent).toContain('예시사원02');
    expect(r[0].textContent).toContain('임금');
  });

  it('상세에서 새 임금 기간을 넣으면 앞 기간은 새 시작일 전날로 끝나고, 시작이 같으면 서버 문구를 보여 준다', async () => {
    await render();
    await act(async () => { button(rows(host, '사원 급여 정보 목록')[1] as HTMLElement, '상세').click(); });
    await flush();
    await act(async () => { button(host, '새 적용 기간').click(); });
    const form = document.querySelector('form[aria-label="급여 정보 저장"]')!;
    await act(async () => { setValue(field(form, '금액'), '1'); setValue(field(form, '적용 시작일'), '2099-01-01'); });
    await act(async () => { (form as HTMLFormElement).requestSubmit(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('저장했어요');
    expect(rows(host, '임금 이력')).toHaveLength(1);

    await act(async () => { button(host, '새 적용 기간').click(); });
    const again = document.querySelector('form[aria-label="급여 정보 저장"]')!;
    await act(async () => { setValue(field(again, '금액'), '2'); setValue(field(again, '적용 시작일'), '2099-03-01'); });
    await act(async () => { (again as HTMLFormElement).requestSubmit(); });
    await flush();
    expect(rows(host, '임금 이력')).toHaveLength(2);
    expect(host.textContent).toContain('2099-02-28');

    await act(async () => { button(host, '새 적용 기간').click(); });
    const same = document.querySelector('form[aria-label="급여 정보 저장"]')!;
    await act(async () => { setValue(field(same, '금액'), '3'); setValue(field(same, '적용 시작일'), '2099-03-01'); });
    await act(async () => { (same as HTMLFormElement).requestSubmit(); });
    await flush();
    expect(same.textContent).toContain('겹쳐요');
  });

  it('기존 임금 이력의 종료일을 넣어 끝낸 뒤 다음 기간을 넣을 수 있다', async () => {
    await render();
    await act(async () => { button(rows(host, '사원 급여 정보 목록')[0] as HTMLElement, '상세').click(); });
    await flush();
    await act(async () => { button(rows(host, '임금 이력')[0] as HTMLElement, '종료일').click(); });
    const end = document.querySelector('form[aria-label="적용 종료일 저장"]') as HTMLFormElement;
    await act(async () => { setValue(field(end, '적용 종료일'), '2098-12-31'); });
    await act(async () => { end.requestSubmit(); });
    await flush();
    expect(end.textContent).toContain('시작일과 같거나 뒤');
    await act(async () => { setValue(field(end, '적용 종료일'), '2099-05-31'); });
    await act(async () => { end.requestSubmit(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('종료일을 저장했어요');
    expect(rows(host, '임금 이력')[0].textContent).toContain('2099-01-01 ~ 2099-05-31');

    await act(async () => { button(host, '새 적용 기간').click(); });
    const form = document.querySelector('form[aria-label="급여 정보 저장"]') as HTMLFormElement;
    await act(async () => { setValue(field(form, '금액'), '2'); setValue(field(form, '적용 시작일'), '2099-06-01'); });
    await act(async () => { form.requestSubmit(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('저장했어요');
    expect(rows(host, '임금 이력')).toHaveLength(2);
  });

  it('외국인 단일세율 탭에서 정기 급여 신청을 넣으면 앞 신청은 새 시작일 전날로 끝난다(#570)', async () => {
    expect(validateSave('foreign-flats', { effectiveFrom: '2099-01-01', effectiveTo: null, payKind: 'REGULAR', firstWorkDate: '', reentryWorkDate: null, appliedOn: '2099-01-01' }))
      .toContain('최초 근로일');
    expect(validateSave('foreign-flats', { effectiveFrom: '2099-01-01', effectiveTo: null, payKind: 'REGULAR', firstWorkDate: '2099-02-01', reentryWorkDate: null, appliedOn: '2099-01-01' }))
      .toContain('같거나 뒤');
    expect(validateSave('foreign-flats', { effectiveFrom: '2026-01-01', effectiveTo: null, payKind: 'REGULAR', firstWorkDate: '2000-01-01', reentryWorkDate: '2026-07-01', appliedOn: '2026-01-01' }))
      .toContain('재입국 근무일');
    expect(validateSave('foreign-flats', { effectiveFrom: '2026-01-01', effectiveTo: null, payKind: 'REGULAR', firstWorkDate: '2000-01-01', reentryWorkDate: '2015-03-01', appliedOn: '2026-01-01' }))
      .toBeNull();
    await render();
    await act(async () => { button(rows(host, '사원 급여 정보 목록')[0] as HTMLElement, '상세').click(); });
    await flush();
    await act(async () => { button(host, '외국인 단일세율').click(); });
    expect(host.textContent).toContain('조세특례제한법 제18조의2');
    for (const from of ['2099-01-01', '2099-04-01']) {
      await act(async () => { button(host, '새 적용 기간').click(); });
      const form = document.querySelector('form[aria-label="급여 정보 저장"]') as HTMLFormElement;
      await act(async () => {
        setValue(field(form, '국내 최초 근로일'), '2099-01-01'); setValue(field(form, '적용 시작일'), from);
      });
      await act(async () => { form.requestSubmit(); });
      await flush();
    }
    const r = rows(host, '단일세율 신청 이력');
    expect(r).toHaveLength(2);
    expect(r[0].textContent).toContain('2099-01-01 ~ 2099-03-31');
    expect(r[1].textContent).toContain('정기 급여');

    await act(async () => { button(r[1] as HTMLElement, '종료일').click(); });
    const end = document.querySelector('form[aria-label="적용 종료일 저장"]') as HTMLFormElement;
    await act(async () => { setValue(field(end, '포기신청서 제출일'), '2099-06-15'); });
    expect(field(end, '적용 종료일').value).toBe('2099-12-31');
    expect(field(end, '적용 종료일').disabled).toBe(true);
    await act(async () => { end.requestSubmit(); });
    await flush();
    const updated = rows(host, '단일세율 신청 이력')[1];
    expect(updated.textContent).toContain('2099-06-15');
    expect(updated.textContent).toContain('2099-04-01 ~ 2099-12-31');
  });

  it('계좌 종료일 수정은 계좌번호를 다시 받지 않고 그대로 둔다', async () => {
    await api.update('accounts', 4, { bankCode: 'BANK_A', accountNo: '', holderName: '예시사원01', effectiveFrom: '2099-01-01', effectiveTo: '2099-05-31' });
    const d = await api.detail(1, '2099-06-01');
    expect(d.accounts[0]).toMatchObject({ accountNoMasked: '*******0000', effectiveTo: '2099-05-31' });
    expect((await api.reveal(4, '확인 사유')).accountNo).toBe('00000000000');
  });

  it('계좌 원문은 사유를 적어야 열리고 30초 뒤 다시 가린다', async () => {
    await render();
    await act(async () => { button(rows(host, '사원 급여 정보 목록')[0] as HTMLElement, '상세').click(); });
    await flush();
    await act(async () => { button(host, '계좌').click(); });
    vi.useFakeTimers();
    await act(async () => { button(host, '원문 보기').click(); });
    const dialog = document.querySelector('textarea[aria-label="열람 사유"]')!.closest('form')!;
    expect(button(dialog, '원문 보기').disabled).toBe(true);
    await act(async () => { setValue(dialog.querySelector('textarea')!, '급여 이체 확인'); });
    await act(async () => { dialog.requestSubmit(); });
    await act(async () => { await Promise.resolve(); await Promise.resolve(); });
    expect(rows(host, '지급 계좌 이력')[0].textContent).toContain('00000000000');
    await act(async () => { vi.advanceTimersByTime(30_000); });
    expect(rows(host, '지급 계좌 이력')[0].textContent).not.toContain('00000000000');
  });
});
