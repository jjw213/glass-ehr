import type { ReactNode } from 'react';
import { useReadOnly } from '../../state/readOnly';

/**
 * 동작 버튼 묶음(#336). 새로 고침·내려받기·가져오기·추가·저장·발급처럼 누르면 실행되는 버튼은 오른쪽에 둔다.
 * - `primary`(신규 등록·저장·발급 같은 주요 버튼)는 항상 맨 뒤 = 맨 오른쪽에 그린다.
 * - 줄이 넘치면 각 줄을 오른쪽부터 채운다(`.actions`: flex-wrap + justify-content: flex-end).
 * 필터 칩·검색창·탭·입력칸은 여기에 넣지 않는다(왼쪽 유지).
 * - 읽기 전용 모듈의 화면(#428)에서는 `primary`(저장·추가)를 그리지 않는다. 새로 고침·내려받기(children)는 그대로.
 */
export function Actions({ children, primary, className, label, queryPrimary, finalClose }: {
  children?: ReactNode;
  primary?: ReactNode;
  /** primary 가 조회·불러오기(데이터를 바꾸지 않음)면 true — 읽기 전용 화면에서도 보인다 */
  queryPrimary?: boolean;
  /**
   * 읽기 전용 기간에도 서버가 허용하는 마지막 달 마감 쓰기(#430: 근태 월 단계 진행·담당자 수정)면 true — primary 를 보인다.
   * 종료일이 속한 달까지인지는 서버가 다시 검사한다(@FinalCloseWrite).
   */
  finalClose?: boolean;
  className?: string;
  /** 묶음의 접근성 이름(선택) */
  label?: string;
}) {
  const readOnly = useReadOnly();
  return (
    <div className={['btn-row', 'actions', className].filter(Boolean).join(' ')} role="group" aria-label={label}>
      {children}
      {readOnly && !queryPrimary && !finalClose ? null : primary}
    </div>
  );
}
