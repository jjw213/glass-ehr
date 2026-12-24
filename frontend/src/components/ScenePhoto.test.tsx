import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { describe, expect, it } from 'vitest';
import { Scene } from './Scene';
import type { PhotoRef } from '../api/display';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const photo = (sha: string, dim = 65): PhotoRef => ({ url: `/api/me/background-photo/${sha}`, smallUrl: `/api/me/background-photo/${sha}?size=small`, focus: 'center', dim });

describe('Scene 배경 사진', () => {
  it('사진 주소가 바뀌면 picture 를 새로 그려 휴대폰용 작은 사진도 새 것으로 고른다', () => {
    const host = document.createElement('div');
    document.body.appendChild(host);
    const root = createRoot(host);
    act(() => root.render(<Scene mode="app" variant="sunset" photo={photo('a')} />));
    const first = host.querySelector('picture')!;
    expect(first.querySelector('source')!.getAttribute('srcset')).toBe('/api/me/background-photo/a?size=small');
    // 같은 사진의 어둡게 하기만 바꾸면 그대로 둔다
    act(() => root.render(<Scene mode="app" variant="sunset" photo={photo('a', 80)} />));
    expect(host.querySelector('picture')).toBe(first);
    act(() => root.render(<Scene mode="app" variant="sunset" photo={photo('b')} />));
    const second = host.querySelector('picture')!;
    expect(second).not.toBe(first);
    expect(second.querySelector('source')!.getAttribute('srcset')).toBe('/api/me/background-photo/b?size=small');
    expect(second.querySelector('img')!.getAttribute('src')).toBe('/api/me/background-photo/b');
    act(() => root.unmount());
    host.remove();
  });
});
