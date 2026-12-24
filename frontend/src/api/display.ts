/**
 * 내 화면 설정(#390). 백엔드: DisplayPrefController(`GET·PUT /api/me/display`). 본인 값만 읽고 쓴다.
 * 적용 순서는 서버가 정한다: 회사 고정이면 회사 값 / 아니면 내 값 → 회사 기본값 → 제품 기본값(노을).
 * 회사 기본값·고정은 회사 설정 화면의 '화면 디자인' 묶음(법인 설정)에서 바꾼다.
 *
 * 배경 사진(#391). 백엔드: BackgroundPhotoController. 적용할 사진은 화면 설정의 photo 로 받는다
 * (회사 고정 → 회사 앱 배경 / 내 사진을 골랐고 허용이면 내 사진 → 회사 앱 배경 → 없음=장면).
 * 사진 주소에는 내용 해시가 있어 바꾸면 새 주소가 된다. 못 불러오면 화면이 scene 으로 돌아간다.
 */
import { call } from './http';
import { upload } from './employeeImport';
import { ApiError } from './types';

export type DisplayScene = 'sunset' | 'dawn' | 'night';
export type PhotoFocus = 'top' | 'center' | 'bottom';

/** 사진 주소(url=PC 큰 것, smallUrl=휴대폰 작은 것), 초점 위치, 어둡게 하기(%). */
export interface PhotoRef { url: string; smallUrl: string; focus: PhotoFocus; dim: number }

/** locked = 회사 디자인으로 고정, editable = 지금 바꿀 수 있나(고정·사용자 지원 중이면 false). photo = 깔 사진(없으면 장면). */
export interface DisplayPref { scene: DisplayScene; night: boolean; locked: boolean; editable: boolean; photo?: PhotoRef | null }

/** 서버를 못 부를 때·받기 전 쓰는 제품 기본값. */
export const DEFAULT_DISPLAY: DisplayPref = { scene: 'sunset', night: false, locked: false, editable: true, photo: null };

export interface DisplayApi {
  my(): Promise<DisplayPref>;
  save(p: { scene: DisplayScene; night: boolean }): Promise<DisplayPref>;
}

export const httpDisplayApi: DisplayApi = {
  my: () => call('GET', '/me/display'),
  save: (p) => call('PUT', '/me/display', p),
};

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
};

export const backgroundApi: BackgroundApi = import.meta.env.VITE_API === 'mock' ? demoBackgroundApi : httpBackgroundApi;
