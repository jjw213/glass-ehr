/**
 * 내 비밀번호 변경 API (#255). 백엔드: MyPasswordController.
 * 계정·법인은 세션에서 정한다. 지원 전환 중에는 둘 다 403 이고, 화면은 메뉴를 숨긴다.
 */
import { call } from './http';

/** available: 이 세션에서 바꿀 수 있는지(SSO 강제 고객사의 일반 사용자는 false). minLength: 법인 최소 길이 */
export interface MyPasswordRule { available: boolean; minLength: number; maxBytes: number; text: string }

export interface MyPasswordApi {
  rule(): Promise<MyPasswordRule>;
  change(currentPassword: string, newPassword: string): Promise<void>;
}

export const httpMyPasswordApi: MyPasswordApi = {
  rule: () => call('GET', '/me/password'),
  change: (currentPassword, newPassword) => call('POST', '/me/password', { currentPassword, newPassword }),
};

/** 화면에서 먼저 거르는 검사(서버가 최종 판단: 아이디·현재 비밀번호와 같은지 등). 문제 없으면 null */
export function checkNewPassword(rule: MyPasswordRule, current: string, next: string, confirm: string): string | null {
  if (!current) return '현재 비밀번호를 입력해 주세요';
  if (!next) return '새 비밀번호를 입력해 주세요';
  if ([...next].length < rule.minLength) return `새 비밀번호는 ${rule.minLength}자 이상이어야 해요`;
  if (new TextEncoder().encode(next).length > rule.maxBytes) return '새 비밀번호가 너무 길어요';
  if (next === current) return '현재 비밀번호와 다른 비밀번호를 입력해 주세요';
  if (next !== confirm) return '새 비밀번호 확인이 맞지 않아요';
  return null;
}
