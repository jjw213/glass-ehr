import { useCallback, useEffect, useState } from 'react';
import { LuPlus, LuX } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, TimeField } from '../components/ui';
import {
  BATCH_MAX_TIMES, BATCH_STATUS_LABEL, validateTimes, type BatchView, type WorkSummaryBatchApi,
} from '../api/workSummaryBatch';

const at = (s: string | null) => (s ? s.replace('T', ' ').slice(0, 16) : '—');

/**
 * 근무 집계 배치 카드(#313, 시스템관리 > 근태 실적 기준). 사용 여부와 하루 실행 시각(1~6개, 서울 시각)을 정하고
 * 최근 실행 기록을 본다. 각 실행은 전날 하루를 재직 사원 전체로 다시 집계한다(마감된 근태 월은 건너뜀).
 */
export function WorkSummaryBatchCard({ api, toast }: { api: WorkSummaryBatchApi; toast: (text: string) => void }) {
  const [view, setView] = useState<BatchView | null>(null);
  const [enabled, setEnabled] = useState(true);
  const [times, setTimes] = useState<string[]>([]);
  const [adding, setAdding] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const apply = useCallback((v: BatchView) => {
    setView(v); setEnabled(v.setting.enabled); setTimes(v.setting.times); setError(null);
  }, []);

  useEffect(() => {
    let alive = true;
    api.get().then((v) => { if (alive) apply(v); }, (e: unknown) => toast(e instanceof Error ? e.message : '근무 집계 배치를 불러오지 못했어요'));
    return () => { alive = false; };
  }, [api, apply, toast]);

  const add = () => {
    if (!adding) return;
    const next = [...times, adding].sort();
    const err = validateTimes(next);
    if (err) { setError(err); return; }
    setTimes(next); setAdding(''); setError(null);
  };

  const save = async () => {
    const err = validateTimes(times);
    if (err) { setError(err); return; }
    setSaving(true);
    try {
      apply(await api.save(enabled, times));
      toast('근무 집계 배치 설정을 저장했어요');
    } catch (e) {
      setError(e instanceof Error ? e.message : '저장하지 못했어요');
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card i={2}>
      <CardHead title="근무 집계 배치"
        sub="정한 시각마다 전날 하루의 근무 집계를 재직 사원 전체로 다시 계산해요. 마감된 근태 월은 건너뛰어요" />
      {view === null ? <p className="muted code-empty">불러오는 중…</p> : (
        <div className="form">
          <label className="field">
            <input type="checkbox" aria-label="근무 집계 배치 사용" checked={enabled} onChange={(e) => setEnabled(e.target.checked)} />
            <span className="field__label">사용 (끄면 자동으로 다시 집계하지 않아요)</span>
          </label>
          <div className="field">
            <span className="field__label">실행 시각 (서울 시각, 하루 1~{BATCH_MAX_TIMES}회)</span>
            <ul className="batch-times" aria-label="실행 시각">
              {times.map((t) => (
                <li key={t}>{t}
                  <button type="button" className="btn btn--ghost icon-only" aria-label={`${t} 삭제`}
                    onClick={() => { setTimes(times.filter((x) => x !== t)); setError(null); }}><LuX /></button>
                </li>
              ))}
            </ul>
            <div className="btn-row">
              <TimeField aria-label="추가할 실행 시각" value={adding} onChange={setAdding} />
              <button type="button" className="btn btn--ghost" onClick={add} disabled={!adding || times.length >= BATCH_MAX_TIMES}>
                <LuPlus /> 시각 추가
              </button>
            </div>
          </div>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          <Actions primary={<button type="button" className="btn btn--primary" disabled={saving} onClick={() => void save()}>저장</button>} />
          {view.setting.updatedBy && <p className="muted sm">마지막 변경: {view.setting.updatedBy} · {at(view.setting.updatedAt)}</p>}
          <h3 className="sm">최근 실행 기록</h3>
          {view.runs.length === 0 ? <p className="muted code-empty">실행 기록이 없어요</p> : (
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="근무 집계 배치 실행 기록">
                <thead><tr><th>대상일</th><th>시각</th><th>상태</th><th className="num">처리·실패·건너뜀</th><th className="hide-sm">시작·끝</th></tr></thead>
                <tbody>
                  {view.runs.map((r) => (
                    <tr key={r.runId}>
                      <td className="table__main" data-label="대상일">{r.targetDate}</td>
                      <td data-label="시각">{r.slot}</td>
                      <td data-label="상태"><Badge tone={r.status === 'FAILED' ? 'red' : r.status === 'RUNNING' ? 'amber' : r.failed > 0 ? 'amber' : 'blue'}>{BATCH_STATUS_LABEL[r.status]}</Badge>
                        {r.message && <span className="muted sm"> {r.message}</span>}</td>
                      <td className="num" data-label="처리·실패·건너뜀">{r.processed} · {r.failed} · {r.skipped} / {r.targets}명</td>
                      <td className="hide-sm sm" data-label="시작·끝">{at(r.startedAt)} ~ {at(r.finishedAt)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </div>
      )}
    </Card>
  );
}
