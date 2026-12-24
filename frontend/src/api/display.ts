/**
 * 내 화면 설정(#390). 백엔드: DisplayPrefController(`GET·PUT /api/me/display`). 본인 값만 읽고 쓴다.
 * 적용 순서는 서버가 정한다: 회사 고정이면 회사 값 / 아니면 내 값 → 회사 기본값 → 제품 기본값(노을).
 * 회사 기본값·고정은 회사 설정 화면의 '화면 디자인' 묶음(법인 설정)에서 바꾼다.
 * 테마(#392): 강조색·유리 진하기·글자 크기(`PUT /api/me/display/theme`). 값이 null 이면 회사 기본값을 따른다.
 *
 * 배경 사진(#391). 백엔드: BackgroundPhotoController. 적용할 사진은 화면 설정의 photo 로 받는다
 * (회사 고정 → 회사 앱 배경 / 내 사진을 골랐고 허용이면 내 사진 → 회사 앱 배경 → 없음=장면).
 * 사진 주소에는 내용 해시가 있어 바꾸면 새 주소가 된다. 못 불러오면 화면이 scene 으로 돌아간다.
 */
import { call } from './http';
import { upload } from './employeeImport';
import { ApiError } from './types';

export type DisplayScene = 'sunset' | 'dawn' | 'night';
export type GlassLevel = 'clear' | 'normal' | 'strong';
export type FontSize = 'normal' | 'large';

/** accent = #rrggbb. 상태색(정상·주의·초과)은 뜻이 있으므로 테마로 바꾸지 않는다. */
export interface Theme { accent: string; glass: GlassLevel; fontSize: FontSize }

/** 개인이 고를 수 있는 강조색. 백엔드 DisplayPrefService.ACCENTS 와 같은 목록이다. */
export const ACCENTS: { color: string; name: string }[] = [
  { color: '#ff7a2f', name: '노을 주황' },
  { color: '#f43f5e', name: '장미' },
  { color: '#ec4899', name: '분홍' },
  { color: '#a855f7', name: '보라' },
  { color: '#3b82f6', name: '파랑' },
  { color: '#06b6d4', name: '청록' },
  { color: '#10b981', name: '초록' },
  { color: '#eab308', name: '노랑' },
];

export const GLASS_LEVELS: { id: GlassLevel; name: string }[] = [
  { id: 'clear', name: '투명' }, { id: 'normal', name: '보통' }, { id: 'strong', name: '진하게' },
];
export const FONT_SIZES: { id: FontSize; name: string }[] = [{ id: 'normal', name: '보통' }, { id: 'large', name: '크게' }];

export const DEFAULT_THEME: Theme = { accent: '#ff7a2f', glass: 'normal', fontSize: 'normal' };

export type PhotoFocus = 'top' | 'center' | 'bottom';

/** 사진 주소(url=PC 큰 것, smallUrl=휴대폰 작은 것), 초점 위치, 어둡게 하기(%). */
export interface PhotoRef { url: string; smallUrl: string; focus: PhotoFocus; dim: number }

/**
 * locked = 회사 디자인으로 고정, editable = 지금 바꿀 수 있나(고정·사용자 지원 중이면 false).
 * companyTheme = '기본값으로' 미리 보기. photo = 깔 사진(없으면 장면).
 */
export interface DisplayPref {
  scene: DisplayScene; night: boolean; locked: boolean; editable: boolean; theme: Theme; companyTheme: Theme;
  photo?: PhotoRef | null;
  /** 내 행에 저장된 테마 원본(값이 null 이면 회사 기본값 따름). null = 저장한 적 없음, 없으면(이전 서버) 모름. */
  savedTheme?: ThemeSave | null;
}

/** 서버를 못 부를 때·받기 전 쓰는 제품 기본값. */
export const DEFAULT_DISPLAY: DisplayPref = {
  scene: 'sunset', night: false, locked: false, editable: true, theme: DEFAULT_THEME, companyTheme: DEFAULT_THEME,
  photo: null,
};

/** 저장할 테마. 각 값이 null 이면 회사 기본값을 따른다. */
export interface ThemeSave { accent: string | null; glass: GlassLevel | null; fontSize: FontSize | null }

export interface DisplayApi {
  my(): Promise<DisplayPref>;
  save(p: { scene: DisplayScene; night: boolean }): Promise<DisplayPref>;
  saveTheme(t: ThemeSave): Promise<DisplayPref>;
}

export const httpDisplayApi: DisplayApi = {
  my: () => call('GET', '/me/display'),
  save: (p) => call('PUT', '/me/display', p),
  saveTheme: (t) => call('PUT', '/me/display/theme', t),
};

/** 회사 값과 같은 항목은 null(회사 기본값 따름)로 보낸다. 회사가 기본값을 바꾸면 그 항목은 함께 바뀐다. */
export function themeToSave(t: Theme, company: Theme): ThemeSave {
  return {
    accent: t.accent === company.accent ? null : t.accent,
    glass: t.glass === company.glass ? null : t.glass,
    fontSize: t.fontSize === company.fontSize ? null : t.fontSize,
  };
}

