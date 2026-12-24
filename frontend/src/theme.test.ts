import { describe, expect, it } from 'vitest';
import css from './styles/global.css?raw';
import { themeClass, themeStyle } from './theme';
import { DEFAULT_THEME } from './api/display';

describe('화면 테마 클래스·변수(#392)', () => {
  it('보통 유리·보통 글자는 추가 클래스가 없다', () => {
    expect(themeClass(false, DEFAULT_THEME)).toBe('theme');
    expect(themeClass(true, DEFAULT_THEME)).toBe('theme night');
  });

  it('유리 진하기·글자 크기는 .theme 의 클래스로 바꾼다', () => {
    expect(themeClass(false, { ...DEFAULT_THEME, glass: 'strong', fontSize: 'large' })).toBe('theme glass-strong font-large');
    expect(themeClass(true, { ...DEFAULT_THEME, glass: 'clear' })).toBe('theme night glass-clear');
  });

  it('강조색은 --accent, 그 위 글자는 --on-accent 로 넣는다', () => {
    expect(themeStyle({ ...DEFAULT_THEME, accent: '#eab308' })).toEqual({ '--accent': '#eab308', '--on-accent': '#000000' });
    expect(themeStyle({ ...DEFAULT_THEME, accent: 'oops' })).toMatchObject({ '--accent': DEFAULT_THEME.accent });
  });

  it('CSS 의 글자 크기는 모두 --fs 배율을 따른다(글자 크게가 모든 화면에 적용)', () => {
    const fixed = css.match(/font-size:\s*[0-9.]+(px|rem|em)/g) ?? [];
    expect(fixed).toEqual([]);
    expect(css).toMatch(/\.theme\.font-large\s*\{\s*--fs:/);
    expect(css).toMatch(/\.theme\.glass-strong\s*\{/);
    expect(css).toMatch(/\.theme\.glass-clear\s*\{/);
  });

  it('글자 크게에서도 360px 폭을 넘기지 않게 300px 이상 고정 최소 폭·400px 이상 고정 폭을 쓰지 않는다', () => {
    const body = css.replace(/@media[^{]*\{/g, '');
    expect(body.match(/min-width:\s*[3-9][0-9]{2}px/g) ?? []).toEqual([]);
    expect(body.match(/(^|[\s;{])width:\s*[4-9][0-9]{2}px/g) ?? []).toEqual([]);
  });
});
