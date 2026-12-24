/**
 * 내 화면 설정(#390). 백엔드: DisplayPrefController(`GET·PUT /api/me/display`). 본인 값만 읽고 쓴다.
 * 적용 순서는 서버가 정한다: 회사 고정이면 회사 값 / 아니면 내 값 → 회사 기본값 → 제품 기본값(노을).
 * 회사 기본값·고정은 회사 설정 화면의 '화면 디자인' 묶음(법인 설정)에서 바꾼다.
 */
import { call } from './http';
import { ApiError } from './types';

export type DisplayScene = 'sunset' | 'dawn' | 'night';

/** locked = 회사 디자인으로 고정, editable = 지금 바꿀 수 있나(고정·사용자 지원 중이면 false). */
export interface DisplayPref { scene: DisplayScene; night: boolean; locked: boolean; editable: boolean }

/** 서버를 못 부를 때·받기 전 쓰는 제품 기본값. */
export const DEFAULT_DISPLAY: DisplayPref = { scene: 'sunset', night: false, locked: false, editable: true };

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
