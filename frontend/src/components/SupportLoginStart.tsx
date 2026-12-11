import { useEffect, useState, type FormEvent } from 'react';
import { LuSearch, LuUserCheck } from 'react-icons/lu';
import {
  MIN_REASON_LENGTH, supportLoginApi, type SupportCandidate, type SupportEligibility, type SupportExcluded,
  type SupportLoginApi,
} from '../api/supportLogin';
import { SupportBlockedNote, useSupportBlocked } from '../state/support';
import { Card, CardHead } from './ui';

/**
 * 사용자 지원 전환 시작(#199, 관리자 USER_SUPPORT_LOGIN). 사용자 검색 → 사유 입력 → 전환.
 * 후보는 서버가 권한이 관리자보다 좁은 같은 법인 사용자만 준다. 다른 고객사 사용자는 서버가 404로 막는다.
 * 화면을 열면 관리자 본인의 자격을 먼저 묻고, 안 되면 이유·다음 할 일을 보이고 검색을 막는다(#243).
 * 검색에서 빠진 사람은 이유별 인원수만 보인다(서버가 이름·아이디를 주지 않는다).
 */
export function SupportLoginStart({ api = supportLoginApi, onStarted }: {
  api?: Pick<SupportLoginApi, 'eligibility' | 'candidates' | 'start'>; onStarted: () => void;
}) {
  const blocked = useSupportBlocked();
  const [elig, setElig] = useState<SupportEligibility | null>(null);
  const [q, setQ] = useState('');
  const [list, setList] = useState<SupportCandidate[] | null>(null);
  const [excluded, setExcluded] = useState<SupportExcluded[]>([]);
  const [sel, setSel] = useState<SupportCandidate | null>(null);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (blocked) return;
    let live = true;
    // 확인에 실패하면 막지 않는다(검색·시작 때 서버가 같은 검사를 한다).
    api.eligibility().then((e) => { if (live) setElig(e); }, () => undefined);
    return () => { live = false; };
  }, [api, blocked]);

  const denied = elig && !elig.eligible ? elig : null;
  const off = !!blocked || !!denied;

  const search = async (e: FormEvent) => {
    e.preventDefault();
    if (off || !q.trim()) return;
    setError(null);
    setSel(null);
    try {
      const r = await api.candidates(q.trim());
      setList(r.candidates);
      setExcluded(r.excluded);
    } catch (err) {
      setList(null);
      setExcluded([]);
      setError(err instanceof Error ? err.message : '검색하지 못했어요');
    }
  };

  const start = async () => {
    if (!sel || off) return;
    if (reason.trim().length < MIN_REASON_LENGTH) { setError(`사유를 ${MIN_REASON_LENGTH}자 이상 적어 주세요`); return; }
    setBusy(true);
    setError(null);
    try {
      await api.start(sel.loginId, reason.trim());
      onStarted();
    } catch (err) {
      setError(err instanceof Error ? err.message : '전환하지 못했어요');
      setBusy(false);
    }
  };

  const offTitle = blocked ?? denied?.reason ?? undefined;

  return (
    <Card i={4} className="span-3">
      <CardHead title="사용자 지원 전환" sub="사용자의 화면을 그대로 보며 문의를 확인해요. 전환한 기록은 대상자에게도 보여요" right={<LuUserCheck className="muted" />} />
      {denied && (
        <div role="status" aria-label="지원 전환을 할 수 없는 이유">
          <p className="badge badge--red">{denied.reason}</p>
          {denied.nextStep && <p className="muted sm">{denied.nextStep}</p>}
        </div>
      )}
      <form className="form" onSubmit={(e) => void search(e)} aria-label="전환할 사용자 검색">
        <label className="field">
          <span className="field__label">이름 또는 사번</span>
          <input className="input" value={q} onChange={(e) => setQ(e.target.value)} maxLength={50} autoComplete="off" disabled={off} />
        </label>
        <button className="btn btn--ghost" type="submit" disabled={off || !q.trim()} title={offTitle}><LuSearch /> 검색</button>
      </form>
      {list && list.length === 0 && <p className="muted sm">전환할 수 있는 사용자가 없어요</p>}
      {list && excluded.length > 0 && (
        <ul className="muted sm" aria-label="검색에서 빠진 사람">
          {excluded.map((x) => <li key={x.reason}>{x.label} {x.count}명 제외</li>)}
        </ul>
      )}
      {list && list.length > 0 && (
        <ul className="settings-list" aria-label="전환할 수 있는 사용자">
          {list.map((c) => (
            <li key={c.loginId}>
              <label className="grow">
                <input type="radio" name="support-subject" checked={sel?.loginId === c.loginId} onChange={() => setSel(c)} />
                {' '}<strong>{c.name}</strong> <span className="muted sm">{c.empNo}</span>
              </label>
            </li>
          ))}
        </ul>
      )}
      {sel && (
        <label className="field">
          <span className="field__label">전환 사유 ({MIN_REASON_LENGTH}자 이상, 대상자에게 보여요)</span>
          <textarea className="input" rows={2} maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
        </label>
      )}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      <div className="form__actions">
        <button className="btn btn--primary" disabled={!sel || busy || off} title={offTitle} onClick={() => void start()}>
          {sel ? `${sel.name}님으로 전환` : '전환'}
        </button>
      </div>
      <SupportBlockedNote />
    </Card>
  );
}
