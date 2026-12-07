import { describe, expect, it } from 'vitest';
import { avatarText, greetingName } from './avatarText';

describe('avatarText', () => {
  it('한글 3자는 성을 뺀 2자', () => expect(avatarText('장진우')).toBe('진우'));
  it('한글 4자는 뒤 2자', () => expect(avatarText('남궁민수')).toBe('민수'));
  it('한글 2자는 그대로', () => expect(avatarText('김수')).toBe('김수'));
  it('숫자가 섞이면 앞 2글자', () => expect(avatarText('예시사원01')).toBe('예시'));
  it('영문 두 단어는 머리글자', () => expect(avatarText('John Kim')).toBe('JK'));
  it('빈 값은 ?', () => {
    expect(avatarText('')).toBe('?');
    expect(avatarText('   ')).toBe('?');
    expect(avatarText(undefined)).toBe('?');
  });
  it('앞뒤 공백은 지우고 규칙 적용', () => {
    expect(avatarText('  장진우 ')).toBe('진우');
    expect(avatarText(' john  kim ')).toBe('JK');
    expect(avatarText('홍 길동')).toBe('홍길');
  });
  it('한글 5자 이상은 앞 2글자', () => expect(avatarText('가나다라마')).toBe('가나'));
});

describe('greetingName', () => {
  it('한글 이름은 아바타와 같은 이름 부분', () => {
    expect(greetingName('장진우')).toBe('진우');
    expect(greetingName('남궁민수')).toBe('민수');
  });
  it('그 밖은 전체 이름', () => {
    expect(greetingName(' 예시사원01 ')).toBe('예시사원01');
    expect(greetingName('John Kim')).toBe('John Kim');
  });
});
