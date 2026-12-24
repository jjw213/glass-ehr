import type { SceneId } from '../state/store';
import type { PhotoRef } from '../api/display';
import { focusPosition } from '../lib/backgroundPhoto';

/**
 * Full-screen background: a big window looking out over hills at sunset.
 * Pure CSS/SVG, so no image download is needed.
 *
 * 배경 사진(#391): photo 가 있으면 .scene__photo 자리에 사진을 깔고 창틀·바닥은 숨긴다(CSS .scene--photo).
 * 흰 글자가 읽히게 사진 위에 검은 막(dim%, 서버가 최소값 이상으로 준다)을 깐다. 휴대폰 폭에서는 작은 것을 받는다.
 * 사진을 못 불러오면 onPhotoError 를 불러 부모가 photo 를 빼고 고른 장면으로 돌아간다.
 *
 * mode="login" → blurred, zoomed and dimmed. mode="app" → sharp. sharp=true 면 로그인에서도 흐리게 하지 않는다(회사 로그인 배경).
 * The CSS transition between the two is the "scene change" after login.
 */
export function Scene({ mode, variant, photo, sharp, onPhotoError }: {
  mode: 'login' | 'app'; variant: SceneId; photo?: PhotoRef | null; sharp?: boolean; onPhotoError?: (url: string) => void;
}) {
  const cls = `scene scene--${mode} scene--${variant}${photo ? ' scene--photo' : ''}${photo && sharp ? ' scene--sharp' : ''}`;
  return (
    <div className={cls} aria-hidden>
      <div className="scene__inner">
        <div className="scene__sky" />
        <div className="scene__stars" />
        <div className="scene__sun" />
        <svg className="scene__hills" viewBox="0 0 1600 500" preserveAspectRatio="none">
          <path className="h1" d="M0 230 C140 170 260 210 380 160 S620 90 760 150 S1000 210 1140 140 S1420 80 1600 150 V500 H0Z" />
          <path className="h2" d="M0 300 C160 250 300 290 460 240 S760 200 900 260 S1180 300 1320 240 S1500 220 1600 250 V500 H0Z" />
          <path className="h3" d="M0 370 C200 330 380 360 560 330 S880 320 1040 350 S1340 370 1600 330 V500 H0Z" />
        </svg>
        <div className="scene__lights" />
        <div className="scene__haze" />
        <div className="scene__photo">
          {photo && (
            <>
              {/* 주소가 바뀌면 새로 그린다: 일부 휴대폰 브라우저는 source 의 srcset 만 바뀌면 이전 사진을 그대로 둔다(2026-12-25) */}
              <picture key={photo.url}>
                <source media="(max-width: 768px)" srcSet={photo.smallUrl} />
                <img src={photo.url} alt="" style={{ objectPosition: focusPosition(photo.focus) }}
                  onError={() => onPhotoError?.(photo.url)} />
              </picture>
              <div className="scene__dim" style={{ opacity: Math.min(90, Math.max(0, photo.dim)) / 100 }} />
            </>
          )}
        </div>
        <div className="scene__frame">
          <i style={{ left: '7%' }} /><i style={{ left: '33%' }} /><i style={{ left: '59%' }} /><i style={{ left: '85%' }} />
          <b className="top" /><b className="sill" />
        </div>
        <div className="scene__floor" />
        <div className="scene__vignette" />
      </div>
    </div>
  );
}
