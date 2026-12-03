import { useState, type FormEvent } from 'react';
import { LuSearch, LuUserCheck } from 'react-icons/lu';
import {
  MIN_REASON_LENGTH, reloadApp, supportLoginApi, type SupportCandidate, type SupportLoginApi,
} from '../api/supportLogin';
import { SupportBlockedNote, useSupportBlocked } from '../state/support';
import { Card, CardHead } from './ui';

/**
 * 사용자 지원 전환 시작(#199, 관리자 USER_SUPPORT_LOGIN). 사용자 검색 → 사유 입력 → 전환.
 * 후보는 서버가 권한이 관리자보다 좁은 같은 법인 사용자만 준다. 다른 고객사 사용자는 서버가 404로 막는다.
 */
export function SupportLoginStart({ api = supportLoginApi, onStarted = reloadApp }: {
  api?: Pick<SupportLoginApi, 'candidates' | 'start'>; onStarted?: () => void;
}) {
  const blocked = useSupportBlocked();
  const [q, setQ] = useState('');
  const [list, setList] = useState<SupportCandidate[] | null>(null);
  const [sel, setSel] = useState<SupportCandidate | null>(null);
  const [reason, setReason] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const search = async (e: FormEvent) => {
    e.preventDefault();
    if (blocked || !q.trim()) return;
    setError(null);
    setSel(null);
    try { setList(await api.candidates(q.trim())); } catch (err) { setList(null); setError(err instanceof Error ? err.message : '검색하지 못했어요'); }
  };

  const start = async () => {
    if (!sel || blocked) return;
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

  return (
    <Card i={4} className="span-3">
      <CardHead title="사용자 지원 전환" sub="사용자의 화면을 그대로 보며 문의를 확인해요. 전환한 기록은 대상자에게도 보여요" right={<LuUserCheck className="muted" />} />
      <form className="form" onSubmit={(e) => void search(e)} aria-label="전환할 사용자 검색">
        <label className="field">
          <span className="field__label">이름 또는 사번</span>
          <input className="input" value={q} onChange={(e) => setQ(e.target.value)} maxLength={50} autoComplete="off" disabled={!!blocked} />
        </label>
        <button className="btn btn--ghost" type="submit" disabled={!!blocked || !q.trim()} title={blocked ?? undefined}><LuSearch /> 검색</button>
      </form>
      {list && list.length === 0 && <p className="muted sm">전환할 수 있는 사용자가 없어요</p>}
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
        <button className="btn btn--primary" disabled={!sel || busy || !!blocked} title={blocked ?? undefined} onClick={() => void start()}>
          {sel ? `${sel.name}님으로 전환` : '전환'}
        </button>
      </div>
      <SupportBlockedNote />
    </Card>
  );
}
