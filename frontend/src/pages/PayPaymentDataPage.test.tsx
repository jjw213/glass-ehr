import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { payPaymentDataApiAt, validateMap, type PayPaymentDataApi, type PayerMap, type PayerMapSave, type PaymentView } from '../api/payPaymentData';
import { navGroupsFor, optionOff } from '../nav';
import { PayPaymentDataManager } from './PayPaymentDataPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 원천세·간이지급 공통 지급 자료(#554). 사업장·지급자·사업자등록번호·금액은 모두 가상 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim().endsWith(text))!;

const save = (p: Partial<PayerMapSave> = {}): PayerMapSave => ({
  siteCode: 'S01', payerName: '가상 주식회사', payerBizNo: '000-00-00000', submitterName: '가상 주식회사', submitterBizNo: '0000000000',
  taxPlace: '가상시 가상구', basis: '본점', effectiveFrom: '2026-01-01', effectiveTo: '', ...p,
});
const total = { siteCode: null, siteName: null, count: 2, empCount: 2, gross: 5_000_000, nontax: 200_000, taxable: 4_800_000, incomeTax: 100_000, localTax: 10_000, taxUnknown: 1 };
const view: PaymentView = {
  basis: 'PAY_MONTH', fromMonth: '2026-12', toMonth: '2026-12', siteCode: null, blocked: true,
  total, siteTotals: [{ ...total, siteCode: 'S01', siteName: '가상 본사' }],
  errors: [{ kind: 'MISSING_CONFIRM', runId: 9, runName: '12월 상여', payMonth: '2026-12', payDate: null, message: '확정본이 없어요.' }],
  reviews: [],
  rows: [
    { runId: 1, confirmNo: 2, runKind: 'REGULAR', runName: '12월 정기', calcMode: 'INTERNAL', stage: 'PAID', empId: 11, empNo: 'E001', empName: '가상일',
      siteCode: 'S01', siteName: '가상 본사', payMonth: '2026-12', payDate: '2026-12-25', paidDate: '2026-12-25', withholdDate: '2026-12-25', deemedDate: null,
      incomeKind: 'EARNED', gross: 3_000_000, nontax: 200_000, taxable: 2_800_000, incomeTax: 100_000, localTax: 10_000, mapId: 1, payerName: '가상 주식회사',
      payerBizNo: '0000000000', submitterName: '가상 주식회사', submitterBizNo: '0000000000', taxPlace: '가상시', reviews: [], error: null },
    { runId: 1, confirmNo: 2, runKind: 'REGULAR', runName: '12월 정기', calcMode: 'INTERNAL', stage: 'PAID', empId: 12, empNo: 'E002', empName: '가상이',
      siteCode: 'S01', siteName: '가상 본사', payMonth: '2026-12', payDate: '2026-12-25', paidDate: '2026-12-25', withholdDate: '2026-12-25', deemedDate: null,
      incomeKind: 'EARNED', gross: 2_000_000, nontax: 0, taxable: 2_000_000, incomeTax: null, localTax: null, mapId: null, payerName: null,
      payerBizNo: null, submitterName: null, submitterBizNo: null, taxPlace: null, reviews: ['세액을 확인해야 해요.'], error: '지급자 매핑이 없어요(S01).' },
  ],
};
const map: PayerMap = { mapId: 1, siteName: '가상 본사', ...save(), payerBizNo: '0000000000', effectiveTo: null };

function mockApi(): PayPaymentDataApi {
  return {
    payments: vi.fn(async () => view),
    maps: vi.fn(async () => [map]),
    sites: vi.fn(async () => [{ siteCode: 'S01', siteName: '가상 본사' }, { siteCode: 'S02', siteName: '가상 지사' }]),
    createMap: vi.fn(async () => [map]),
    updateMap: vi.fn(async () => [map]),
    deleteMap: vi.fn(async () => []),
  };
}

describe('원천세·간이지급 HTTP 경로', () => {
  afterEach(() => vi.unstubAllGlobals());

  it.each(['/withholding-tax', '/simple-pay-stmt'] as const)('%s 요청에 /api를 한 번만 붙인다', async (base) => {
    const request = vi.fn<typeof fetch>(async () => new Response('[]'));
    vi.stubGlobal('fetch', request);
    const api = payPaymentDataApiAt(base);
    await api.payments({ basis: 'PAY_MONTH', from: '2026-12', to: '2026-12' });
    await api.maps();
    await api.sites();
    await api.createMap(save());
    await api.updateMap(1, save());
    await api.deleteMap(1);

    expect(request.mock.calls.map(([url, init]) => [init?.method, url])).toEqual([
      ['GET', `/api${base}/payments?basis=PAY_MONTH&from=2026-12&to=2026-12`],
      ['GET', `/api${base}/payer-maps`],
      ['GET', `/api${base}/payer-maps/sites`],
      ['POST', `/api${base}/payer-maps`],
      ['PUT', `/api${base}/payer-maps/1`],
      ['DELETE', `/api${base}/payer-maps/1`],
    ]);
  });
});

