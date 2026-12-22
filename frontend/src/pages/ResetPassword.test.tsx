// 비밀번호 재설정 화면(#257): 토큰 화면 → 규칙 검증 → 바꾸면 로그인 화면으로, 무효 링크 안내
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { checkResetPassword, isResetPasswordPath, type PasswordResetApi, type ResetRule } from '../api/passwordReset';
import { ApiError } from '../api/types';
import { ResetPassword } from './ResetPassword';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const RULE: ResetRule = { minLength: 10, maxBytes: 72, text: '비밀번호는 10자 이상, 72바이트 이하' };
const TOKEN = 'A'.repeat(43);

describe('비밀번호 재설정 화면', () => {
  let host: HTMLDivElement;
  let root: Root;
  let api: { [K in keyof PasswordResetApi]: ReturnType<typeof vi.fn> };

  beforeEach(() => {
    host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host);
    window.history.replaceState(null, '', `/reset-password?token=${TOKEN}`);
    api = {
      available: vi.fn(), request: vi.fn(),
      rule: vi.fn().mockResolvedValue(RULE),
      confirm: vi.fn().mockResolvedValue(undefined),
    };
  });
  afterEach(() => { act(() => root.unmount()); host.remove(); vi.clearAllMocks(); window.history.replaceState(null, '', '/'); });

  const render = async () => { await act(async () => { root.render(<ResetPassword api={api as unknown as PasswordResetApi} />); }); };
  const type = (label: string, value: string) => act(() => {
    const el = host.querySelector<HTMLInputElement>(`input[aria-label="${label}"]`)!;
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true }));
  });
  const submit = async () => { await act(async () => { host.querySelector<HTMLButtonElement>('button[type="submit"]')!.click(); }); };
  const alertText = () => host.querySelector('[role="alert"]')?.textContent;

  it('규칙을 보여 주고 검증한 뒤 바꾸면 로그인 화면 링크를 준다', async () => {
    await render();
    expect(api.rule).toHaveBeenCalledWith(TOKEN);
    // 토큰은 주소창에서 지운다.
    expect(window.location.search).toBe('');
    expect(host.textContent).toContain('10자 이상');

    type('새 비밀번호', 'short-9ch');
    type('새 비밀번호 확인', 'short-9ch');
    await submit();
    expect(alertText()).toBe('새 비밀번호는 10자 이상이어야 해요');
    type('새 비밀번호', 'Newpass#2026');
    await submit();
    expect(alertText()).toBe('새 비밀번호 확인이 맞지 않아요');
    expect(api.confirm).not.toHaveBeenCalled();

    type('새 비밀번호 확인', 'Newpass#2026');
    await submit();
    expect(api.confirm).toHaveBeenCalledWith(TOKEN, 'Newpass#2026');
    expect(host.textContent).toContain('비밀번호를 바꿨어요');
    expect(host.querySelector('a[href="/"]')?.textContent).toBe('로그인 화면으로');
  });

  it('서버 규칙 위반은 문구를 보여 주고 다시 입력할 수 있다', async () => {
    api.confirm.mockRejectedValueOnce(new ApiError(400, '로그인 아이디와 같은 비밀번호는 쓸 수 없어요', 'POLICY_VIOLATION'));
    await render();
    type('새 비밀번호', 'emp1emp1emp1');
    type('새 비밀번호 확인', 'emp1emp1emp1');
    await submit();
    expect(alertText()).toBe('로그인 아이디와 같은 비밀번호는 쓸 수 없어요');
    expect(host.querySelector('input[aria-label="새 비밀번호"]')).not.toBeNull();
  });

  it('만료·사용한 링크는 안내와 로그인 화면 링크만 보여 준다', async () => {
    api.rule.mockRejectedValueOnce(new ApiError(400, '링크가 만료됐거나 이미 사용했어요. 비밀번호 찾기를 다시 해 주세요', 'INVALID_TOKEN'));
    await render();
    expect(alertText()).toContain('만료');
    expect(host.querySelector('input')).toBeNull();
    expect(host.querySelector('a[href="/"]')).not.toBeNull();
  });

  it('토큰 없는 주소는 서버에 묻지 않고 안내한다', async () => {
    window.history.replaceState(null, '', '/reset-password');
    await render();
    expect(api.rule).not.toHaveBeenCalled();
    expect(alertText()).toContain('올바르지 않아요');
  });

  it('주소 판정과 화면 검사', () => {
    expect(isResetPasswordPath('/reset-password')).toBe(true);
    expect(isResetPasswordPath('/reset-password/')).toBe(true);
    expect(isResetPasswordPath('/')).toBe(false);
    expect(checkResetPassword(RULE, '', '')).toBe('새 비밀번호를 입력해 주세요');
    expect(checkResetPassword(RULE, 'a'.repeat(73), 'a'.repeat(73))).toBe('새 비밀번호가 너무 길어요');
    expect(checkResetPassword(RULE, 'Newpass#2026', 'Newpass#2026')).toBeNull();
  });
});
