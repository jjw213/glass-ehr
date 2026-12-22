/**
 * 로그인 화면 비밀번호 찾기 API (#257). 백엔드: PasswordResetController. 모두 로그인 없이 부른다.
 * 고객사는 로그인 화면과 같이 서브도메인·회사 코드로 서버가 정하고, 화면은 법인(enterCd)과 아이디만 보낸다.
 * 요청 응답은 계정·메일이 있든 없든 같다(존재 여부 노출 금지). 메일 주소는 가려서도 오지 않는다.
 */
import { call } from './http';

export type ResetRequestResult = 'SENT' | 'SSO_REQUIRED';

/** 새 비밀번호 규칙(링크가 유효할 때 그 법인 규칙). */
export interface ResetRule { minLength: number; maxBytes: number; text: string }

export interface PasswordResetApi {
  available(): Promise<{ enabled: boolean }>;
  request(enterCd: string, loginId: string): Promise<{ result: ResetRequestResult; message: string }>;
  rule(token: string): Promise<ResetRule>;
  confirm(token: string, newPassword: string): Promise<void>;
}

export const httpPasswordResetApi: PasswordResetApi = {
  available: () => call('GET', '/password-reset/available'),
  request: (enterCd, loginId) => call('POST', '/password-reset/request', { enterCd, loginId }),
  rule: (token) => call('GET', `/password-reset/rule?token=${encodeURIComponent(token)}`),
  confirm: (token, newPassword) => call('POST', '/password-reset/confirm', { token, newPassword }),
};

/** 발송 기능이 꺼졌을 때(SMTP 미설정) 안내. */
export const RESET_DISABLED_MESSAGE = '비밀번호 찾기를 쓸 수 없어요. 회사 관리자에게 비밀번호 초기화를 요청해 주세요.';

/** 메일 링크 주소(/reset-password?token=…). */
export function isResetPasswordPath(pathname: string): boolean {
  return pathname === '/reset-password' || pathname === '/reset-password/';
}

/** 화면에서 먼저 거르는 검사(아이디와 같은지 등은 서버가 판단). 문제 없으면 null */
export function checkResetPassword(rule: ResetRule, next: string, confirm: string): string | null {
  if (!next) return '새 비밀번호를 입력해 주세요';
  if ([...next].length < rule.minLength) return `새 비밀번호는 ${rule.minLength}자 이상이어야 해요`;
  if (new TextEncoder().encode(next).length > rule.maxBytes) return '새 비밀번호가 너무 길어요';
  if (next !== confirm) return '새 비밀번호 확인이 맞지 않아요';
  return null;
}
