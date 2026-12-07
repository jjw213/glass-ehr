/**
 * 아바타·인사말에 쓰는 이름 글자 규칙 (#258, 저장소 주인 결정 2026-12-07).
 * - 앞뒤 공백 제거
 * - 한글만 2자 → 그대로, 3자 → 성을 뺀 2자, 4자 → 뒤 2자
 * - 그 밖: 영문 두 단어 이상 → 앞 두 단어 머리글자(대문자), 아니면 공백을 뺀 앞 2글자
 * - 빈 이름 → "?"
 */
const HANGUL_ONLY = /^[가-힣]+$/;
const LATIN_WORD = /^[A-Za-z][A-Za-z'.-]*$/;

/** 한글만 2~4자인 이름의 '부르는 이름' 부분. 해당하지 않으면 null. */
function koreanGivenName(name: string): string | null {
  if (!HANGUL_ONLY.test(name)) return null;
  if (name.length === 2) return name;
  if (name.length === 3) return name.slice(1);
  if (name.length === 4) return name.slice(2);
  return null;
}

export function avatarText(raw: string | null | undefined): string {
  const name = (raw ?? '').trim();
  if (!name) return '?';
  const given = koreanGivenName(name);
  if (given) return given;
  const words = name.split(/\s+/);
  if (words.length >= 2 && words.every((w) => LATIN_WORD.test(w))) {
    return (words[0][0] + words[1][0]).toUpperCase();
  }
  return Array.from(name.replace(/\s+/g, '')).slice(0, 2).join('');
}

/** 인사말용 이름: 한글 2~4자는 아바타와 같은 이름 부분, 그 밖은 앞뒤 공백을 뺀 전체 이름. */
export function greetingName(raw: string | null | undefined): string {
  const name = (raw ?? '').trim();
  return koreanGivenName(name) ?? name;
}
