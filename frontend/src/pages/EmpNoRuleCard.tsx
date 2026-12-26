import { useEffect, useState } from 'react';
import {
  DEFAULT_EMP_NO_PATTERN, empNoRuleProblems, empNoSample, type EmpNoRuleApi, type EmpNoRuleView,
} from '../api/empNoRule';
import { Badge, Card, CardHead } from '../components/ui';
import { Actions } from '../components/ui/Actions';
import { seoulToday } from '../lib/orgTree';

const PRESETS: { label: string; pattern: string; digits: number }[] = [
  { label: '사업장-연도-순번', pattern: DEFAULT_EMP_NO_PATTERN, digits: 3 },
  { label: '연도+순번', pattern: '{YYYY}{SEQ}', digits: 3 },
  { label: '영문+연도2자리+순번', pattern: 'E{YY}{SEQ}', digits: 4 },
  { label: '순번만', pattern: 'E{SEQ}', digits: 5 },
];

/**
 * 회사 설정 › 사번 규칙(V143). 법인마다 사번 형식을 정한다. 저장하면 그 뒤 등록하는 사원부터 적용되고 이미 있는 사번은 그대로다.
 * 법인이 다르면 사번이 같아도 된다. 형식 검사는 화면에서 미리 보여 주고 서버가 다시 한다.
 */
export function EmpNoRuleCard({ api, toast }: { api: EmpNoRuleApi; toast: (text: string) => void }) {
  const [view, setView] = useState<EmpNoRuleView | null>(null);
  const [pattern, setPattern] = useState('');
  const [digits, setDigits] = useState(3);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const year = Number(seoulToday().slice(0, 4));

  useEffect(() => {
    let alive = true;
    api.get().then((v) => { if (!alive) return; setView(v); setPattern(v.pattern); setDigits(v.seqDigits); },
      (e: unknown) => { if (alive) setError(e instanceof Error ? e.message : '사번 규칙을 불러오지 못했어요'); });
    return () => { alive = false; };
  }, [api]);

  const problems = empNoRuleProblems(pattern, digits);
  const changed = view !== null && (pattern.trim() !== view.pattern || digits !== view.seqDigits);
  const save = async (p: string, d: number) => {
    setBusy(true);
    setError(null);
    try {
      const v = await api.save(p, d);
      setView(v); setPattern(v.pattern); setDigits(v.seqDigits);
      toast(`사번 규칙을 저장했어요. 다음 등록부터 ${v.sample} 처럼 매겨요`);
    } catch (e) { setError(e instanceof Error ? e.message : '저장하지 못했어요'); } finally { setBusy(false); }
  };

  return (
    <Card i={1}>
      <CardHead title="사번 규칙" sub="새로 등록하는 사원의 사번을 이 형식으로 매겨요. 이미 있는 사번은 바뀌지 않아요" />
      {view === null ? <p className="muted">{error ?? '불러오는 중…'}</p> : (
        <div className="form-stack">
          <p aria-label="지금 사번 규칙"><b>지금 규칙</b> <code>{view.pattern}</code> · 순번 {view.seqDigits}자리 · 예: <b>{view.sample}</b>{' '}
            <Badge tone={view.custom ? 'neutral' : 'blue'}>{view.custom ? '회사가 정함' : '기본값'}</Badge></p>
          <div className="chips" role="group" aria-label="자주 쓰는 형식">
            {PRESETS.map((p) => (
              <button key={p.label} type="button" className="glass pill" onClick={() => { setPattern(p.pattern); setDigits(p.digits); setError(null); }}>{p.label}</button>
            ))}
          </div>
          <div className="form form--filters" role="group" aria-label="사번 규칙 정하기">
            <label className="field"><span className="field__label">형식</span>
              <input className="input" value={pattern} maxLength={40} autoComplete="off" spellCheck={false}
                onChange={(e) => { setPattern(e.target.value); setError(null); }} /></label>
            <label className="field"><span className="field__label">순번 자릿수</span>
              <select className="input" value={digits} onChange={(e) => setDigits(Number(e.target.value))}>
                {[1, 2, 3, 4, 5, 6].map((n) => <option key={n} value={n}>{n}자리</option>)}
              </select></label>
            <Actions label="사번 규칙 동작" primary={(
              <button type="button" className="btn btn--primary" disabled={busy || !changed || problems.length > 0}
                onClick={() => { void save(pattern.trim(), digits); }}>저장</button>
            )}>
              {view.custom && <button type="button" className="btn btn--ghost" disabled={busy} onClick={() => { void save('', 3); }}>기본값으로</button>}
            </Actions>
          </div>
          {problems.length > 0
            ? <ul className="badge badge--amber" role="alert" aria-label="형식 문제">{problems.map((p) => <li key={p}>{p}</li>)}</ul>
            : <p className="sm" aria-label="예시 사번">예시: <b>{empNoSample(pattern, digits, year)}</b> (사업장 S01, {year}년 입사 첫 번째)</p>}
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          <p className="muted sm">{'{YYYY}'} 입사연도 · {'{YY}'} 연도 뒤 2자리 · {'{SITE}'} 사업장코드 · {'{SEQ}'} 순번. 나머지는 영문·숫자·. _ - 만 쓸 수 있어요.
            순번은 형식에 들어 있는 범위마다 1부터 세요(예: {'{YYYY}{SEQ}'}는 연도마다, 사업장이 달라도 하나로). 법인이 다르면 사번이 같아도 돼요.</p>
        </div>
      )}
    </Card>
  );
}
