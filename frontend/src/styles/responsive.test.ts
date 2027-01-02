import { describe, expect, it } from 'vitest';
import css from './global.css?raw';

/**
 * #260 반응형 틀. jsdom 은 레이아웃을 계산하지 않아 가로 넘침을 직접 잴 수 없으므로,
 * 넘침을 막는 공통 규칙이 제자리(휴대폰 ≤640px 블록·전역)에 있는지 검사한다.
 */
const block = (query: string) => {
  const start = css.indexOf(`@media ${query} {`);
  expect(start).toBeGreaterThan(-1);
  // 다음 최상위 @media 전까지
  const next = css.indexOf('\n@media', start + 1);
  return css.slice(start, next === -1 ? undefined : next);
};

describe('휴대폰 반응형 틀 (#260)', () => {
  const phone = block('(max-width: 640px)');

  it('레일을 숨기고 상단 띠를 보이며 본문은 좌우 12px 전체 폭', () => {
    expect(css).toMatch(/\.m-bar \{\s*display: none;/);
    expect(phone).toContain('.rail, .rail-tip { display: none; }');
    expect(phone).toContain('.m-bar { display: flex; }');
    expect(phone).toMatch(/\.shell--mobile \.page \{\s*padding: calc\(72px \+ env\(safe-area-inset-top\)\) calc\(12px \+ env\(safe-area-inset-right\)\)/);
  });

  it('표: 머리글·짧은 값 줄바꿈 금지, 한글 단어 중간 꺾임 금지, 가로 스크롤 틀', () => {
    expect(css).toContain('.code-table th, .emp-table th, .weekly-table th { white-space: nowrap; }');
    expect(css).toContain('.code-table td, .emp-table td, .weekly-table td { word-break: keep-all; }');
    expect(css).toContain('.table-wrap { max-width: 100%; overflow-x: auto;');
    expect(phone).toContain('.code-table:not(.table--cards), .weekly-table {');
    expect(phone).toContain('display: block; max-width: 100%; overflow-x: auto;');
  });

  it('표 카드(.table--cards): 머리글 숨김, td[data-label] 칸 이름, 버튼 묶음은 맨 아래 줄', () => {
    expect(phone).toContain('.table--cards thead { display: none; }');
    expect(phone).toContain(".table--cards td[data-label]::before { content: attr(data-label) ' ';");
    expect(phone).toContain('.table--cards td.btn-row { display: flex; flex: 1 0 100%;');
  });

  it('탭은 줄바꿈 없이 칸 폭 안에서 같은 너비', () => {
    expect(css).toContain('.seg button { white-space: nowrap; }');
    expect(phone).toContain('.seg { max-width: 100%; grid-template-columns: repeat(var(--n), minmax(0, 1fr)); }');
  });

  it('일반 탭은 가장 긴 이름에 맞춘 균등 열을 스크롤하고 scroll 탭은 내용 폭을 쓴다', () => {
    expect(phone).toMatch(/\.seg:not\(\.seg--scroll\) > \.seg__options \{\s*display: grid; grid-template-columns: inherit; gap: inherit; flex: 1 0 max-content;/);
  });

  it('탭은 줄바꿈·말줄임 없이, 남으면 나눠 채우고 모자라면 좌우로 끌어서 본다(2027-01-02)', () => {
    expect(css).toContain('.seg button { white-space: nowrap; }');
    expect(phone).toMatch(/\.seg \{ display: inline-flex; max-width: 100%; overflow-x: auto;/);
    expect(phone).toContain('.seg button, .seg--sm button { flex: 1 0 auto;');
    expect(phone).not.toMatch(/\.seg[^{]*\{[^}]*text-overflow: ellipsis/);
  });

  it('카드·화면 머리: 넘치면 오른쪽 버튼을 아래 줄로', () => {
    expect(phone).toContain('.card-head { flex-wrap: wrap; }');
    expect(phone).toContain('.page-head > div:first-child { flex: 1 1 100%; min-width: 0; }');
  });

  it('입력·검색창이 카드 밖으로 나가지 않게', () => {
    expect(css).toContain('fieldset { min-width: 0; }');
    expect(css).toContain('.input { max-width: 100%; }');
  });

  it('641~899px 는 지금처럼 레일(데스크톱·태블릿 규칙은 그대로)', () => {
    expect(block('(max-width: 899px)')).not.toContain('.m-bar');
  });
});

describe('신청서 양식 빌더·대상자 조건 (#270)', () => {
  it('대상자 조건 fieldset 의 legend 는 한 줄, 버튼은 내용 너비', () => {
    expect(css).toMatch(/\.target-group > legend, \.target-emps > legend \{\s*white-space: nowrap;[^}]*inline-size: max-content; max-inline-size: 100%;/);
    expect(css).toContain('.target-editor > .btn, .target-preview > .btn { justify-self: start; }');
  });

  it('칸 구성: 목록 점 없음, 데스크톱 3열, 휴대폰 한 열', () => {
    const phoneBuilderStart = css.lastIndexOf('@media (max-width: 640px)');
    const phoneBuilder = css.slice(phoneBuilderStart);

    expect(css).toMatch(/\.form-builder__palette \{ list-style: none;/);
    expect(css).toMatch(/\.form-builder__fields \{ list-style: none;/);
    expect(css).toMatch(/\.form-builder \{\s*display: grid; grid-template-columns: minmax\(140px, 180px\) minmax\(0, 1\.2fr\) minmax\(0, 1fr\);/);
    expect(phoneBuilder).toContain('.form-builder { grid-template-columns: minmax(0, 1fr); }');
    expect(phoneBuilderStart).toBeGreaterThan(css.indexOf('.form-builder {\n  display: grid;'));
    // 좁은 데스크톱 규칙은 휴대폰 한 열을 덮지 않도록 641px 부터
    expect(css).toContain('@media (min-width: 641px) and (max-width: 1180px) {');
  });
});

describe('공통코드 카드 (휴대폰, 2026-12-25)', () => {
  it('사용처·사용 토글·수정/삭제를 맨 아래 한 줄로 모으고 토글부터 오른쪽에 붙인다', () => {
    const phone = css.slice(css.indexOf('@media (max-width: 640px) {'));
    expect(phone).toContain('.code-table--codes.table--cards td.code-table__actions { order: 10; flex: 0 0 auto;');
    expect(phone).toContain('.code-table--codes.table--cards td.code-table__toggle { margin-left: auto; }');
    // 근무 패턴·휴일·급여 입력 등 다른 code-table 카드의 버튼 줄(flex: 1 0 100%)은 건드리지 않는다
    expect(phone).not.toContain('.code-table.table--cards td.code-table__actions');
  });
});
