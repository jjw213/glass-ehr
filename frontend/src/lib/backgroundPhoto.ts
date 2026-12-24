/**
 * 배경 사진(#391) 화면 쪽 도우미: 올리기 전 줄이기, 초점 위치, 흰 글자 대비 계산.
 * 서버(BackgroundPhotoService·Processor)가 형식·매직 바이트·긴 변·용량·막 최소값을 다시 검사한다.
 */
import type { PhotoFocus } from '../api/display';

export const FOCUS_OPTIONS: { id: PhotoFocus; label: string }[] = [
  { id: 'top', label: '위' },
  { id: 'center', label: '가운데' },
  { id: 'bottom', label: '아래' },
];

/** CSS object-position 값(가로는 가운데 고정). */
export const focusPosition = (f: PhotoFocus) => `center ${f === 'top' ? 'top' : f === 'bottom' ? 'bottom' : 'center'}`;

/** 보내기 전 빠른 형식 확인. 매직 바이트는 서버가 본다. */
export function checkPhotoType(file: File): string | null {
  if (file.type !== 'image/png' && file.type !== 'image/jpeg') return '배경 사진은 PNG·JPG 파일만 올릴 수 있어요';
  if (file.size === 0) return '빈 파일은 올릴 수 없어요';
  return null;
}

/**
 * 긴 변이 maxLongSide 를 넘으면 브라우저에서 줄여 JPEG 로 다시 만든다. 넘지 않으면 원본을 그대로 보낸다
 * (EXIF 회전은 서버가 픽셀에 먼저 적용한 뒤 메타데이터를 지운다).
 * 줄일 때는 imageOrientation: 'from-image' 로 회전을 픽셀에 먼저 반영한다(사진이 눕지 않게). 다시 그린 캔버스에는 EXIF 가 남지 않는다.
 * createImageBitmap 이 없는 환경(jsdom 등)에서는 원본을 보낸다. 서버가 긴 변 상한을 다시 검사한다.
 */
export async function shrinkPhoto(file: File, maxLongSide: number): Promise<Blob> {
  if (typeof createImageBitmap !== 'function') return file;
  const bmp = await createImageBitmap(file, { imageOrientation: 'from-image' });
  try {
    const long = Math.max(bmp.width, bmp.height);
    if (long <= maxLongSide) return file;
    const scale = maxLongSide / long;
    const w = Math.round(bmp.width * scale);
    const h = Math.round(bmp.height * scale);
    const canvas = document.createElement('canvas');
    canvas.width = w;
    canvas.height = h;
    const ctx = canvas.getContext('2d');
    if (!ctx) return file;
    ctx.drawImage(bmp, 0, 0, w, h);
    const blob = await new Promise<Blob | null>((ok) => canvas.toBlob(ok, 'image/jpeg', 0.9));
    return blob ?? file;
  } finally {
    bmp.close();
  }
}

// ---------------------------------------------------------------- 명도 대비 (WCAG 2.1 성공 기준 1.4.3, 4.5:1)

type Rgb = [number, number, number];
type Rgba = [number, number, number, number];

/** 사진을 쓸 때 글래스 카드 바탕. global.css 의 `.theme.has-photo` --glass 와 같은 값이어야 한다. */
export const PHOTO_GLASS: Rgba = [16, 20, 34, 0.45];
/** 흐린 흰 글자. global.css 의 --text-2 와 같은 값. */
export const TEXT_2: Rgba = [255, 255, 255, 0.72];
const WHITE: Rgb = [255, 255, 255];

/** 브라우저처럼 sRGB 값에서 알파 합성한다. */
const over = ([r, g, b, a]: Rgba, bg: Rgb): Rgb => [r * a + bg[0] * (1 - a), g * a + bg[1] * (1 - a), b * a + bg[2] * (1 - a)];

/** WCAG 상대 휘도. */
export function luminance([r, g, b]: Rgb): number {
  const lin = (c: number) => { const s = c / 255; return s <= 0.03928 ? s / 12.92 : ((s + 0.055) / 1.055) ** 2.4; };
  return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b);
}

export function contrast(a: Rgb, b: Rgb): number {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
}

/**
 * 사진(photo) 위에 검은 막 dim% 를 깔았을 때 글자 대비. 가장 나쁜 경우는 사진이 흰색일 때다.
 * outside = 카드 밖 흰 글자, outsideMuted = 카드 밖 흐린 글자, inside·insideMuted = 글래스 카드 안.
 */
export function photoTextContrast(dim: number, photo: Rgb = WHITE) {
  const back = over([0, 0, 0, dim / 100], photo);
  const card = over(PHOTO_GLASS, back);
  return {
    outside: contrast(WHITE, back),
    outsideMuted: contrast(over(TEXT_2, back), back),
    inside: contrast(WHITE, card),
    insideMuted: contrast(over(TEXT_2, card), card),
  };
}
