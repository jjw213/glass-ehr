/**
 * 고객사 API 키 API (#203). 백엔드: ApiKeyController (권한 API_KEY_MANAGE — 그룹 관리자).
 * 고객사·법인은 세션에서 정한다(요청에 넣지 않는다). 키 원문(apiKey)은 발급 응답에서 한 번만 온다.
 */
import { call } from './http';
import { ApiError } from './types';

export type ApiKeyStatus = 'ACTIVE' | 'EXPIRED' | 'REVOKED';
export interface ApiKey {
  keyId: number; enterCd: string; name: string; keyPrefix: string; scopes: string[]; rateLimitPerMin: number;
  expiresAt: string; createdBy: string; createdAt: string; revokedAt: string | null; lastUsedAt: string | null;
  status: ApiKeyStatus;
}
export interface ApiKeyScopeOption { scope: string; label: string; module: string }
export interface ApiKeys { keys: ApiKey[]; scopes: ApiKeyScopeOption[]; maxValidDays: number; maxRateLimit: number }
export interface IssueApiKey { name: string; scopes: string[]; expiresOn: string; rateLimitPerMin: number }
export interface IssuedApiKey { key: ApiKey; apiKey: string }
export interface ApiCallLog {
  calledAt: string; method: string; uri: string; status: number; result: string; rowCount: number | null; clientIp: string | null;
}

export interface ApiKeyApi {
  list(): Promise<ApiKeys>;
  issue(req: IssueApiKey): Promise<IssuedApiKey>;
  revoke(keyId: number): Promise<ApiKey>;
  calls(keyId: number): Promise<ApiCallLog[]>;
}

export const httpApiKeyApi: ApiKeyApi = {
  list: () => call('GET', '/admin/api-keys'),
  issue: (req) => call('POST', '/admin/api-keys', req),
  revoke: (keyId) => call('DELETE', `/admin/api-keys/${keyId}`),
  calls: (keyId) => call('GET', `/admin/api-keys/${keyId}/calls`),
};

/** 'YYYY-MM-DD' 날짜에 일수를 더한다(달력 날짜만, 시간대 영향 없음). */
export function addDays(ymd: string, days: number): string {
  const [y, m, d] = ymd.split('-').map(Number);
  const t = new Date(Date.UTC(y, m - 1, d + days));
  return t.toISOString().slice(0, 10);
}

/** 발급 입력 검사. 백엔드 ApiKeyService.issue 와 같은 규칙(서버도 다시 검사한다). today 는 서울 기준 'YYYY-MM-DD'. */
export function validateIssue(req: IssueApiKey, today: string, maxValidDays: number, maxRateLimit: number): string | null {
  const n = req.name.trim();
  if (n.length === 0 || n.length > 50) return '키 이름은 1~50자로 적어 주세요';
  if (req.scopes.length === 0) return '권한 범위를 하나 이상 골라 주세요';
  if (!/^\d{4}-\d{2}-\d{2}$/.test(req.expiresOn) || req.expiresOn <= today || req.expiresOn > addDays(today, maxValidDays)) {
    return `만료일은 내일부터 ${maxValidDays}일 안에서 골라 주세요`;
  }
  if (!Number.isInteger(req.rateLimitPerMin) || req.rateLimitPerMin < 1 || req.rateLimitPerMin > maxRateLimit) {
    return `분당 호출 한도는 1~${maxRateLimit}회로 정해 주세요`;
  }
  return null;
}

/** 서울 기준 오늘 'YYYY-MM-DD'. */
export const seoulToday = (now = new Date()) =>
  new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).format(now);

/** 데모 모드·테스트용 메모리 구현. 원문은 발급 때만 돌려주고 목록에는 접두부만 둔다. */
export function createMockApiKeyApi(enterCd = 'C001', today = seoulToday()): ApiKeyApi {
  const scopes: ApiKeyScopeOption[] = [
    { scope: 'EMPLOYEE_READ', label: '사원 기본 정보 읽기', module: 'hr' },
    { scope: 'ORG_READ', label: '조직 읽기', module: 'hr' },
    { scope: 'ATTENDANCE_READ', label: '근태 집계 읽기', module: 'attendance' },
  ];
  const keys: ApiKey[] = [];
  let seq = 0;
  const find = (id: number) => {
    const k = keys.find((x) => x.keyId === id);
    if (!k) throw new ApiError(404, 'API 키를 찾을 수 없어요');
    return k;
  };
  return {
    list: async () => ({ keys: [...keys].reverse(), scopes, maxValidDays: 365, maxRateLimit: 600 }),
    issue: async (req) => {
      const err = validateIssue(req, today, 365, 600);
      if (err) throw new ApiError(400, err);
      seq += 1;
      const prefix = `gk_demo${String(seq).padStart(7, '0')}`;
      const key: ApiKey = {
        keyId: seq, enterCd, name: req.name.trim(), keyPrefix: prefix, scopes: [...req.scopes], rateLimitPerMin: req.rateLimitPerMin,
        expiresAt: `${addDays(req.expiresOn, 1)}T00:00:00`, createdBy: 'demo', createdAt: `${today}T09:00:00`,
        revokedAt: null, lastUsedAt: null, status: 'ACTIVE',
      };
      keys.push(key);
      return { key, apiKey: `${prefix}_${'x'.repeat(43)}` };
    },
    revoke: async (id) => {
      const k = find(id);
      if (k.revokedAt) throw new ApiError(409, '이미 폐기한 키예요');
      k.revokedAt = `${today}T10:00:00`;
      k.status = 'REVOKED';
      return k;
    },
    calls: async (id) => { find(id); return []; },
  };
}

export const apiKeyApi = import.meta.env.VITE_API === 'mock' ? createMockApiKeyApi() : httpApiKeyApi;
