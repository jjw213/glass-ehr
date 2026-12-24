import { describe, expect, it } from 'vitest';
import { DEMO_PHOTO_LIMITS } from '../api/display';
import { checkPhotoType, contrast, focusPosition, photoTextContrast } from './backgroundPhoto';

describe('배경 사진 글자 대비 (#391, WCAG 2.1 1.4.3 4.5:1)', () => {
  it('거의 흰 사진에 막 최소값을 깔면 카드 안팎 글자 대비가 4.5:1 이상이다', () => {
    for (const photo of [[255, 255, 255], [250, 250, 245]] as [number, number, number][]) {
      const c = photoTextContrast(DEMO_PHOTO_LIMITS.minDim, photo);
      expect(c.outside).toBeGreaterThanOrEqual(4.5);
      expect(c.outsideMuted).toBeGreaterThanOrEqual(4.5);
      expect(c.inside).toBeGreaterThanOrEqual(4.5);
      expect(c.insideMuted).toBeGreaterThanOrEqual(4.5);
    }
  });

  it('막이 없으면 흰 사진 위 흰 글자는 읽히지 않는다(막이 필요한 이유)', () => {
    expect(photoTextContrast(0).outside).toBeLessThan(1.1);
  });

  it('대비 계산은 흑백 21:1', () => {
    expect(contrast([0, 0, 0], [255, 255, 255])).toBeCloseTo(21, 5);
  });
});

describe('배경 사진 도우미', () => {
  it('초점 위치는 위·가운데·아래', () => {
    expect(focusPosition('top')).toBe('center top');
    expect(focusPosition('center')).toBe('center center');
    expect(focusPosition('bottom')).toBe('center bottom');
  });

  it('PNG·JPG 만 받는다', () => {
    expect(checkPhotoType(new File(['x'], 'a.gif', { type: 'image/gif' }))).toContain('PNG·JPG');
    expect(checkPhotoType(new File([], 'a.jpg', { type: 'image/jpeg' }))).toContain('빈 파일');
    expect(checkPhotoType(new File(['x'], 'a.jpg', { type: 'image/jpeg' }))).toBeNull();
  });
});
