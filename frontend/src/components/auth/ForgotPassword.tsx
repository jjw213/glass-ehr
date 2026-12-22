// 로그인 화면 비밀번호 찾기(#257): 회사·아이디 → "등록된 메일이 있으면 링크를 보냈어요". 발송 기능이 꺼져 있으면 관리자 안내.
import { useEffect, useState, type FormEvent } from 'react';
import { LuArrowLeft, LuBuilding2, LuLoaderCircle, LuUser } from 'react-icons/lu';
import type { EnterCompany } from '../../api';
import { ApiError } from '../../api/types';
import { RESET_DISABLED_MESSAGE, type PasswordResetApi } from '../../api/passwordReset';

interface Props {
  api: PasswordResetApi;
  /** 로그인 화면과 같은 회사(법인) 목록과 선택값 */
  companies: EnterCompany[];
  enterCd: string;
  /** 로그인 화면에 입력해 둔 아이디(있으면 채워 둔다) */
  loginId: string;
  onBack: () => void;
}

export function ForgotPassword({ api, companies, enterCd: initialEnter, loginId: initialId, onBack }: Props) {
  // undefined = 확인 중
  const [enabled, setEnabled] = useState<boolean | undefined>(undefined);
  const [enterCd, setEnterCd] = useState(initialEnter || (companies.length === 1 ? companies[0].enterCd : ''));
  const [id, setId] = useState(initialId);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [done, setDone] = useState('');

  useEffect(() => {
    let active = true;
    api.available().then((r) => { if (active) setEnabled(r.enabled); }, () => { if (active) setEnabled(false); });
    return () => { active = false; };
  }, [api]);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (busy) return;
    if (!enterCd) { setError('회사를 선택해 주세요.'); return; }
    if (!id.trim()) { setError('아이디를 입력해 주세요.'); return; }
    setBusy(true);
    setError('');
    try {
      const r = await api.request(enterCd, id.trim());
      setDone(r.message);
    } catch (ex) {
      if (ex instanceof ApiError && ex.code === 'MAIL_DISABLED') setEnabled(false);
      else setError(ex instanceof Error ? ex.message : '요청하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  const back = (
    <button type="button" className="link" onClick={onBack}><LuArrowLeft /> 로그인으로 돌아가기</button>
  );

  return (
    <form className="glass login-card" onSubmit={(e) => void submit(e)} noValidate aria-label="비밀번호 찾기">
      <div className="login-card__head">
        <h1>비밀번호 찾기</h1>
        <p className="muted">회사 메일로 비밀번호 재설정 링크를 보내 드려요</p>
      </div>

      {enabled === undefined ? (
        <p className="muted" role="status"><LuLoaderCircle className="spin" /> 확인하는 중이에요…</p>
      ) : !enabled ? (
        <p className="login-card__error show" role="alert">{RESET_DISABLED_MESSAGE}</p>
      ) : done ? (
        <p className="muted" role="status">{done}</p>
      ) : <>
        {companies.length > 1 && (
          <label className="field">
            <span className="field__label">회사</span>
            <span className="input-wrap">
              <LuBuilding2 className="input-wrap__icon" />
              <select aria-label="회사" value={enterCd} onChange={(e) => setEnterCd(e.target.value)} disabled={busy}>
                <option value="" disabled>회사를 선택하세요</option>
                {companies.map((c) => <option key={c.enterCd} value={c.enterCd}>{c.enterName}</option>)}
              </select>
            </span>
          </label>
        )}
        <label className="field">
          <span className="field__label">아이디</span>
          <span className="input-wrap">
            <LuUser className="input-wrap__icon" />
            <input aria-label="아이디" value={id} onChange={(e) => setId(e.target.value)} autoComplete="username"
              placeholder="사번 또는 아이디" disabled={busy} />
          </span>
        </label>
        <p className={error ? 'login-card__error show' : 'login-card__error'} role="alert">{error}</p>
        <button type="submit" className="btn btn--primary btn--block" disabled={busy}>
          {busy ? <LuLoaderCircle className="spin" /> : '재설정 링크 받기'}
        </button>
      </>}

      <p className="login-card__hint muted sm">{back}</p>
    </form>
  );
}
