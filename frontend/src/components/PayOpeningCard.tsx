import { useEffect, useState } from 'react';
import { LuUpload } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead } from './ui';
import { EmployeeImportDialog, type ImportWording } from './EmployeeImport';
import { readySteps, type OpeningKind, type PayOpeningApi, type PayReadiness } from '../api/payOpening';

const WORDING: Record<OpeningKind, ImportWording> = {
  months: {
    title: '올해 누계 가져오기', unit: '건', fileLabel: '올해 누계 파일',
    undoNote: '가져온 누계를 묶음째 지워요. 그 사원의 같은 해 더 늦은 달에 확정한 차수가 있으면 되돌릴 수 없어요.',
  },
  wages: {
    title: '최근 임금 가져오기', unit: '건', fileLabel: '최근 임금 파일',
    undoNote: '가져온 최근 임금 기간을 묶음째 지워요.',
  },
};

/**
 * 급여 준비 순서 안내와 중간 구독 기초 데이터 가져오기 (#422, 설계 7.1).
 * 시작 귀속월 → 급여항목 → 사원 급여 정보 → 기초 데이터 순서로 무엇이 남았는지 보여 준다(개수만, 금액 없음).
 * 기초 데이터는 우리 급여 차수가 없는 달만 받는다(서버가 겹치는 달을 거부). 실제 권한 차단은 서버가 한다.
 */
export function PayOpeningCard({ api, canWrite = true, canDelete = true, reloadKey = 0, i = 2 }: {
  api: PayOpeningApi; canWrite?: boolean; canDelete?: boolean; reloadKey?: number; i?: number;
}) {
  const [ready, setReady] = useState<PayReadiness | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState<OpeningKind | null>(null);
  const [reload, setReload] = useState(0);

  useEffect(() => {
    let alive = true;
    api.readiness().then((r) => { if (alive) { setReady(r); setError(null); } },
      (e) => { if (alive) setError(e instanceof Error ? e.message : '준비 상태를 불러오지 못했어요'); });
    return () => { alive = false; };
  }, [api, reload, reloadKey]);

  const steps = ready ? readySteps(ready) : [];
  const left = steps.filter((s) => !s.done && !s.optional).length;
  const done = () => setReload((n) => n + 1);

  return (
    <Card i={i}>
      <CardHead
        title="급여 준비 순서"
        sub={ready ? (left === 0 ? '필수 준비를 마쳤어요' : `필수 준비 ${left}단계가 남았어요`) : undefined}
        right={
          <Actions primary={(canWrite || canDelete) && <button type="button" className="btn btn--primary" onClick={() => setOpen('months')}><LuUpload /> 올해 누계 가져오기</button>}>
            {(canWrite || canDelete) && <button type="button" className="glass pill" onClick={() => setOpen('wages')}><LuUpload /> 최근 임금 가져오기</button>}
          </Actions>
        }
      />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <div className="section-stack">
        {!!ready?.gaps?.length && <p className="badge badge--amber">
          재구독 전 공백 기간 {ready.gaps.map((g) => g.from + ' ~ ' + g.to).join(', ')} 중 차수가 없는 달은
          다음 급여 확정 전에 기초 데이터로 채워 주세요. 올해 누계와 최근 임금을 각각 가져올 수 있어요.
        </p>}
        <div className="table-wrap">
          <table className="code-table table--cards" aria-label="급여 준비 순서">
            <thead><tr><th>단계</th><th>안내</th><th>상태</th></tr></thead>
            <tbody>
              {steps.map((s, n) => (
                <tr key={s.title}>
                  <td className="table__main">{n + 1}. {s.title} {s.optional && <span className="muted sm">(해당할 때만)</span>}</td>
                  <td data-label="안내" className="muted sm">{s.note}</td>
                  <td data-label="상태"><Badge tone={s.done ? 'green' : s.optional ? 'neutral' : 'amber'}>{s.done ? '완료' : '남음'}</Badge></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      </div>
      {open && (
        <EmployeeImportDialog api={api.imports[open]} wording={WORDING[open]} open canImport={canWrite} canUndo={canDelete}
          onClose={() => setOpen(null)} onDone={done} onUndone={done} />
      )}
    </Card>
  );
}