/**
 * 고르는 테마를 저장하면 서버 값이 바뀌나. 표시값이 같아도 저장된 원본이 다르면(예: 개인 파랑을 명시 저장했는데 회사도 파랑)
 * '회사 기본값 따르기'(null)로 돌릴 수 있어야 하므로 원본끼리 비교한다. saved 를 모르면(이전 서버) 표시값으로 비교한다.
 */
export function themeChanged(draft: Theme, theme: Theme, company: Theme, saved: ThemeSave | null | undefined): boolean {
  if (saved === undefined) {
    return draft.accent !== theme.accent || draft.glass !== theme.glass || draft.fontSize !== theme.fontSize;
  }
  const next = themeToSave(draft, company);
  const s = saved ?? { accent: null, glass: null, fontSize: null };
  return next.accent !== s.accent || next.glass !== s.glass || next.fontSize !== s.fontSize;
}

/** 저장된 내 테마 원본에 명시 값이 하나라도 있나(있으면 '기본값으로'로 회사 기본값 따르기로 돌릴 수 있다). */
export function hasSavedTheme(saved: ThemeSave | null | undefined): boolean {
  return !!saved && (saved.accent !== null || saved.glass !== null || saved.fontSize !== null);
}

/* ---- 강조색 대비(WCAG 2.x 상대 휘도·대비율). 강조색 위 글자·체크 표시는 흰색·검정 중 대비가 큰 쪽을 쓴다 ---- */
const HEX = /^#[0-9a-f]{6}$/i;

function channel(v: number): number {
  const c = v / 255;
  return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
}

export function luminance(hex: string): number {
  const n = Number.parseInt(hex.slice(1), 16);
  return 0.2126 * channel((n >> 16) & 255) + 0.7152 * channel((n >> 8) & 255) + 0.0722 * channel(n & 255);
}

export function contrast(a: string, b: string): number {
  const [x, y] = [luminance(a), luminance(b)].sort((p, q) => q - p);
  return (x + 0.05) / (y + 0.05);
}

export const ON_ACCENT_LIGHT = '#ffffff';
export const ON_ACCENT_DARK = '#000000';

/** 강조색 위에 쓸 글자색. 어떤 색이든 둘 중 하나는 4.5:1 이상이다(검정은 순수 검정이어야 보장된다). */
export function onAccent(accent: string): string {
  return contrast(accent, ON_ACCENT_LIGHT) >= contrast(accent, ON_ACCENT_DARK) ? ON_ACCENT_LIGHT : ON_ACCENT_DARK;
}

/** 회사 설정 DESIGN_ACCENT 는 RGB 정수(0~16777215)로 저장한다. 화면에서는 #rrggbb 로 보여 준다. */
export const ACCENT_SETTING_KEY = 'DESIGN_ACCENT';
export function rgbToHex(n: number): string {
  return `#${Math.max(0, Math.min(0xffffff, Math.trunc(n))).toString(16).padStart(6, '0')}`;
}
export function hexToRgb(hex: string): number {
  return Number.parseInt(hex.slice(1), 16);
}

/** 서버 값이 이상하면 제품 기본 강조색. */
export function safeAccent(accent: string | undefined): string {
  return accent && HEX.test(accent) ? accent.toLowerCase() : DEFAULT_THEME.accent;
}

/** 데모(VITE_API=mock): 브라우저 메모리에만 둔다(새로 고치면 처음 값). locked 로 회사 고정을 흉내 낸다. */
export function createMockDisplayApi(initial: DisplayPref = DEFAULT_DISPLAY): DisplayApi {
  let cur: DisplayPref = { ...initial };
  return {
    async my() { return { ...cur }; },
    async save(p) {
      if (cur.locked) throw new ApiError(409, '회사에서 정한 디자인을 쓰고 있어요');
      cur = { ...cur, scene: p.scene, night: p.night };
      return { ...cur };
    },
    async saveTheme(t) {
      if (cur.locked) throw new ApiError(409, '회사에서 정한 디자인을 쓰고 있어요');
      const c = cur.companyTheme;
      cur = { ...cur, theme: { accent: t.accent ?? c.accent, glass: t.glass ?? c.glass, fontSize: t.fontSize ?? c.fontSize }, savedTheme: t };
      return { ...cur };
    },
  };
}

export const demoDisplayApi = createMockDisplayApi();
export const displayApi: DisplayApi = import.meta.env.VITE_API === 'mock' ? demoDisplayApi : httpDisplayApi;

// ---------------------------------------------------------------- 배경 사진(#391)

