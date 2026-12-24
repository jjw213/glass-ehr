import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { DEMO_PHOTO_LIMITS, demoBackgroundApi, loginPhoto, type BackgroundApi, type MyPhotoView, type PhotoRef } from '../api/display';
import { BackgroundPhotoCard, ScenePicker, type SceneOption } from './BackgroundPhoto';
import { Scene } from './Scene';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const flush = () => act(async () => { await new Promise((r) => setTimeout(r, 0)); });
const PHOTO: PhotoRef = { url: '/api/me/background-photo/abc', smallUrl: '/api/me/background-photo/abc?size=small', focus: 'top', dim: 70 };
const view = (over: Partial<MyPhotoView> = {}): MyPhotoView => ({ photo: null, use: false, allowed: true, company: null, limits: DEMO_PHOTO_LIMITS, ...over });
const fakeApi = (my: MyPhotoView): BackgroundApi => ({
  ...demoBackgroundApi,
  my: vi.fn(async () => my),
  saveMine: vi.fn(async () => ({ ...my, photo: PHOTO, use: true })),
  useMine: vi.fn(async (use: boolean) => ({ ...my, use })),
  removeMine: vi.fn(async () => ({ ...my, photo: null, use: false })),
});

let host: HTMLDivElement;
let root: Root;
beforeEach(() => { host = document.createElement('div'); document.body.appendChild(host); root = createRoot(host); });
afterEach(() => { act(() => root.unmount()); host.remove(); document.body.innerHTML = ''; });

const buttons = () => [...document.querySelectorAll('button')];
const button = (text: string) => buttons().find((b) => b.textContent?.trim() === text);

function renderPicker(api: BackgroundApi, opts: { locked?: boolean; onPick?: () => void; refresh?: () => Promise<void> } = {}) {
  const scenes: SceneOption[] = [{ id: 'sunset', name: '노을', active: true, onPick: opts.onPick ?? (() => {}) }];
  act(() => root.render(
    <ScenePicker api={api} scenes={scenes} editable={!opts.locked} locked={!!opts.locked} refresh={opts.refresh ?? (async () => {})} toast={() => {}} />,
  ));
}

describe('로그인 화면 배경 적용 순서 (#412)', () => {
  const DEFAULT: PhotoRef = { url: '/api/auth/default-login-background/d1', smallUrl: '/api/auth/default-login-background/d1?size=small', focus: 'center', dim: 65 };
  const TENANT_LOGIN = { photo: { ...PHOTO, url: '/api/auth/login-background/t1' }, blur: false };
  const TENANT_APP = { photo: { ...PHOTO, url: '/api/auth/login-background/a1' }, blur: true };

  it('회사 코드 입력 전(고객사 배경 모름)에는 서비스 기본 배경을 선명하게 깐다', () => {
    expect(loginPhoto(null, DEFAULT)).toEqual({ photo: DEFAULT, sharp: true });
  });
  it('고객사 배경이 있으면 기본 배경보다 고객사 배경(로그인 배경 선명 → 앱 배경 흐리게)', () => {
    expect(loginPhoto(TENANT_LOGIN, DEFAULT)).toEqual({ photo: TENANT_LOGIN.photo, sharp: true });
    expect(loginPhoto(TENANT_APP, DEFAULT)).toEqual({ photo: TENANT_APP.photo, sharp: false });
  });
  it('고객사가 정해졌지만 배경이 없으면(204=null) 기본 배경', () => {
    expect(loginPhoto(null, DEFAULT)?.photo).toBe(DEFAULT);
  });
  it('기본 배경도 없거나 지우면 장면(null)', () => {
    expect(loginPhoto(null, null)).toBeNull();
  });
  it('데모 API 는 기본 배경이 없다', async () => {
    expect(await demoBackgroundApi.defaultLogin()).toBeNull();
  });
  it('기본 배경 사진을 못 불러오면 onPhotoError 로 장면으로 돌아갈 주소를 알린다', () => {
    const onErr = vi.fn();
    act(() => root.render(<Scene mode="login" variant="sunset" photo={DEFAULT} sharp onPhotoError={onErr} />));
    const img = host.querySelector('img')!;
    act(() => { img.dispatchEvent(new Event('error')); });
    expect(onErr).toHaveBeenCalledWith(DEFAULT.url);
    expect(host.querySelector('.scene--sharp')).toBeTruthy();
  });
});