describe('원천세·간이지급 메뉴·검사', () => {
  it('각각 다른 하위 옵션과 PAYROLL_CLOSE 가 있어야 급여관리 아래에 보인다', () => {
    const items = (perms: string[], options?: string[]) =>
      navGroupsFor('ADMIN', perms, undefined, undefined, undefined, undefined, options).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id) ?? [];
    expect(items(['PAYROLL_CLOSE'], ['payroll.withholding_tax'])).toContain('withholdingTax');
    expect(items(['PAYROLL_CLOSE'], ['payroll.withholding_tax'])).not.toContain('simplePayStmt');
    expect(items(['PAYROLL_CLOSE'], ['payroll.simple_pay_stmt'])).toContain('simplePayStmt');
    expect(items(['PAYROLL_CLOSE'], [])).not.toContain('withholdingTax');
    expect(items(['EMP_WRITE'], ['payroll.withholding_tax'])).not.toContain('withholdingTax');
    expect(optionOff('withholdingTax', [])).toBe(true);
    expect(optionOff('simplePayStmt', ['payroll.simple_pay_stmt'])).toBe(false);
    expect(optionOff('withholdingTax', ['payroll.withholding_tax'], ['attendance'])).toBe(true);
  });
  it('매핑은 사업자등록번호 10자리·필수값·기간 순서를 검사한다', () => {
    expect(validateMap(save())).toBeNull();
    expect(validateMap(save({ payerBizNo: '123' }))).toContain('지급자 사업자등록번호');
    expect(validateMap(save({ submitterBizNo: 'abcdefghij' }))).toContain('제출자 사업자등록번호');
    expect(validateMap(save({ taxPlace: ' ' }))).toContain('납세지');
    expect(validateMap(save({ basis: '' }))).toContain('근거');
    expect(validateMap(save({ effectiveTo: '2025-12-31' }))).toContain('종료일');
  });
});

describe('원천세·간이지급 지급 자료 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('지급 건·합계·오류를 보이고 세액 미확인을 0으로 채우지 않으며 급여대장으로 이동한다', async () => {
    const api = mockApi();
    const onLedger = vi.fn();
    act(() => root.render(<PayPaymentDataManager title="원천세 신고" api={api} toast={() => {}} onLedger={onLedger} canWrite canDelete today="2026-12-31" />));
    await flush();
    expect(api.payments).toHaveBeenCalledWith({ basis: 'PAY_MONTH', from: '2026-12', to: '2026-12', siteCode: undefined });
    const rows = host.querySelector('table[aria-label="지급 건"]')!;
    expect(rows.querySelectorAll('tbody tr')).toHaveLength(2);
    expect(rows.textContent).toContain('3,000,000원');
    expect(rows.textContent).toContain('확인 필요');
    expect(rows.textContent).toContain('지급자 매핑이 없어요');
    expect(host.querySelector('table[aria-label="사업장별 합계"]')!.textContent).toContain('미확인 1건');
    expect(host.querySelector('[aria-label="확인할 차수"]')!.textContent).toContain('확정본이 없어요');
    expect(host.textContent).toContain('마감할 수 없어요');
    act(() => button(host, '급여대장 열기').click());
    expect(onLedger).toHaveBeenCalled();
  });

  it('지급자 매핑 탭: 오늘 매핑이 없는 사업장을 알리고 새 매핑을 저장한다', async () => {
    const api = mockApi();
    act(() => root.render(<PayPaymentDataManager title="간이지급명세서" api={api} toast={() => {}} onLedger={() => {}} canWrite canDelete today="2026-12-31" />));
    await flush();
    act(() => button(host, '지급자 매핑').click());
    await flush();
    expect(host.querySelector('table[aria-label="지급자 매핑 목록"]')!.textContent).toContain('가상 주식회사');
    expect(host.querySelector('[aria-label="매핑이 없는 사업장"]')!.textContent).toContain('가상 지사');
    act(() => button(host, '매핑 추가').click());
    const form = document.querySelector('form[aria-label="지급자 매핑"]') as HTMLFormElement;
    expect((form.querySelector('select') as HTMLSelectElement).value).toBe('S02');
    act(() => form.requestSubmit());
    await flush();
    expect(api.createMap).not.toHaveBeenCalled();
    expect(form.textContent).toContain('지급자(원천징수의무자) 이름');
  });

  it('쓰기 권한이 없으면 매핑 추가·수정·삭제 버튼이 없다', async () => {
    const api = mockApi();
    act(() => root.render(<PayPaymentDataManager title="원천세 신고" api={api} toast={() => {}} onLedger={() => {}} canWrite={false} canDelete={false} today="2026-12-31" />));
    await flush();
    act(() => button(host, '지급자 매핑').click());
    await flush();
    expect(button(host, '매핑 추가')).toBeUndefined();
    expect(button(host, '수정')).toBeUndefined();
    expect(button(host, '삭제')).toBeUndefined();
  });
});
