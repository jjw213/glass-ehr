/**
 * 내 화면 설정(#390). 백엔드: DisplayPrefController(`GET·PUT /api/me/display`). 본인 값만 읽고 쓴다.
 * 적용 순서는 서버가 정한다: 회사 고정이면 회사 값 / 아니면 내 값 → 회사 기본값 → 제품 기본값(노을).
 * 회사 기본값·고정은 회사 설정 화면의 '화면 디자인' 묶음(법인 설정)에서 바꾼다.
 * 테마(#392): 강조색·유리 진하기·글자 크기(`PUT /api/me/display/theme`). 값이 null 이면 회사 기본값을 따른다.
 */
import { call } from './http';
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

/** locked = 회사 디자인으로 고정, editable = 지금 바꿀 수 있나(고정·사용자 지원 중이면 false). companyTheme = '기본값으로' 미리 보기. */
export interface DisplayPref {
  scene: DisplayScene; night: boolean; locked: boolean; editable: boolean; theme: Theme; companyTheme: Theme;
}

/** 서버를 못 부를 때·받기 전 쓰는 제품 기본값. */
export const DEFAULT_DISPLAY: DisplayPref = {
  scene: 'sunset', night: false, locked: false, editable: true, theme: DEFAULT_THEME, companyTheme: DEFAULT_THEME,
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
      cur = { ...cur, theme: { accent: t.accent ?? c.accent, glass: t.glass ?? c.glass, fontSize: t.fontSize ?? c.fontSize } };
      return { ...cur };
    },
  };
}

export const demoDisplayApi = createMockDisplayApi();
export const displayApi: DisplayApi = import.meta.env.VITE_API === 'mock' ? demoDisplayApi : httpDisplayApi;