/** 서버 상한. minDim 보다 밝게(작게) 할 수 없다(흰 글자 대비 4.5:1, 서버 application.yml 근거). */
export interface PhotoLimits { minDim: number; maxDim: number; maxBytes: number; maxLongSide: number }
export interface PhotoStyle { focus: PhotoFocus; dim: number }
/** 설정 화면 '내 사진' 칸. allowed=false 면 올리기 칸을 숨긴다. company = 회사 앱 배경(있으면). */
export interface MyPhotoView { photo: PhotoRef | null; use: boolean; allowed: boolean; company: PhotoRef | null; limits: PhotoLimits }
export interface CompanyPhotoView { app: PhotoRef | null; login: PhotoRef | null; limits: PhotoLimits }
export type CompanyPhotoKind = 'APP' | 'LOGIN';
/** 로그인 화면 배경. blur=true 면 로그인 배경이 없어 앱 배경을 흐리게 그린다. */
export interface LoginBackground { photo: PhotoRef; blur: boolean }

export interface BackgroundApi {
  my(): Promise<MyPhotoView>;
  /** file 이 null 이면 초점·어둡게 하기만 바꾼다. */
  saveMine(file: Blob | null, style: PhotoStyle): Promise<MyPhotoView>;
  useMine(use: boolean): Promise<MyPhotoView>;
  removeMine(): Promise<MyPhotoView>;
  company(): Promise<CompanyPhotoView>;
  saveCompany(kind: CompanyPhotoKind, file: Blob | null, style: PhotoStyle): Promise<CompanyPhotoView>;
  removeCompany(kind: CompanyPhotoKind): Promise<CompanyPhotoView>;
  /** 로그인 전: 회사 코드로 정한 고객사의 법인일 때만. 없으면 null. */
  login(enterCd: string): Promise<LoginBackground | null>;
  /** 로그인 전: 서비스 기본 로그인 배경(#412, 운영자가 정한다). 고객사 정보 없음. 없으면 null. */
  defaultLogin(): Promise<PhotoRef | null>;
}

const styleFields = (s: PhotoStyle) => ({ focus: s.focus, dim: String(s.dim) });

export const httpBackgroundApi: BackgroundApi = {
  my: () => call('GET', '/me/background-photo'),
  saveMine: (file, style) => upload('/me/background-photo', file, styleFields(style)),
  useMine: (use) => call('PUT', '/me/background-photo/use', { use }),
  removeMine: () => call('DELETE', '/me/background-photo'),
  company: () => call('GET', '/enter-backgrounds'),
  saveCompany: (kind, file, style) => upload(`/enter-backgrounds/${kind}`, file, styleFields(style)),
  removeCompany: (kind) => call('DELETE', `/enter-backgrounds/${kind}`),
  // 204(배경 없음)면 call 이 undefined 를 준다.
  login: async (enterCd) => (await call<LoginBackground | undefined>('GET', `/auth/login-background?enterCd=${encodeURIComponent(enterCd)}`)) ?? null,
  defaultLogin: async () => (await call<PhotoRef | undefined>('GET', '/auth/default-login-background')) ?? null,
};

/** 데모 상한. 서버 application.yml(glassehr.background-photo) 기본값과 같다. */
export const DEMO_PHOTO_LIMITS: PhotoLimits = { minDim: 65, maxDim: 90, maxBytes: 8 * 1024 * 1024, maxLongSide: 2560 };
const DEMO_LIMITS = DEMO_PHOTO_LIMITS;

/** 데모: 사진은 다루지 않는다(올리기는 안내만). */
export const demoBackgroundApi: BackgroundApi = {
  my: async () => ({ photo: null, use: false, allowed: true, company: null, limits: DEMO_LIMITS }),
  saveMine: async () => { throw new ApiError(400, '데모에서는 사진을 올릴 수 없어요'); },
  useMine: async () => { throw new ApiError(404, '올린 내 사진이 없어요'); },
  removeMine: async () => { throw new ApiError(404, '올린 내 사진이 없어요'); },
  company: async () => ({ app: null, login: null, limits: DEMO_LIMITS }),
  saveCompany: async () => { throw new ApiError(400, '데모에서는 사진을 올릴 수 없어요'); },
  removeCompany: async () => { throw new ApiError(404, '올린 배경 사진이 없어요'); },
  login: async () => null,
  defaultLogin: async () => null,
};

export const backgroundApi: BackgroundApi = import.meta.env.VITE_API === 'mock' ? demoBackgroundApi : httpBackgroundApi;

/**
 * 로그인 전 화면 배경 적용 순서(#412).
 * 1. 회사 코드로 고객사가 정해지고 그 법인 배경이 있으면: 고객사 로그인 배경(선명) → 고객사 앱 배경(흐리게)
 * 2. 고객사 배경이 없거나 회사 코드 입력 전: 서비스 기본 로그인 배경(선명)
 * 3. 기본 배경도 없으면 null = 장면(노을 등). 사진을 못 불러오면 부모가 그 주소를 빼고 장면으로 돌아간다.
 */
export function loginPhoto(tenant: LoginBackground | null, fallback: PhotoRef | null): { photo: PhotoRef; sharp: boolean } | null {
  if (tenant) return { photo: tenant.photo, sharp: !tenant.blur };
  return fallback ? { photo: fallback, sharp: true } : null;
}