describe('ScenePicker 내 사진 (#391)', () => {
  it('허용이면 장면과 나란히 내 사진 칸과 올리기 버튼이 있다', async () => {
    renderPicker(fakeApi(view()));
    await flush();
    expect(button('내 사진')).toBeTruthy();
    expect(button('사진 올리기')).toBeTruthy();
  });

  it('장면 선택만 허용이거나 회사가 고정하면 올리기 칸을 숨긴다', async () => {
    renderPicker(fakeApi(view({ allowed: false })));
    await flush();
    expect(button('내 사진')).toBeUndefined();
    expect(button('사진 올리기')).toBeUndefined();
    act(() => root.unmount());
    root = createRoot(host);
    renderPicker(fakeApi(view()), { locked: true });
    await flush();
    expect(button('내 사진')).toBeUndefined();
  });

  it('파일을 고르면 미리보기(휴대폰·PC)를 보이고 적용하면 초점·어둡게 하기와 함께 올린다', async () => {
    const api = fakeApi(view());
    const refresh = vi.fn(async () => {});
    renderPicker(api, { refresh });
    await flush();
    const input = document.querySelector<HTMLInputElement>('input[aria-label="내 배경 사진 파일"]')!;
    const file = new File([new Uint8Array(20)], 'phone.jpg', { type: 'image/jpeg' });
    Object.defineProperty(input, 'files', { value: [file] });
    act(() => { input.dispatchEvent(new Event('change', { bubbles: true })); });
    await flush();
    expect(document.body.textContent).toContain('휴대폰');
    expect(document.body.textContent).toContain('PC');
    act(() => button('아래')!.click());
    const range = document.querySelector<HTMLInputElement>('input[aria-label="어둡게 하기"]')!;
    expect(range.min).toBe(String(DEMO_PHOTO_LIMITS.minDim));
    act(() => button('적용')!.click());
    await flush();
    expect(api.saveMine).toHaveBeenCalledWith(file, { focus: 'bottom', dim: DEMO_PHOTO_LIMITS.minDim });
    expect(refresh).toHaveBeenCalled();
  });

  it('취소하면 올리지 않는다', async () => {
    const api = fakeApi(view({ photo: PHOTO, use: true }));
    renderPicker(api);
    await flush();
    act(() => button('조절')!.click());
    act(() => button('취소')!.click());
    await flush();
    expect(api.saveMine).not.toHaveBeenCalled();
  });

  it('내 사진을 쓰는 중에 장면을 고르면 사진을 끄고 장면을 저장한다', async () => {
    const api = fakeApi(view({ photo: PHOTO, use: true }));
    const onPick = vi.fn();
    renderPicker(api, { onPick });
    await flush();
    act(() => button('노을')!.click());
    await flush();
    expect(api.useMine).toHaveBeenCalledWith(false);
    expect(onPick).toHaveBeenCalled();
  });
});

describe('BackgroundPhotoCard 회사 배경 (#391)', () => {
  it('앱 배경·로그인 배경을 따로 보이고, 로그인 배경이 비면 앱 배경을 흐리게 쓴다고 안내한다', async () => {
    const api: BackgroundApi = { ...demoBackgroundApi, company: async () => ({ app: { ...PHOTO, url: '/api/backgrounds/app/x', smallUrl: '/api/backgrounds/app/x?size=small' }, login: null, limits: DEMO_PHOTO_LIMITS }) };
    act(() => root.render(<BackgroundPhotoCard api={api} toast={() => {}} />));
    await flush();
    expect(document.querySelector('[aria-label="앱 배경"] img')?.getAttribute('src')).toBe('/api/backgrounds/app/x?size=small');
    expect(document.querySelector('[aria-label="로그인 배경"]')?.textContent).toContain('앱 배경을 흐리게');
  });
});

describe('Scene 배경 사진 (#391)', () => {
  it('사진을 쓰면 .scene__photo 에 사진과 어두운 막을 깔고 창틀·바닥을 숨기는 클래스를 단다', () => {
    act(() => root.render(<Scene mode="app" variant="sunset" photo={PHOTO} />));
    const scene = host.querySelector('.scene')!;
    expect(scene.classList.contains('scene--photo')).toBe(true);
    expect(host.querySelector('.scene__photo img')?.getAttribute('src')).toBe(PHOTO.url);
    expect(host.querySelector('.scene__photo source')?.getAttribute('srcset')).toBe(PHOTO.smallUrl);
    expect((host.querySelector('.scene__dim') as HTMLElement).style.opacity).toBe('0.7');
  });

  it('사진이 없으면 장면 그대로, 못 불러오면 알린다', () => {
    const onErr = vi.fn();
    act(() => root.render(<Scene mode="app" variant="dawn" photo={PHOTO} onPhotoError={onErr} />));
    act(() => { host.querySelector('.scene__photo img')!.dispatchEvent(new Event('error')); });
    expect(onErr).toHaveBeenCalledWith(PHOTO.url);
    act(() => root.render(<Scene mode="app" variant="dawn" photo={null} />));
    expect(host.querySelector('.scene')!.classList.contains('scene--photo')).toBe(false);
    expect(host.querySelector('.scene__photo img')).toBeNull();
  });
});
