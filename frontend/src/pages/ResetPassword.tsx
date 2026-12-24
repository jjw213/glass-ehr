// 비밀번호 재설정 화면(#257). 메일 링크 주소 /reset-password?token=… 로 들어오는 로그인 전 공개 화면이다.
// 고객사 세션·저장소를 쓰지 않는다. 토큰은 읽은 뒤 주소창·방문 기록에서 지운다.
import { useEffect, useState, type FormEvent } from 'react';
import { ApiError } from '../api/types';
import { Actions } from '../components/ui/Actions';
import { checkResetPassword, type PasswordResetApi, type ResetRule } from '../api/passwordReset';

function readToken(): string {
  const token = new URLSearchParams(window.location.search).get('token') ?? '';
  if (token) window.history.replaceState(null, '', window.location.pathname);
  return token;
}

export function ResetPassword({ api }: { api: PasswordResetApi }) {
  const [token] = useState(readToken);
  // undefined = 확인 중, null = 쓸 수 없는 링크
  const [rule, setRule] = useState<ResetRule | null | undefined>(undefined);
  const [invalid, setInvalid] = useState('');
  const [next, setNext] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);

  useEffect(() => {
    let active = true;
    if (!token) { setRule(null); setInvalid('링크가 올바르지 않아요. 비밀번호 찾기를 다시 해 주세요'); return; }
    api.rule(token).then(
      (r) => { if (active) setRule(r); },
      (ex) => {
        if (!active) return;
        setRule(null);
        setInvalid(ex instanceof ApiError ? ex.message : '링크를 확인하지 못했어요');
      },
    );
    return () => { active = false; };
  }, [api, token]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!rule || busy) return;
    const problem = checkResetPassword(rule, next, confirm);
    if (problem) { setError(problem); return; }
    setBusy(true);
    setError('');
    try {
      await api.confirm(token, next);
      setDone(true);
    } catch (ex) {
      if (ex instanceof ApiError && ex.code === 'INVALID_TOKEN') { setRule(null); setInvalid(ex.message); }
      else setError(ex instanceof Error ? ex.message : '비밀번호를 바꾸지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  const toLogin = <a className="btn" href="/">로그인 화면으로</a>;

  if (done) {
    return (
      <main className="ops-login glass" aria-label="비밀번호 재설정 완료">
        <h1>비밀번호를 바꿨어요</h1>
        <p role="status">새 비밀번호로 다시 로그인해 주세요. 다른 기기의 로그인도 모두 끝냈어요.</p>
        <Actions primary={toLogin} />
      </main>
    );
  }

  return (
    <main className="ops-login glass">
      <h1>새 비밀번호 정하기</h1>
      {rule === undefined ? (
        <p className="muted" role="status">링크를 확인하는 중이에요…</p>
      ) : rule === null ? (
        <>
          <p className="badge badge--red" role="alert">{invalid}</p>
          <Actions primary={toLogin} />
        </>
      ) : (
        <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="새 비밀번호">
          <p className="muted sm">{rule.text}. 로그인 아이디와 같은 값은 쓸 수 없어요.</p>
          <label className="field">
            <span className="field__label">새 비밀번호({rule.minLength}자 이상)</span>
            <input className="input" type="password" aria-label="새 비밀번호" autoComplete="new-password"
              value={next} onChange={(e) => setNext(e.target.value)} />
          </label>
          <label className="field">
            <span className="field__label">새 비밀번호 확인</span>
            <input className="input" type="password" aria-label="새 비밀번호 확인" autoComplete="new-password"
              value={confirm} onChange={(e) => setConfirm(e.target.value)} />
          </label>
          {error && <p className="badge badge--red" role="alert">{error}</p>}
          <Actions primary={<button className="btn btn--primary" type="submit" disabled={busy}>비밀번호 바꾸기</button>}>
            <a className="btn" href="/">로그인 화면으로</a>
          </Actions>
        </form>
      )}
    </main>
  );
}
