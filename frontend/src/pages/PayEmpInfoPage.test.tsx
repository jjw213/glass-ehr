import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockPayEmpInfoApi, validateSave, type PayEmpInfoApi } from '../api/payEmpInfo';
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
    await act(async () => { root.render(<PayEmpInfoManager api={api} toast={toast} />); });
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

  it('상세에서 새 임금 기간을 넣고, 겹치면 서버 문구를 보여 준다', async () => {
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
    expect(again.textContent).toContain('겹쳐요');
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
