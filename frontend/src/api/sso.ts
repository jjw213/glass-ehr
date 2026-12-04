/**
 * 고객사 SSO(OIDC) 설정 API (#205). 백엔드: SsoController GET·PUT /api/admin/sso (권한 ENTER_COMPANY_MANAGE — 그룹 관리자).
 * 고객사는 세션에서 정한다. client secret 은 응답에 없다(hasClientSecret 만). 비워 두고 저장하면 저장된 값을 그대로 쓴다.
 */
import { call } from './http';
import { ApiError } from './types';

export type SsoMatchBy = 'EMAIL' | 'EMP_NO';
export interface SsoConfig {
  issuer: string; clientId: string; hasClientSecret: boolean; matchBy: SsoMatchBy; empNoClaim: string | null;
  allowedDomains: string[]; enabled: boolean; enforced: boolean;
  breakGlassEnterCd: string | null; breakGlassLoginId: string | null;
}
/** config 가 null 이면 아직 설정하지 않은 회사. redirectUri 는 발급자에 등록할 콜백 주소. */
export interface SsoAdminView { config: SsoConfig | null; redirectUri: string }
export interface SaveSso {
  issuer: string; clientId: string; clientSecret: string | null; matchBy: SsoMatchBy; empNoClaim: string | null;
  allowedDomains: string[]; enabled: boolean; enforced: boolean;
  breakGlassEnterCd: string | null; breakGlassLoginId: string | null;
}

export interface SsoApi {
  get(): Promise<SsoAdminView>;
  save(req: SaveSso): Promise<SsoAdminView>;
}

export const httpSsoApi: SsoApi = {
  get: () => call('GET', '/admin/sso'),
  save: (req) => call('PUT', '/admin/sso', req),
};

const DOMAIN = /^[a-z0-9-]+(\.[a-z0-9-]+)+$/;
const CLAIM = /^[A-Za-z0-9_:.-]{1,50}$/;

/** 쉼표·공백·줄바꿈으로 나눈 도메인을 소문자로, 중복 없이. */
export const parseDomains = (s: string) =>
  [...new Set(s.split(/[\s,]+/).map((d) => d.trim().toLowerCase()).filter(Boolean))];

/** 저장 입력 검사. 백엔드 SsoService.save 와 같은 규칙(서버도 다시 검사한다). hasSecret 은 저장된 secret 이 있는지. */
export function validateSso(r: SaveSso, hasSecret: boolean): string | null {
  if (!/^https?:\/\/\S+$/.test(r.issuer.trim()) || r.issuer.trim().length > 300) return '발급자 주소를 300자 이내로 입력해 주세요';
  if (!r.clientId.trim() || r.clientId.trim().length > 200) return 'client id 를 200자 이내로 입력해 주세요';
  if (!r.clientSecret && !hasSecret) return 'client secret 을 입력해 주세요';
  if (r.clientSecret && r.clientSecret.length > 500) return 'client secret 이 너무 길어요';
  const bad = r.allowedDomains.find((d) => !DOMAIN.test(d));
  if (bad) return `이메일 도메인 형식이 올바르지 않아요: ${bad}`;
  if (r.matchBy === 'EMAIL' && r.allowedDomains.length === 0) return '이메일로 연결하려면 허용 이메일 도메인을 하나 이상 넣어 주세요';
  if (r.matchBy === 'EMP_NO' && !CLAIM.test(r.empNoClaim?.trim() ?? '')) {
    return '사번이 들어 있는 ID 토큰 클레임 이름을 입력해 주세요(영문·숫자·_:.- 50자 이내)';
  }
  if (!!r.breakGlassEnterCd !== !!r.breakGlassLoginId) return '비상용 계정은 회사와 아이디를 함께 입력해 주세요';
  if (r.enforced && !r.enabled) return 'SSO 를 켜야 비밀번호 로그인을 끌 수 있어요';
  if (r.enforced && !r.breakGlassLoginId) return '비밀번호 로그인을 끄려면 비상용 그룹 관리자 계정을 하나 정해 주세요';
  return null;
}

/** 데모 모드·테스트용 메모리 구현. secret 은 저장 여부만 남긴다. */
export function createMockSsoApi(redirectUri = 'https://demo.example/api/auth/sso/callback'): SsoApi {
  let config: SsoConfig | null = null;
  return {
    get: async () => ({ config: config && { ...config }, redirectUri }),
    save: async (req) => {
      const err = validateSso(req, !!config?.hasClientSecret);
      if (err) throw new ApiError(400, err);
      config = {
        issuer: req.issuer.trim(), clientId: req.clientId.trim(), hasClientSecret: true, matchBy: req.matchBy,
        empNoClaim: req.matchBy === 'EMP_NO' ? req.empNoClaim : null,
        allowedDomains: req.matchBy === 'EMAIL' ? [...req.allowedDomains] : [],
        enabled: req.enabled, enforced: req.enforced, breakGlassEnterCd: req.breakGlassEnterCd, breakGlassLoginId: req.breakGlassLoginId,
      };
      return { config: { ...config }, redirectUri };
    },
  };
}

export const ssoApi = import.meta.env.VITE_API === 'mock' ? createMockSsoApi() : httpSsoApi;
