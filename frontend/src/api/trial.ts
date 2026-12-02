// 무료체험 신청 (#178, docs/saas-design.md 2.2). 로그인 전 공개 화면(주소 /trial)이 쓴다.
import { call } from './http';

/** 서버 TrialForm.CONSENT_VERSION 과 같은 값. 아래 동의 안내 문구를 바꾸면 서버 값과 함께 바꾼다. */
export const TRIAL_CONSENT_VERSION = '2026-12-02';

/** 상시근로자 수 구간. 값은 서버 TrialForm.BAND_HEADCOUNT 키와 같다. */
export const HEADCOUNT_BANDS: { value: string; label: string }[] = [
  { value: '5_29', label: '5~29명' },
  { value: '30_99', label: '30~99명' },
  { value: '100_299', label: '100~299명' },
  { value: '300_999', label: '300~999명' },
  { value: '1000_PLUS', label: '1,000명 이상' },
];

/**
 * 개인정보 수집·이용 동의 안내(개인정보 보호법 제15조 제2항: 목적·항목·보유기간·동의 거부 권리와 불이익).
 * 보유기간은 서버 glassehr.trial.privacy-retention-days(기본 30일)와 같다.
 */
export const TRIAL_CONSENT = {
  purpose: '무료체험 계정 생성, 체험 이용·만료 안내, 자동 신청 등 남용 방지',
  items: '회사 이름, 담당자 이름, 이메일, 연락처, 상시근로자 수 구간, 신청한 접속 IP',
  retention: '체험 신청을 거절하거나 체험이 끝난 날부터 30일 뒤 파기(정식 계약으로 전환하면 계약 기간 동안 보관)',
  refusal: '동의하지 않을 수 있어요. 동의하지 않으면 무료체험을 신청할 수 없어요.',
} as const;

export interface TrialForm {
  companyName: string;
  contactName: string;
  email: string;
  phone: string;
  headcountBand: string;
  password: string;
  privacyConsent: boolean;
}

/** 신청 결과. 승인 전이어도 회사 코드·법인·아이디는 미리 정해져 있다. */
export interface TrialApplyResult {
  applicationId: number;
  status: 'PENDING' | 'CREATED';
  companyCode: string;
  enterCd: string;
  loginId: string;
  trialEndsAt: string | null;
}

export function applyTrial(form: TrialForm): Promise<TrialApplyResult> {
  return call('POST', '/trial-applications', { ...form, consentVersion: TRIAL_CONSENT_VERSION });
}

/** 신청서 입력 검사(서버 TrialForm.validate 와 같은 규칙). 문제가 없으면 null. */
export function validateTrialForm(f: TrialForm, passwordConfirm: string): string | null {
  if (!f.privacyConsent) return '개인정보 수집·이용에 동의해 주세요';
  const company = f.companyName.trim();
  if (!company || company.length > 100) return '회사 이름은 1~100자로 입력해 주세요';
  const contact = f.contactName.trim();
  if (!contact || contact.length > 50) return '담당자 이름은 1~50자로 입력해 주세요';
  const email = f.email.trim();
  if (email.length > 254 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) return '이메일 형식이 맞지 않아요';
  const phone = f.phone.trim();
  const digits = phone.replace(/-/g, '');
  if (!/^[0-9-]+$/.test(phone) || phone.length > 20 || digits.length < 9 || digits.length > 11) {
    return '연락처는 숫자 9~11자리로 입력해 주세요';
  }
  if (!HEADCOUNT_BANDS.some((b) => b.value === f.headcountBand)) return '상시근로자 수 구간을 골라 주세요';
  if (f.password.length < 8 || new TextEncoder().encode(f.password).length > 72) {
    return '비밀번호는 8자 이상, 72바이트(영문·숫자 72자, 한글 24자) 이하로 입력해 주세요';
  }
  if (f.password !== passwordConfirm) return '비밀번호 확인이 맞지 않아요';
  return null;
}

/** 지금 주소가 무료체험 신청 화면(/trial)인지. */
export function isTrialPath(pathname: string): boolean {
  return pathname === '/trial' || pathname === '/trial/';
}

/**
 * 체험 종료까지 남은 날(서울 기준 날짜 차이). 종료일 당일 0, 지났으면 음수. 배너 문구에 쓴다.
 * trialEndsAt 은 서버가 서울 시각(오프셋 없는 ISO)으로 보낸다.
 */
export function trialDaysLeft(trialEndsAt: string, today: string): number {
  const end = Date.parse(`${trialEndsAt.slice(0, 10)}T00:00:00Z`);
  const now = Date.parse(`${today.slice(0, 10)}T00:00:00Z`);
  return Math.round((end - now) / 86_400_000);
}
