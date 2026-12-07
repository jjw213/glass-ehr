/**
 * 고객사 설정 API (#172). 백엔드: TenantSettingController. 그룹 관리자만(ENTER_COMPANY_MANAGE).
 * 고객사는 세션의 현재 고객사(요청에 넣지 않는다). 로그인 잠금 같은 운영 설정이고 법정 수치가 아니다.
 */
import { call } from './http';
import { ApiError } from './types';

/** custom = 고객사 값이 있음(false 면 value = 서버 기본값). */
export interface TenantSetting {
  key: string; label: string; unit: string; min: number; max: number; defaultValue: number; value: number; custom: boolean;
}
export interface TenantSettings { settings: TenantSetting[]; updatedBy: string | null }

export interface TenantSettingApi {
  list(): Promise<TenantSettings>;
  update(key: string, value: number): Promise<TenantSettings>;
}

export const httpTenantSettingApi: TenantSettingApi = {
  list: () => call('GET', '/tenant-settings'),
  update: (key, value) => call('PUT', `/tenant-settings/${encodeURIComponent(key)}`, { value }),
};

/** 값 검사. 백엔드 TenantSettingService.update 와 같은 규칙(서버도 다시 검사한다). */
export function validateTenantSetting(s: Pick<TenantSetting, 'label' | 'unit' | 'min' | 'max'>, value: string): string | null {
  const n = Number(value);
  if (value.trim() === '' || !Number.isInteger(n) || n < s.min || n > s.max) {
    return `${s.label}은(는) ${s.min}~${s.max}${s.unit} 사이 정수로 넣어 주세요`;
  }
  return null;
}

const SEED: Omit<TenantSetting, 'value' | 'custom'>[] = [
  { key: 'AUTH_MAX_FAILED_ATTEMPTS', label: '로그인 실패 허용 횟수', unit: '회', min: 3, max: 10, defaultValue: 5 },
  { key: 'AUTH_LOCK_MINUTES', label: '로그인 잠금 시간', unit: '분', min: 1, max: 1440, defaultValue: 30 },
];

/** 데모 모드·테스트용 메모리 구현. */
export function createMockTenantSettingApi(): TenantSettingApi {
  const values = new Map<string, number>();
  let updatedBy: string | null = null;
  const view = (): TenantSettings => ({
    settings: SEED.map((s) => ({ ...s, value: values.get(s.key) ?? s.defaultValue, custom: values.has(s.key) })),
    updatedBy,
  });
  return {
    list: async () => view(),
    update: async (key, value) => {
      const s = SEED.find((x) => x.key === key);
      if (!s) throw new ApiError(404, `없는 설정이에요: ${key}`);
      const err = validateTenantSetting(s, String(value));
      if (err) throw new ApiError(400, err);
      values.set(key, value);
      updatedBy = 'demo';
      return view();
    },
  };
}

export const tenantSettingApi = import.meta.env.VITE_API === 'mock' ? createMockTenantSettingApi() : httpTenantSettingApi;
