import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createMockSocialInsuranceApi, totalRate, validateAccident, validateOverride, type AccidentSave } from '../api/socialInsurance';
import { overviewApi, type OverviewRow } from '../api/insuranceOverview';
import { navGroupsFor } from '../nav';
import { SocialInsuranceManager } from './SocialInsurancePage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

/** 4대보험 관리(2026-12-27). 요율·업종은 모두 가상 값. */
const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const button = (host: ParentNode, text: string) => [...host.querySelectorAll('button')].find((b) => b.textContent?.trim() === text)!;
function setValue(el: HTMLInputElement | HTMLSelectElement, value: string) {
  const proto = el instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(el instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}
const field = (root: ParentNode, label: string) =>
  [...root.querySelectorAll('label.field')].find((l) => l.querySelector('.field__label')?.textContent?.startsWith(label))!
    .querySelector('input, select') as HTMLInputElement;

const save = (p: Partial<AccidentSave> = {}): AccidentSave => ({
  siteCode: 'S02', industryCode: '', industryName: '가상 공장', industryRate: '12.5', commuteRate: '0.6',
  effectiveFrom: '2026-01-01', effectiveTo: '', memo: '', ...p,
});

describe('4대보험 관리 메뉴·검사', () => {
  it('PAYROLL_CLOSE 권한이 있을 때만 급여관리 아래에 보인다', () => {
    const items = (perms: string[]) => navGroupsFor('ADMIN', perms).find((g) => g.module.id === 'payroll')?.items.map((n) => n.id) ?? [];
    expect(items(['PAYROLL_CLOSE'])).toContain('socialInsurance');
    expect(items(['EMP_WRITE'])).not.toContain('socialInsurance');
  });
  it('요율은 천분율 0~1000 미만·소수 넷째 자리, 기간 순서를 검사한다', () => {
    expect(validateAccident(save())).toBeNull();
    expect(validateAccident(save({ industryRate: '1000' }))).toContain('천분율');
    expect(validateAccident(save({ industryRate: '1.23456' }))).toContain('천분율');
    expect(validateAccident(save({ commuteRate: '-1' }))).toContain('출퇴근');
    expect(validateAccident(save({ industryName: ' ' }))).toContain('사업종류 이름');
    expect(validateAccident(save({ effectiveTo: '2025-12-31' }))).toContain('종료일');
    expect(totalRate({ industryRate: 7.1, commuteRate: 0.2 })).toBe(7.3);
  });
});

describe('4대보험 관리 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

  it('통합 현황 필터와 내려받기 대상, 상세의 같은 달 차수별 공제와 환급을 구분한다', async () => {
    const row: OverviewRow = { member: { empId: 1, empNo: 'X01', empName: '예시갑', siteCode: 'A', siteName: '가상본사' },
      deptId: 5, deptName: '가상팀', insurance: 'HEALTH', status: 'ACQUIRED', eventDate: '2026-01-01', leaveStatus: 'ACTIVE' };
    const premium = { month: '2026-02', runId: 3, runSeq: 1, runName: '정기', stage: 'PAID', insurance: 'HEALTH',
      employee: 1200, settlement: -300, employer: 1500 } as const;
    vi.spyOn(overviewApi, 'list').mockResolvedValue([row, { ...row, insurance: 'EMPLOYMENT', status: 'LOST', leaveStatus: null }]);
    vi.spyOn(overviewApi, 'detail').mockResolvedValue({ qualifications: [], leaves: [],
      premiums: [premium, { ...premium, runId: 4, runSeq: 2, runName: '추가', stage: 'CONFIRMED', employee: 200, settlement: 0 }] });
    const download = vi.spyOn(overviewApi, 'exportRows').mockResolvedValue();
    try {
      await act(async () => { root.render(<SocialInsuranceManager api={createMockSocialInsuranceApi()} toast={vi.fn()}
        canWrite={false} canDelete={false} today="2026-02-28" />); });
      await act(async () => { button(host, '통합 현황').click(); });
      const table = host.querySelector('[aria-label="보험 통합 현황"]')!;
      expect(table.querySelectorAll('tbody tr')).toHaveLength(2);
      for (const [name, value] of [['사업장', 'A'], ['부서', '5'], ['사원', 'x01'], ['상태', 'ACTIVE'], ['보험', 'HEALTH']]) {
        await act(async () => setValue(field(host, name), value));
      }
      expect(table.querySelectorAll('tbody tr')).toHaveLength(1);
      expect(table.textContent).toContain('납입고지 유예');
      await act(async () => { button(host, '현황 내려받기').click(); });
      expect(download).toHaveBeenCalledWith('2026-02-28', [row]);
      await act(async () => { button(host, '상세').click(); });
      await act(async () => { button(document, '월별 공제').click(); });
      const rows = document.querySelectorAll('table[aria-label="월별 공제"] tbody tr');
      expect(rows).toHaveLength(2);
      expect(rows[0].textContent).toContain('1차 정기 (지급)');
      expect(rows[0].textContent).toContain('1,200원-300원1,500원');
      expect(rows[1].textContent).toContain('2차 추가 (확정)');
    } finally { vi.restoreAllMocks(); }
  });

  it('요율 탭: 보험별 값과 그날 값 없는 항목, 고용안정 구간 미설정을 보여 준다', async () => {
    await act(async () => { root.render(<SocialInsuranceManager api={createMockSocialInsuranceApi()} toast={vi.fn()} canWrite canDelete today="2026-06-01" />); });
    await flush();
    const table = host.querySelector('[aria-label="4대보험 요율"]')!;
    expect(table.textContent).toContain('국민연금');
    expect(table.textContent).toContain('4.75%');
    expect(table.textContent).toContain('6,370,000원');
    expect(table.textContent).toContain('그날 값 없음');
    expect(host.querySelector('[aria-label="고용안정 구간"]')!.textContent).toContain('아직 안 골랐어요');
  });

  it('회사 임시 기준값: 출처 메모 필수, 그날 값 없는 항목을 채우고 회사 임시로 표시, 겹침 거부·삭제', async () => {
    const ok = { itemCode: 'EMPLOYMENT_PREMIUM_TRUNC_UNIT', value: '10', effectiveFrom: '2026-01-01', effectiveTo: '', memo: '공단 안내' };
    for (const itemCode of ['national_pension_base_min', 'NATIONAL_PENSION_BASE_MAX']) {
      expect(validateOverride({ ...ok, itemCode, value: '410000.5' })).toContain('원 단위 정수');
      expect(validateOverride({ ...ok, itemCode, value: '410000.00' })).toBeNull();
    }
    expect(validateOverride(ok)).toBeNull();
    const days = { ...ok, itemCode: 'employment_loss_lookback_days' };
    expect(validateOverride({ ...days, value: '0.5' })).toContain('정수');
    expect(validateOverride({ ...days, value: '1.000000' })).toBeNull();
    expect(validateOverride({ ...ok, itemCode: 'HEALTH_EMPLOYEE_RATE', value: '0.5' })).toBeNull();
    expect(validateOverride({ ...ok, value: '0.00' })).toContain('0보다');
    expect(validateOverride({ ...ok, itemCode: 'HEALTH_EMPLOYEE_RATE', value: '0' })).toBeNull();
    expect(validateOverride({ ...ok, memo: ' ' })).toContain('출처 메모');
    expect(validateOverride({ ...ok, itemCode: 'BASE_PAY' })).toContain('항목 코드');
    expect(validateOverride({ ...ok, value: '-1' })).toContain('0 이상');
    expect(validateOverride({ ...ok, effectiveTo: '2025-12-31' })).toContain('종료일');

    const toast = vi.fn();
    await act(async () => { root.render(<SocialInsuranceManager api={createMockSocialInsuranceApi()} toast={toast} canWrite canDelete today="2026-06-01" />); });
    await flush();
    await act(async () => { button(host, '임시 기준값 추가').click(); });
    const form = document.querySelector('form[aria-label="회사 임시 기준값"]')!;
    expect((field(form, '항목') as unknown as HTMLSelectElement).value).toBe('EMPLOYMENT_PREMIUM_TRUNC_UNIT');
    await act(async () => { setValue(field(form, '값'), '10'); });
    await act(async () => { button(form, '저장').click(); });
    await flush();
    expect(form.textContent).toContain('출처 메모');
    await act(async () => { setValue(field(form, '출처 메모'), '공단 안내(예시)'); });
    await act(async () => { button(form, '저장').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('회사 임시 기준값을 저장했어요');
    const table = host.querySelector('[aria-label="4대보험 요율"]')!;
    expect(table.textContent).toContain('회사 임시');
    expect(table.textContent).not.toContain('그날 값 없음');
    const rows = () => [...host.querySelectorAll('[aria-label="회사 임시 기준값 목록"] tbody tr')];
    expect(rows()).toHaveLength(1);
    expect(rows()[0].textContent).toContain('고용보험료 끝수 버림 단위');

    await act(async () => { button(host, '임시 기준값 추가').click(); });
    const again = document.querySelector('form[aria-label="회사 임시 기준값"]')!;
    await act(async () => {
      setValue(field(again, '항목') as unknown as HTMLSelectElement, 'EMPLOYMENT_PREMIUM_TRUNC_UNIT');
      setValue(field(again, '값'), '100');
      setValue(field(again, '출처 메모'), '중복');
    });
    await act(async () => { button(again, '저장').click(); });
    await flush();
    expect(again.textContent).toContain('기간이 겹치는');
    await act(async () => { button(again, '닫기').click(); });

    await act(async () => { button(rows()[0], '삭제').click(); });
    await act(async () => { button(document.body, '삭제하기').click(); });
    await flush();
    expect(rows()).toHaveLength(0);
    expect(host.querySelector('[aria-label="4대보험 요율"]')!.textContent).toContain('그날 값 없음');
  });

  it('산재보험료율 탭: 사업장별 현재 요율, 추가·겹침 거부·삭제', async () => {
    const toast = vi.fn();
    await act(async () => { root.render(<SocialInsuranceManager api={createMockSocialInsuranceApi()} toast={toast} canWrite canDelete today="2026-06-01" />); });
    await flush();
    await act(async () => { button(host, '산재보험료율').click(); });
    await flush();
    const current = host.querySelector('[aria-label="사업장별 현재 요율"]')!;
    expect(current.textContent).toContain('7.6‰');
    expect(current.textContent).toContain('오늘 요율 없음');

    await act(async () => { button(host, '요율 추가').click(); });
    const form = document.querySelector('form[aria-label="산재보험료율"]')!;
    await act(async () => {
      setValue(field(form, '사업장') as unknown as HTMLSelectElement, 'S01');
      setValue(field(form, '사업종류 이름'), '가상 업종 2');
      setValue(field(form, '사업종류 요율'), '8');
    });
    await act(async () => { button(form, '저장').click(); });
    await flush();
    expect(form.textContent).toContain('기간이 겹치는');

    await act(async () => { setValue(field(form, '사업장') as unknown as HTMLSelectElement, 'S02'); });
    await act(async () => { button(form, '저장').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('산재보험료율을 저장했어요');
    expect(host.querySelector('[aria-label="사업장별 현재 요율"]')!.textContent).not.toContain('오늘 요율 없음');
    const rows = () => [...host.querySelectorAll('[aria-label="산재보험료율 목록"] tbody tr')];
    expect(rows()).toHaveLength(2);

    await act(async () => { button(rows()[0], '삭제').click(); });
    await act(async () => { button(document.body, '삭제하기').click(); });
    await flush();
    expect(rows()).toHaveLength(1);
  });

  it('보수월액·고지 금액 탭: 공제 방식, 귀속월 합계·사원별, 업로드 창, 이 달 지우기', async () => {
    const toast = vi.fn();
    await act(async () => { root.render(<SocialInsuranceManager api={createMockSocialInsuranceApi()} toast={toast} canWrite canDelete today="2026-12-15" />); });
    await flush();
    await act(async () => { button(host, '보수월액·고지 금액').click(); });
    await flush();
    expect(host.querySelector('[aria-label="공제 방식"]')!.textContent).toContain('신고 기준 금액으로 계산');
    const totals = host.querySelector('[aria-label="고지 금액 합계"]')!;
    expect(totals.textContent).toContain('국민연금');
    expect(totals.textContent).toContain('2명');
    expect(totals.textContent).toContain('290,000원');
    expect(host.querySelector('[aria-label="사원별 고지 금액"]')!.querySelectorAll('tbody tr')).toHaveLength(3);

    await act(async () => { button(host, '보수월액 파일 올리기').click(); });
    expect(document.body.textContent).toContain('보수월액 일괄 업로드');
    await act(async () => { button(document.body, '닫기').click(); });

    await act(async () => { button(host, '이 달 지우기').click(); });
    await act(async () => { button(document.body, '지우기').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('2026-12 고지 금액 3건을 지웠어요');
    expect(host.textContent).toContain('2026-12 고지 금액이 없어요');
  });

  it('발생월별 정산 회차와 잔액을 조회하고 읽기 전용 계정에 업로드를 숨긴다', async () => {
    const api = createMockSocialInsuranceApi();
    vi.spyOn(api, 'adjustments').mockResolvedValue([{ id: 1, ref: 'TEST-1', kind: 'ANNUAL',
      empId: 2, name: '가상사원', empNo: 'TEST', insurance: 'HEALTH', payer: 'EMPLOYEE',
      start: '2025-01-01', end: '2025-12-31', amount: 3200, plan: '2026-04:N2000|2026-05:1200',
      month: '202604', runId: 5, installment: 1, applied: 2000, included: 2000, balance: 1200 }]);
    await act(async () => { root.render(<SocialInsuranceManager api={api} toast={vi.fn()} canWrite={false} canDelete={false} today="2026-04-15" />); });
    await act(async () => { button(host, '추징·환급').click(); });
    expect(api.adjustments).toHaveBeenCalledWith('2026-04');
    expect(host.textContent).toContain('2026-04 #5');
    expect(host.textContent).toContain('1/2');
    expect(host.querySelector('[data-label="반영 후 잔액"]')?.textContent).toBe('1,200원');
    expect(button(host, '정산 파일 올리기')).toBeUndefined();
  });

  it('귀속월을 바꾸면 조회 중과 실패 후에 이전 내역과 삭제 버튼을 숨긴다', async () => {
    const api = createMockSocialInsuranceApi();
    await act(async () => { root.render(<SocialInsuranceManager api={api} toast={vi.fn()} canWrite canDelete today="2026-12-15" />); });
    await act(async () => { button(host, '보수월액·고지 금액').click(); });
    expect(button(host, '이 달 지우기')).toBeDefined();
    let fail!: (error: Error) => void;
    vi.spyOn(api, 'notices').mockImplementationOnce(() => new Promise((_, reject) => { fail = reject; }));
    await act(async () => { host.querySelector<HTMLButtonElement>('[aria-label="월 목록 열기"]')!.click(); });
    await act(async () => { button(document.body, '11월').click(); });
    const checkHidden = () => {
      expect(host.querySelector('[aria-label="고지 금액 합계"]')).toBeNull();
      expect(host.querySelector('[aria-label="사원별 고지 금액"]')).toBeNull();
      expect(button(host, '이 달 지우기')).toBeUndefined();
    };
    checkHidden();
    await act(async () => { fail(new Error('조회 실패')); });
    expect(host.querySelector('[role="alert"]')).not.toBeNull();
    checkHidden();
  });

  it.each(['day', 'night'])('390px %s 사원별 대사에서 사업장·누락 필터로 내려받고 처리 기록만 저장한다', async (theme) => {
    host.className = 'theme ' + theme;
    host.style.width = '390px';
    const api = createMockSocialInsuranceApi();
    const [row] = await api.details('2026-12', 'HEALTH');
    const download = vi.spyOn(api, 'exportDetails').mockResolvedValue();
    const saveReview = vi.spyOn(api, 'review');
    api.details = async () => [row, { ...row, member: { ...row.member, empId: 2, siteCode: 'S02', siteName: '가상 지점' },
      missingNotice: false, noticeEmployee: 0, noticeEmployer: 0, settlement: 1200, direct: true, changed: true }];
    await act(async () => { root.render(<SocialInsuranceManager api={api} toast={vi.fn()} canWrite canDelete today="2026-12-15" />); });
    await act(async () => { button(host, '예수금').click(); });
    await act(async () => { host.querySelector<HTMLButtonElement>('[aria-label="건강보험 사원별 상세"]')!.click(); });
    const table = host.querySelector('.table-wrap table.table--scroll')!;
    expect(table.textContent).toContain('미등록');
    expect(table.textContent).toContain('고지 변경 확인');
    expect(table.querySelectorAll('tbody tr')[1].querySelectorAll('td')[4].textContent).toBe('0원');
    await act(async () => setValue(field(host, '사업장'), 'S02'));
    expect(table.querySelectorAll('tbody tr')).toHaveLength(1);
    await act(async () => { button(host, '정산 내역').click(); });
    expect(host.textContent).toContain('1,200원');
    await act(async () => setValue(field(host, '사업장'), ''));
    await act(async () => setValue(field(host, '대사 결과'), 'notice'));
    await act(async () => { button(host, '대사 내역 내려받기').click(); });
    expect(download).toHaveBeenCalledWith('2026-12', 'HEALTH', [1]);
    await act(async () => { button(host, '처리 기록').click(); });
    await act(async () => setValue(field(document, '처리 상태'), 'DONE'));
    await act(async () => setValue(field(document, '처리 메모'), '예시 확인'));
    await act(async () => { button(document, '처리 기록 저장').click(); });
    expect(saveReview).toHaveBeenCalledWith('2026-12', 'HEALTH', { empId: 1, status: 'DONE', memo: '예시 확인' });
    expect(host.textContent).toContain('예시 확인');
    await act(async () => { button(host, '예수금으로 돌아가기').click(); });
    expect(host.querySelector('table[aria-label="예수금"]')).toBeTruthy();
  });

  it('예수금 월 변경 후 조회 중이거나 실패하면 이전 입력과 저장 버튼을 숨긴다', async () => {
    const api = createMockSocialInsuranceApi();
    const saveRemits = vi.spyOn(api, 'saveRemits');
    await act(async () => { root.render(<SocialInsuranceManager api={api} toast={vi.fn()} canWrite canDelete today="2026-12-15" />); });
    await act(async () => { button(host, '예수금').click(); });
    await act(async () => { setValue(field(host, '귀속월'), '2026-11'); });
    let fail!: (error: Error) => void;
    vi.spyOn(api, 'ledger').mockImplementationOnce(() => new Promise((_, reject) => { fail = reject; }));
    await act(async () => { setValue(host.querySelector<HTMLInputElement>('[aria-label="건강보험 고지 총액"]')!, '500'); });
    await act(async () => { setValue(field(host, '귀속월'), '2026-10'); });
    expect(host.querySelector('[aria-label="건강보험 고지 총액"]')).toBeNull();
    expect(button(host, '고지 총액 저장')).toBeUndefined();
    await act(async () => { fail(new Error('조회 실패')); });
    expect(host.querySelector('[role="alert"]')).toBeTruthy();
    expect(button(host, '고지 총액 저장')).toBeUndefined();
    expect(saveRemits).not.toHaveBeenCalled();
  });

  it('급여 집계가 전혀 없어도 보험별 고지 총액을 신규 저장한다', async () => {
    const api = createMockSocialInsuranceApi();
    vi.spyOn(api, 'ledger').mockResolvedValue({ month: '2026-12', rows: [], runs: [], costCenters: [] });
    const saveRemits = vi.spyOn(api, 'saveRemits');
    await act(async () => { root.render(<SocialInsuranceManager api={api} toast={vi.fn()} canWrite canDelete today="2026-12-15" />); });
    await act(async () => { button(host, '예수금').click(); });
    expect(host.querySelectorAll('[aria-label$=" 고지 총액"]')).toHaveLength(5);
    await act(async () => { setValue(host.querySelector<HTMLInputElement>('[aria-label="건강보험 고지 총액"]')!, '500'); });
    await act(async () => { button(host, '고지 총액 저장').click(); });
    expect(saveRemits).toHaveBeenCalledWith('2026-12', [{ insurance: 'HEALTH', noticeTotal: 500, memo: null }]);
  });

  it('예수금 탭: 합계·포함 차수·고지 총액 저장 후 차액과 코스트센터별', async () => {
    const toast = vi.fn();
    await act(async () => { root.render(<SocialInsuranceManager api={createMockSocialInsuranceApi()} toast={toast} canWrite canDelete today="2026-12-15" />); });
    await flush();
    await act(async () => { button(host, '예수금').click(); });
    await flush();
    const table = () => host.querySelector('[aria-label="예수금"]')!;
    expect(table().textContent).toContain('340,000원');
    expect(host.querySelector('[aria-label="포함 급여 차수"]')!.textContent).toContain('2026-12 정기급여(예시)');
    const input = host.querySelector<HTMLInputElement>('[aria-label="건강보험 고지 총액"]')!;
    await act(async () => { setValue(input, '350000'); });
    await act(async () => { button(host, '고지 총액 저장').click(); });
    await flush();
    expect(toast).toHaveBeenCalledWith('2026-12 공단 고지 총액을 저장했어요');
    expect(table().textContent).toContain('-10,000원');
    expect(host.querySelector('[aria-label="코스트센터별 예수금"]')!.textContent).toContain('미지정');
  });

  it('쓰기 권한이 없으면 추가·수정·삭제 버튼이 없다', async () => {
    await act(async () => { root.render(<SocialInsuranceManager api={createMockSocialInsuranceApi()} toast={vi.fn()} canWrite={false} canDelete={false} today="2026-06-01" />); });
    await flush();
    await act(async () => { button(host, '산재보험료율').click(); });
    await flush();
    expect(button(host, '요율 추가')).toBeUndefined();
    expect(button(host, '수정')).toBeUndefined();
  });
});
