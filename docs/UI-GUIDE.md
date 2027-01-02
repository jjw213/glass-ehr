# UI 가이드

화면을 만들거나 고칠 때 참고한다. 날짜 입력·간격·폼 컨트롤 규칙은 [`frontend-rules.md`](frontend-rules.md).

## 동작 버튼은 오른쪽 (2026-12-18 저장소 주인 결정, #336)
- **오른쪽**: 새로 고침·내려받기·엑셀 가져오기·신규 등록·추가·저장·발급처럼 누르면 실행되는 버튼.
  주요 버튼(신규 등록·저장·발급)이 맨 오른쪽, 여러 줄로 넘치면 각 줄을 오른쪽부터 채운다.
- **왼쪽 그대로**: 필터 칩(재직·입사예정·퇴직…), 검색창, 탭(`Segmented`), 입력칸.
- 앞으로 만드는 화면도 같은 규칙을 따른다.

## 부품: `Actions` (`components/ui`)
```tsx
import { Actions } from '../components/ui';

<Actions label="목록 동작" primary={<button className="btn btn--primary">신규 등록</button>}>
  <button className="glass pill">새로 고침</button>
  <button className="glass pill">목록 내려받기</button>
</Actions>
```
- `primary`는 항상 맨 뒤(맨 오른쪽)에 그린다. 보조 버튼은 `children`.
- `label`(선택)은 묶음의 접근성 이름, `className`으로 위치 클래스를 덧붙인다.
- CSS는 `.btn-row.actions`(flex-wrap + `justify-content: flex-end` + `margin-left: auto`).

## 이미 오른쪽인 곳 (따로 감싸지 않아도 됨)
- `PageHead`의 `right` — 내부에서 `Actions`로 그린다. 휴대폰 폭에서 아래 줄로 내려가도 오른쪽 끝.
- `CardHead`의 `right` — 휴대폰 폭에서 아래 줄로 내려가도 오른쪽 끝(`margin-left: auto`).
- `.form` 바로 아래 단독 버튼, `.form__actions`(모달 저장·취소), 표 칸 `td.btn-row`.

## 탭은 글자를 자르지 않는다 (2027-01-02)
- 탭(`Segmented`)은 휴대폰 폭에서 글자를 '…'로 자르지 않는다. 폭이 남으면 칸을 나눠 채우고, 모자라면 **좌우로 끌어서** 본다. 고른 탭은 가려지지 않게 자동으로 보이는 위치까지 옮긴다.
- 공통 CSS(`global.css` 휴대폰 구간의 `.seg`)와 `Segmented` 부품이 처리하므로 화면에서 따로 할 일은 없다. 탭 이름을 억지로 줄이지 말고, 탭이 많으면 `scroll`을 준다.

## 금액 입력과 사원 찾기 (2026-12-30)
- **금액은 화면 어디서나 쉼표로** 보여 준다(5,000,000). 표시는 `won()`, 입력칸은 공통 `MoneyInput`(`components/ui`): 칠 때부터 쉼표가 붙고 값은 숫자만 넘긴다. 금액 칸에 `<input type="number">`나 맨 `inputMode="numeric"` 입력을 쓰지 않는다.
- **사원은 select 로 고르지 않는다**(사원이 많아지면 끝없이 길어짐). 이름 또는 사번을 쳐서 찾는다.
  - 화면에 이미 있는 사원 중에서 거르는 필터: `EmpFilter`(`components/EmpFilter`)
  - 회사 전체에서 한 명·여러 명 고르기: `EmployeePicker`(`multiple={false}`면 한 명), 사번 칸: `EmpNoInput`
  - 사원 ID(empId) 숫자를 직접 치게 하지 않는다.
## 표 폭과 경고 문구 (2026-12-30)
- 표가 카드 폭보다 넓으면 글자를 줄이거나 한 글자씩 세로로 꺾지 않는다. `.table-wrap` 안에 두고 **가로 스크롤**로 보여 준다. 이름·사번 같은 주 칸(`.table__main`)과 머리글·숫자는 한 줄로 둔다(공통 CSS가 처리).
- 확정 막음·경고·점검 결과처럼 배지와 문구를 나열하는 목록은 `ul.notice-list`를 쓴다(점 없음, 카드 가장자리에서 띄움, 배지와 문구 사이 간격). 목록마다 따로 여백을 만들지 않는다.

