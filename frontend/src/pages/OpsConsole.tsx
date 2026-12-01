// 운영자 콘솔 (#176, docs/saas-design.md 2장). 주소 /ops 로 들어온다. 고객사 로그인 화면·세션과 따로다.
// 지금은 뼈대: 운영자 로그인(비밀번호 + 인증 앱 코드), 고객사 목록(읽기 전용), 운영자 작업 감사 기록.
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { ApiError } from '../api/types';
import {
  OPS_ACTION_LABEL, TENANT_STATUS_LABEL, validateOpsLogin,
  type OpsApi, type OpsAuditEntry, type OpsTenantRow,
} from '../api/ops';

const day = (iso: string | null) => (iso ? iso.slice(0, 10) : '-');
const time = (iso: string) => iso.slice(0, 19).replace('T', ' ');

function OpsLogin({ api, onLogin }: { api: OpsApi; onLogin: (id: string) => void }) {
  const [loginId, setLoginId] = useState('');
  const [password, setPassword] = useState('');
  const [totpCode, setTotpCode] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    const err = validateOpsLogin(loginId, password, totpCode);
    if (err) { setError(err); return; }
    setBusy(true);
    try {
      const me = await api.login(loginId.trim(), password, totpCode.trim());
      onLogin(me.loginId);
    } catch (ex) {
      setError(ex instanceof ApiError ? ex.message : '로그인하지 못했어요');
      setTotpCode('');
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="ops-login">
      <h1>Glass HR 운영자 콘솔</h1>
      <form className="form" onSubmit={(e) => void submit(e)} noValidate aria-label="운영자 로그인">
        <label className="field">
          <span className="field__label">운영자 아이디</span>
          <input className="input" aria-label="운영자 아이디" autoComplete="username" value={loginId}
            onChange={(e) => setLoginId(e.target.value)} />
        </label>
        <label className="field">
          <span className="field__label">비밀번호</span>
          <input className="input" type="password" aria-label="비밀번호" autoComplete="current-password" value={password}
            onChange={(e) => setPassword(e.target.value)} />
        </label>
        <label className="field">
          <span className="field__label">인증 앱 코드 (6자리)</span>
          <input className="input" aria-label="인증 코드" inputMode="numeric" autoComplete="one-time-code" maxLength={6}
            value={totpCode} onChange={(e) => setTotpCode(e.target.value)} />
        </label>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        <button className="btn" type="submit" disabled={busy}>로그인</button>
      </form>
    </main>
  );
}

function OpsHome({ api, loginId, onLogout }: { api: OpsApi; loginId: string; onLogout: () => void }) {
  const [tab, setTab] = useState<'tenants' | 'audit'>('tenants');
  const [tenants, setTenants] = useState<OpsTenantRow[] | null>(null);
  const [logs, setLogs] = useState<OpsAuditEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  const fail = useCallback((ex: unknown) => {
    if (ex instanceof ApiError && ex.status === 401) { onLogout(); return; }
    setError(ex instanceof ApiError ? ex.message : '불러오지 못했어요');
  }, [onLogout]);

  useEffect(() => {
    setError(null);
    if (tab === 'tenants') api.tenants().then(setTenants, fail);
    else api.auditLogs().then(setLogs, fail);
  }, [api, tab, fail]);

  const logout = async () => {
    try { await api.logout(); } finally { onLogout(); }
  };

  return (
    <main className="ops-console">
      <header className="ops-console__head">
        <h1>운영자 콘솔</h1>
        <span className="muted sm">{loginId}</span>
        <button className="btn btn--ghost" onClick={() => void logout()}>로그아웃</button>
      </header>
      <nav role="tablist" aria-label="운영자 메뉴">
        <button role="tab" aria-selected={tab === 'tenants'} className="glass pill" onClick={() => setTab('tenants')}>고객사 목록</button>
        <button role="tab" aria-selected={tab === 'audit'} className="glass pill" onClick={() => setTab('audit')}>감사 기록</button>
      </nav>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {tab === 'tenants' ? (
        tenants === null ? <p className="muted">불러오는 중…</p> : (
          <table className="code-table" aria-label="고객사 목록">
            <thead>
              <tr><th>고객사</th><th>이름</th><th>상태</th><th>법인 수</th><th>사원 수</th><th>체험 만료일</th></tr>
            </thead>
            <tbody>
              {tenants.map((t) => (
                <tr key={t.tenantId}>
                  <td>{t.tenantId}</td>
                  <td>{t.tenantName}</td>
                  <td>{TENANT_STATUS_LABEL[t.status] ?? t.status}</td>
                  <td>{t.enterCount}</td>
                  <td>{t.employeeCount}</td>
                  <td>{t.status === 'TRIAL' ? day(t.trialEndsAt) : '-'}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )
      ) : (
        logs === null ? <p className="muted">불러오는 중…</p> : (
          <table className="code-table" aria-label="감사 기록">
            <thead>
              <tr><th>시각</th><th>운영자</th><th>고객사</th><th>작업</th><th>내용</th><th>IP</th></tr>
            </thead>
            <tbody>
              {logs.map((l) => (
                <tr key={l.logId}>
                  <td>{time(l.occurredAt)}</td>
                  <td>{l.opsLoginId}</td>
                  <td>{l.tenantId ?? '-'}</td>
                  <td>{OPS_ACTION_LABEL[l.action] ?? l.action}</td>
                  <td>{l.detail ?? ''}</td>
                  <td>{l.clientIp ?? ''}</td>
                </tr>
              ))}
            </tbody>
          </table>
        )
      )}
    </main>
  );
}

/** 운영자 콘솔 전체. 들어오면 운영자 세션을 확인하고, 없으면 운영자 로그인 화면. */
export function OpsApp({ api }: { api: OpsApi }) {
  const [loginId, setLoginId] = useState<string | null | undefined>(undefined);

  useEffect(() => {
    api.me().then((m) => setLoginId(m.loginId), () => setLoginId(null));
  }, [api]);

  if (loginId === undefined) return <main className="ops-login"><p className="muted">확인 중…</p></main>;
  if (loginId === null) return <OpsLogin api={api} onLogin={setLoginId} />;
  return <OpsHome api={api} loginId={loginId} onLogout={() => setLoginId(null)} />;
}
