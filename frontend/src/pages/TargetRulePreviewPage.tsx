import { useId, useState } from 'react';
import { LuShieldAlert } from 'react-icons/lu';
import type { CodeApi } from '../api/codes';
import type { OrgApi } from '../api/org';
import { EMPTY_TARGET_RULE, type TargetRule, type TargetRuleApi } from '../api/targetRules';
import { TargetRuleEditor } from '../components/TargetRuleEditor';
import { Card, CardHead, PageHead } from '../components/ui';
import { seoulToday } from '../lib/orgTree';
import { canPreviewTargets } from '../nav';
import { useData } from '../state/store';

/**
 * 시스템관리 > 대상자 조건 미리보기(#213, 저장소 주인 결정). TargetRuleEditor 를 쓰는 첫 화면.
 * 조건을 저장할 테이블(급여 항목·신청서 양식 등)이 아직 없어 저장하지 않고, 기준일 인원 수·명단만 확인한다.
 * 권한은 미리보기 API 와 같다(EMP_READ_ALL·EMP_WRITE·CODE_WRITE 중 하나, 명단은 EMP_READ_ALL 일 때만 — 서버가 정한다).
 */
export function TargetRulePreviewPage() {
  const { me } = useData();
  if (!canPreviewTargets(me.permissions)) {
    return (
      <>
        <PageHead title="대상자 조건 미리보기" />
        <Card i={1}>
          <CardHead title="볼 수 있는 권한이 없어요" sub="사원 조회·사원 관리·공통코드 관리 권한 중 하나가 필요해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <TargetRulePreview />;
}

export function TargetRulePreview({ api, orgApi, codeApi, today = seoulToday() }: {
  api?: TargetRuleApi; orgApi?: OrgApi; codeApi?: CodeApi; today?: string;
}) {
  const [rule, setRule] = useState<TargetRule>(EMPTY_TARGET_RULE);
  const [date, setDate] = useState(today);
  const dateId = useId();
  return (
    <>
      <PageHead title="대상자 조건 미리보기" sub="조건을 만들어 기준일에 해당하는 사원 수를 확인해요. 여기서는 저장하지 않아요." />
      <Card i={1}>
        <CardHead title="조건" sub="묶음끼리는 '또는', 묶음 안 조건끼리는 '그리고'로 계산해요" right={
          <label htmlFor={dateId} className="field">
            기준일{' '}
            <input id={dateId} type="date" value={date} required onChange={(e) => { if (e.target.value) setDate(e.target.value); }} />
          </label>
        } />
        <TargetRuleEditor value={rule} onChange={setRule} date={date} api={api} orgApi={orgApi} codeApi={codeApi} />
        <p>
          <button type="button" className="btn btn--ghost" disabled={rule === EMPTY_TARGET_RULE} onClick={() => setRule(EMPTY_TARGET_RULE)}>조건 모두 지우기</button>
        </p>
      </Card>
    </>
  );
}
