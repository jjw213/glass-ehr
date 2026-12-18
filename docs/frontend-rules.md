# 프론트엔드 화면 규칙 (#259)

새 화면과 화면 수정은 처음부터 아래를 따른다. (`CLAUDE.md`·`AGENTS.md`는 보호 경로라 여기에 적는다.)

## 날짜·시간·월 입력
- `<input type="date|time|month|datetime-local">`을 새로 쓰지 않는다. `components/ui`의 부품을 쓴다.
  - `DateField` — 값 `'YYYY-MM-DD'`, 달력(react-day-picker v9, 스타일은 `global.css`의 `.rdp-*`)
  - `TimeField` — 값 `'HH:mm'`, 시·분 목록, `step`(분 단위, 기본 1)
  - `MonthField` — 값 `'YYYY-MM'`, 연도 이동 + 12개월
- 공통 속성: `value`, `onChange(value: string)`(빈 값은 `''`), `min`, `max`, `disabled`, `required`, `id`, `name`, `aria-label`.
  `<label className="field">` 안에 두면 레이블이 연결된다.
- 휴대폰 폭(599px 이하)에서는 아래에서 올라오는 시트로 열린다. 키보드: 화살표·Enter·Esc.
- 날짜+시간(`datetime-local`)은 `DateField`와 `TimeField`를 나란히 쓴다.
- 남은 기본 입력(46곳)은 화면별 적용 이슈에서 바꾼다.

## 간격 (`global.css`의 `.theme` 변수)
- `--gap-card`: 카드·위젯 사이 세로 간격(데스크톱 20px, 모바일 14px). `.grid`와 `.page > .card`가 이미 쓴다.
- `--gap-btn`: 가로로 나란한 버튼 사이(8px).
- `--gap-field`: 입력 칸 사이.
- `--search-max`: 검색창 최대 너비(420px, 모바일 100%).
- 새 CSS에 간격을 숫자로 쓰지 말고 이 변수를 쓴다.

## 버튼
- 가로로 나란한 버튼 묶음 컨테이너에는 `.btn-row`를 붙인다(표 칸 `td`에도 쓸 수 있음).
- 버튼은 내용 너비. 전체 폭 버튼은 `.btn--block`으로 명시한 곳만.
- 동작 버튼은 오른쪽 정렬, 묶음은 `Actions` 부품(#336). 자세한 규칙은 [`UI-GUIDE.md`](UI-GUIDE.md).

## 폼 컨트롤
- 체크박스·라디오·`select.input`·`Toggle`은 `global.css`가 공통 모양(테두리 대비 4.5:1 이상, 선택 시 강조색, 키보드 포커스 링)을 입힌다.
  화면에서 `accent-color`·`width/height`로 따로 꾸미지 않는다.
- 주간·야간(설정 > 야간 모드) 둘 다 확인한다.
