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
