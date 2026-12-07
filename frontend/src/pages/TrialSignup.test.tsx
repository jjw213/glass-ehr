// 무료체험 신청 화면 (#178)
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../api/types';
import { isTrialPath, trialDaysLeft, validateTrialForm, type TrialForm } from '../api/trial';
import { TrialSignup } from './TrialSignup';
import { TrialBanner } from '../components/layout/AppShell';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });

function type(el: HTMLInputElement | HTMLSelectElement, value: string) {
  const isSelect = el instanceof HTMLSelectElement;
  const proto = isSelect ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(el, value);
  el.dispatchEvent(new Event(isSelect ? 'change' : 'input', { bubbles: true }));
}

const OK: TrialForm = {
  companyName: '체험회사(예시)', contactName: '홍길동(예시)', email: 'trial@example.com', phone: '010-0000-0000',
  headcountBand: '30_99', password: 'trial-pass-1', privacyConsent: true,
};

describe('무료체험 입력 검사·주소·남은 날', () => {
  it('동의·형식·구간·비밀번호를 검사한다', () => {
    expect(validateTrialForm(OK, OK.password)).toBeNull();
    expect(validateTrialForm({ ...OK, privacyConsent: false }, OK.password)).toContain('동의');
    expect(validateTrialForm({ ...OK, companyName: '  ' }, OK.password)).toContain('회사 이름');
    expect(validateTrialForm({ ...OK, email: 'a@b' }, OK.password)).toContain('이메일');
    expect(validateTrialForm({ ...OK, phone: '010-12' }, OK.password)).toContain('연락처');
    expect(validateTrialForm({ ...OK, headcountBand: '1_4' }, OK.password)).toContain('구간');
    expect(validateTrialForm({ ...OK, headcountBand: '5_29' }, OK.password)).toContain('구간');
    expect(validateTrialForm({ ...OK, password: 'short' }, 'short')).toContain('8자');
    expect(validateTrialForm(OK, 'different')).toContain('확인');
  });

  it('/trial 만 신청 화면이다', () => {
    expect(isTrialPath('/trial')).toBe(true);
    expect(isTrialPath('/trial/')).toBe(true);
    expect(isTrialPath('/trials')).toBe(false);
  });

  it('남은 날은 서울 날짜 차이(월말·윤년 경계)', () => {
    expect(trialDaysLeft('2028-03-01T23:59:59', '2028-02-28')).toBe(2);
    expect(trialDaysLeft('2026-12-31T23:59:59', '2026-12-31')).toBe(0);
    expect(trialDaysLeft('2026-12-01T23:59:59', '2026-12-02')).toBe(-1);
  });
});

describe('TrialSignup·TrialBanner', () => {
  let host: HTMLDivElement;
  let root: Root;
  beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
  afterEach(() => { act(() => root.unmount()); host.remove(); });
  const q = <T extends Element>(sel: string) => host.querySelector<T>(sel)!;

  async function fill(f: TrialForm, confirm: string) {
    await act(async () => {
      type(q<HTMLInputElement>('[aria-label="회사 이름"]'), f.companyName);
      type(q<HTMLInputElement>('[aria-label="담당자 이름"]'), f.contactName);
      type(q<HTMLInputElement>('[aria-label="이메일"]'), f.email);
      type(q<HTMLInputElement>('[aria-label="연락처"]'), f.phone);
      type(q<HTMLSelectElement>('[aria-label="상시근로자 수"]'), f.headcountBand);
      type(q<HTMLInputElement>('[aria-label="비밀번호"]'), f.password);
      type(q<HTMLInputElement>('[aria-label="비밀번호 확인"]'), confirm);
    });
  }

  it('수집 항목·목적·보유기간을 보이고, 동의 없이는 보내지 않으며, 승인 대기 결과를 보인다', async () => {
    const apply = vi.fn(async () => ({
      applicationId: 3, status: 'PENDING' as const, companyCode: 'trial-abc123', enterCd: 'TR0003', loginId: 'admin',
      trialEndsAt: null,
    }));
    await act(async () => { root.render(<TrialSignup apply={apply} />); });
    const notice = q('[aria-label="개인정보 수집·이용 안내"]').textContent!;
    expect(notice).toContain('수집 항목');
    expect(notice).toContain('이용 목적');
    expect(notice).toContain('보유 기간');

    await fill(OK, OK.password);
    await act(async () => { q<HTMLFormElement>('form').requestSubmit(); });
    expect(q('[role="alert"]').textContent).toContain('동의');
    expect(apply).not.toHaveBeenCalled();

    await act(async () => { q<HTMLInputElement>('[aria-label="개인정보 수집·이용 동의"]').click(); });
    await act(async () => { q<HTMLFormElement>('form').requestSubmit(); });
    await flush();
    expect(apply).toHaveBeenCalledWith(OK);
    const done = q('[aria-label="무료체험 신청 완료"]').textContent!;
    expect(done).toContain('trial-abc123');
    expect(done).toContain('운영자가 확인한 뒤');
  });

  it('서버 거부(중복 이메일·횟수 제한)는 메시지를 보인다', async () => {
    const apply = vi.fn(async () => { throw new ApiError(409, '이미 무료체험을 신청한 이메일이에요'); });
    await act(async () => { root.render(<TrialSignup apply={apply} />); });
    await fill(OK, OK.password);
    await act(async () => { q<HTMLInputElement>('[aria-label="개인정보 수집·이용 동의"]').click(); });
    await act(async () => { q<HTMLFormElement>('form').requestSubmit(); });
    await flush();
    expect(q('[role="alert"]').textContent).toContain('이미 무료체험');
  });

  it('체험 배너: 체험이 아니면 없고, 7일 이내는 강조, 1일 전은 내일 종료', async () => {
    await act(async () => { root.render(<TrialBanner trialEndsAt={null} />); });
    expect(host.textContent).toBe('');
    await act(async () => { root.render(<TrialBanner trialEndsAt="2026-12-16T23:59:59" today="2026-12-02" />); });
    expect(q('[aria-label="무료체험 안내"]').getAttribute('role')).toBe('status');
    await act(async () => { root.render(<TrialBanner trialEndsAt="2026-12-16T23:59:59" today="2026-12-09" />); });
    expect(q('[aria-label="무료체험 안내"]').textContent).toContain('7일 남음');
    expect(q('[aria-label="무료체험 안내"]').getAttribute('role')).toBe('alert');
    await act(async () => { root.render(<TrialBanner trialEndsAt="2026-12-16T23:59:59" today="2026-12-15" />); });
    expect(q('[aria-label="무료체험 안내"]').textContent).toContain('내일 종료');
  });
});
