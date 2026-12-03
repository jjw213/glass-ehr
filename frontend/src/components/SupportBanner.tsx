import { useEffect, useRef, useState } from 'react';
import { LuEye, LuLogOut } from 'react-icons/lu';
import { formatRemaining, reloadApp, supportLoginApi, type SupportLoginApi, type SupportStatus } from '../api/supportLogin';

/**
 * 지원 전환 중 화면 맨 위 띠(#199, docs/support-login-design.md 2.4). PC·모바일 모두 AppShell 이 그린다.
 * "○○님으로 보는 중", 남은 시간, 전환 종료 버튼. 남은 시간이 0이 되면 종료를 요청하고 관리자 화면으로 돌아간다
 * (서버도 만료를 직접 검사해 요청을 실행하지 않는다).
 */
export function SupportBanner({ status, api = supportLoginApi, onEnded = reloadApp }: {
  status: SupportStatus | null; api?: Pick<SupportLoginApi, 'end'>; onEnded?: () => void;
}) {
  const [left, setLeft] = useState(status?.remainingSeconds ?? 0);
  const [busy, setBusy] = useState(false);
  const ending = useRef(false);

  const end = async () => {
    if (ending.current) return;
    ending.current = true;
    setBusy(true);
    try { await api.end(); } catch { /* 이미 끝났으면(409 SUPPORT_ENDED) 그대로 돌아간다 */ }
    onEnded();
  };

  useEffect(() => {
    if (!status) return;
    setLeft(status.remainingSeconds);
    const started = Date.now();
    const t = setInterval(() => setLeft(status.remainingSeconds - Math.floor((Date.now() - started) / 1000)), 1000);
    return () => clearInterval(t);
  }, [status]);

  useEffect(() => {
    if (status && left <= 0) void end();
    // end 는 ref 로 한 번만 실행된다
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [status, left]);

  if (!status) return null;
  return (
    <div className="badge badge--red support-banner" role="status" aria-label="지원 전환 중">
      <LuEye aria-hidden />
      <span><strong>{status.subjectName}</strong>님으로 보는 중</span>
      <span className="muted sm">관리자 {status.actorName}</span>
      <span aria-label="남은 시간">남은 시간 {formatRemaining(left)}</span>
      <button className="btn btn--ghost" disabled={busy} onClick={() => void end()}><LuLogOut /> 전환 종료</button>
    </div>
  );
}
