import type { ReactNode } from 'react';

/**
 * 동작 버튼 묶음(#336). 새로 고침·내려받기·가져오기·추가·저장·발급처럼 누르면 실행되는 버튼은 오른쪽에 둔다.
 * - `primary`(신규 등록·저장·발급 같은 주요 버튼)는 항상 맨 뒤 = 맨 오른쪽에 그린다.
 * - 줄이 넘치면 각 줄을 오른쪽부터 채운다(`.actions`: flex-wrap + justify-content: flex-end).
 * 필터 칩·검색창·탭·입력칸은 여기에 넣지 않는다(왼쪽 유지).
 */
export function Actions({ children, primary, className, label }: {
  children?: ReactNode;
  primary?: ReactNode;
  className?: string;
  /** 묶음의 접근성 이름(선택) */
  label?: string;
}) {
  return (
    <div className={['btn-row', 'actions', className].filter(Boolean).join(' ')} role="group" aria-label={label}>
      {children}
      {primary}
    </div>
  );
}
