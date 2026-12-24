import { describe, expect, it } from 'vitest';
import {
  ACCENTS, DEFAULT_THEME, ON_ACCENT_DARK, ON_ACCENT_LIGHT, contrast, hexToRgb, onAccent, rgbToHex, safeAccent, themeToSave,
  hasSavedTheme, themeChanged,
} from './display';

// WCAG 2.x: 본문 글자 4.5:1(1.4.3), 체크 표시 같은 UI 그래픽 3:1(1.4.11)
const TEXT_MIN = 4.5;
const UI_MIN = 3;

describe('강조색 대비(#392)', () => {
  it('대비율 계산이 기준값과 맞는다(흰색·검정 21:1, 같은 색 1:1)', () => {
    expect(contrast('#ffffff', '#000000')).toBeCloseTo(21, 5);
    expect(contrast('#3b82f6', '#3b82f6')).toBeCloseTo(1, 5);
  });

  it.each(ACCENTS)('고를 수 있는 강조색 $name($color) 위 글자는 4.5:1 이상이다', ({ color }) => {
    expect(contrast(color, onAccent(color))).toBeGreaterThanOrEqual(TEXT_MIN);
  });

  it.each(ACCENTS)('$name($color) 체크박스: 체크 표시(--on-accent)와 채운 바탕(--accent)은 3:1 이상이다', ({ color }) => {
    expect(contrast(color, onAccent(color))).toBeGreaterThanOrEqual(UI_MIN);
  });

  it('회사가 직접 넣는 어떤 색이든 흰색·검정 중 고른 쪽이 4.5:1 이상이다', () => {
    for (let r = 0; r <= 255; r += 15) {
      for (let g = 0; g <= 255; g += 15) {
        for (let b = 0; b <= 255; b += 15) {
          const hex = rgbToHex((r << 16) | (g << 8) | b);
          expect(contrast(hex, onAccent(hex)), hex).toBeGreaterThanOrEqual(TEXT_MIN);
        }
      }
    }
  });

  it('밝은 색에는 검정, 어두운 색에는 흰 글자를 쓴다', () => {
    expect(onAccent('#eab308')).toBe(ON_ACCENT_DARK);
    expect(onAccent('#1e3a8a')).toBe(ON_ACCENT_LIGHT);
  });

  it('강조색 목록은 8색이고 겹치지 않는다', () => {
    expect(ACCENTS).toHaveLength(8);
    expect(new Set(ACCENTS.map((a) => a.color)).size).toBe(8);
    expect(ACCENTS.map((a) => a.color)).toContain(DEFAULT_THEME.accent);
  });
});

describe('테마 저장 값(#392)', () => {
  it('회사 값과 같은 항목은 null(회사 기본값 따름)로 보낸다', () => {
    const company = { accent: '#3b82f6', glass: 'strong', fontSize: 'normal' } as const;
    expect(themeToSave({ accent: '#3b82f6', glass: 'normal', fontSize: 'large' }, company))
      .toEqual({ accent: null, glass: 'normal', fontSize: 'large' });
    expect(themeToSave(company, company)).toEqual({ accent: null, glass: null, fontSize: null });
  });

  it('개인 파랑을 명시 저장했고 회사도 파랑이 되면, 표시값이 같아도 회사 기본값 따르기로 저장할 수 있다', () => {
    const company = { accent: '#3b82f6', glass: 'normal', fontSize: 'normal' } as const;
    const saved = { accent: '#3b82f6', glass: null, fontSize: null };
    expect(hasSavedTheme(saved)).toBe(true);
    expect(themeChanged(company, company, company, saved)).toBe(true);
    // 이미 회사 기본값을 따르고 있으면 바뀔 것이 없다
    expect(hasSavedTheme({ accent: null, glass: null, fontSize: null })).toBe(false);
    expect(hasSavedTheme(null)).toBe(false);
    expect(themeChanged(company, company, company, { accent: null, glass: null, fontSize: null })).toBe(false);
    expect(themeChanged(company, company, company, null)).toBe(false);
  });

  it('저장된 원본을 모르면(이전 서버) 표시값으로 비교한다', () => {
    const company = { accent: '#3b82f6', glass: 'normal', fontSize: 'normal' } as const;
    expect(themeChanged(company, company, company, undefined)).toBe(false);
    expect(themeChanged({ ...company, glass: 'strong' }, company, company, undefined)).toBe(true);
  });

  it('회사 강조색 RGB 정수와 #rrggbb 를 서로 바꾼다', () => {
    expect(rgbToHex(16742959)).toBe('#ff7a2f');
    expect(rgbToHex(0)).toBe('#000000');
    expect(hexToRgb('#ff7a2f')).toBe(16742959);
  });

  it('서버 강조색이 이상하면 제품 기본 강조색을 쓴다', () => {
    expect(safeAccent('#ABCDEF')).toBe('#abcdef');
    expect(safeAccent('red')).toBe(DEFAULT_THEME.accent);
    expect(safeAccent(undefined)).toBe(DEFAULT_THEME.accent);
  });
});
