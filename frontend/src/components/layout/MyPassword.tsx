import { useEffect, useState, type FormEvent, type ReactNode } from 'react';
import { checkNewPassword, httpMyPasswordApi, type MyPasswordRule } from '../../api/myPassword';
import { Actions, Modal } from '../ui';

/**
 * 사용자 메뉴의 '비밀번호 변경'(#255). 규칙을 받아 바꿀 수 있는 세션(available)일 때만 메뉴를 보인다.
 * 지원 전환 중(403)·SSO 강제 고객사의 일반 사용자·조회 실패면 숨긴다.
 * 메뉴(드롭다운)가 닫혀도 창은 남아야 하므로, 창은 메뉴 밖에 그리게 dialog 로 따로 돌려준다.
 */
export function useMyPassword() {
  const [rule, setRule] = useState<MyPasswordRule | null>(null);
  const [open, setOpen] = useState(false);
  useEffect(() => {
    let alive = true;
    httpMyPasswordApi.rule().then((r) => { if (alive) setRule(r); }).catch(() => { /* 막힘·실패면 메뉴를 숨긴다 */ });
    return () => { alive = false; };
  }, []);
  return {
    available: !!rule?.available,
    open: () => setOpen(true),
    dialog: rule?.available && open ? <MyPasswordDialog rule={rule} onClose={() => setOpen(false)} /> : null,
  };
}

function MyPasswordDialog({ rule, onClose }: { rule: MyPasswordRule; onClose: () => void }) {
  const [done, setDone] = useState(false);
  return (
    <Modal open onClose={onClose} title="비밀번호 변경">
      {done ? (
        <div className="form-grid">
          <p role="status">비밀번호를 바꿨어요. 다른 기기에서는 로그아웃됐어요.</p>
          <Actions primary={<button type="button" className="btn btn--primary" onClick={onClose}>닫기</button>} />
        </div>
      ) : (
        <MyPasswordForm rule={rule} onChanged={() => setDone(true)}>
          <button className="btn btn--ghost" type="button" onClick={onClose}>취소</button>
        </MyPasswordForm>
      )}
    </Modal>
  );
}

/** 현재·새·확인 비밀번호 입력과 변경 요청. 사용자 메뉴 창과 첫 로그인 변경 화면(#256)이 같이 쓴다. children = 보조 버튼 */
export function MyPasswordForm({ rule, onChanged, children }: { rule: MyPasswordRule; onChanged: () => void; children?: ReactNode }) {
  const [current, setCurrent] = useState('');
  const [next, setNext] = useState('');
  const [confirm, setConfirm] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const problem = checkNewPassword(rule, current, next, confirm);
    if (problem) { setError(problem); return; }
    setBusy(true);
    setError(null);
    try {
      await httpMyPasswordApi.change(current, next);
      setCurrent(''); setNext(''); setConfirm('');
      onChanged();
    } catch (err) {
      setError(err instanceof Error ? err.message : '비밀번호를 바꾸지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  return (
    <form className="form-grid" onSubmit={(e) => void submit(e)} aria-label="비밀번호 변경 입력" noValidate>
      <p className="sm muted">{rule.text}. 로그인 아이디나 지금 비밀번호와 같은 값은 쓸 수 없어요.</p>
      <label className="field"><span className="field__label">현재 비밀번호</span>
        <input className="input" type="password" autoComplete="current-password" aria-label="현재 비밀번호" value={current} onChange={(e) => setCurrent(e.target.value)} /></label>
      <label className="field"><span className="field__label">새 비밀번호({rule.minLength}자 이상)</span>
        <input className="input" type="password" autoComplete="new-password" aria-label="새 비밀번호" value={next} onChange={(e) => setNext(e.target.value)} /></label>
      <label className="field"><span className="field__label">새 비밀번호 확인</span>
        <input className="input" type="password" autoComplete="new-password" aria-label="새 비밀번호 확인" value={confirm} onChange={(e) => setConfirm(e.target.value)} /></label>
      {error && <p className="sm" role="alert">{error}</p>}
      <Actions primary={<button className="btn btn--primary" type="submit" disabled={busy}>변경</button>}>
        {children}
      </Actions>
    </form>
  );
}
