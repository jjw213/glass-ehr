// 운영자 콘솔 (#176, docs/saas-design.md 2장). 주소 /ops 로 들어온다. 고객사 로그인 화면·세션과 따로다.
// 운영자 로그인(비밀번호 + 인증 앱 코드), 고객사 목록, 고객사 상세·상태 변경·모듈 켜기/끄기(#177), 운영자 작업 감사 기록.
import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { ApiError } from '../api/types';
import {
  OPS_ACTION_LABEL, TENANT_STATUS_LABEL, validateOpsLogin, validateStatusChange,
  type OpsApi, type OpsAuditEntry, type OpsTenantDetail, type OpsTenantRow, type SettableTenantStatus,
} from '../api/ops';
import { MODULES } from '../nav';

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

const MODULE_LABEL: Record<string, string> = Object.fromEntries(MODULES.map((m) => [m.id, m.label]));

/** 고객사 상세 (#177): 법인·사원 수·최근 로그인, 상태 변경(사유 필수), 모듈 켜기/끄기. */
function TenantDetail({ api, tenantId, onClose, onFail }: {
  api: OpsApi; tenantId: string; onClose: () => void; onFail: (ex: unknown) => void;
}) {
  const [d, setD] = useState<OpsTenantDetail | null>(null);
  const [next, setNext] = useState<SettableTenantStatus>('SUSPENDED');
  const [reason, setReason] = useState('');
  const [trialEnd, setTrialEnd] = useState('');
  const [msg, setMsg] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => api.tenant(tenantId).then(setD, onFail), [api, tenantId, onFail]);
  useEffect(() => { void load(); }, [load]);

  const run = async (work: () => Promise<unknown>, done: string) => {
    setBusy(true);
    setMsg(null);
    try {
      await work();
      setMsg(done);
      await load();
    } catch (ex) {
      if (ex instanceof ApiError && ex.status === 401) { onFail(ex); return; }
      setMsg(ex instanceof ApiError ? ex.message : '저장하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  if (d === null) return <p className="muted">불러오는 중…</p>;

  const submitStatus = (e: FormEvent) => {
    e.preventDefault();
    const err = validateStatusChange(d.status, next, reason, trialEnd);
    if (err) { setMsg(err); return; }
    void run(() => api.changeStatus(d.tenantId, next, reason.trim(), next === 'TRIAL' ? `${trialEnd}T23:59:59` : null)
      .then(() => setReason('')), '상태를 바꿨어요');
  };

  return (
    <section aria-label="고객사 상세">
      <header className="ops-console__head">
        <h2>{d.tenantName} <span className="muted sm">{d.tenantId} · {d.slug}</span></h2>
        <button className="btn btn--ghost" onClick={onClose}>목록으로</button>
      </header>
      <p>
        상태 <strong>{TENANT_STATUS_LABEL[d.status] ?? d.status}</strong>
        {d.status === 'TRIAL' && <> (체험 종료 {day(d.trialEndsAt)})</>}
        {' · '}사원 {d.employeeCount}명 · 최근 로그인 {d.lastLoginAt ? time(d.lastLoginAt) : '-'}
      </p>
      {msg && <p className="badge" role="status">{msg}</p>}

      <table className="code-table" aria-label="법인 목록">
        <thead><tr><th>법인</th><th>이름</th><th>사용</th><th>사원 수</th></tr></thead>
        <tbody>
          {d.enters.map((c) => (
            <tr key={c.enterCd}>
              <td>{c.enterCd}</td><td>{c.enterName}</td><td>{c.active ? '사용' : '중지'}</td><td>{c.employeeCount}</td>
            </tr>
          ))}
        </tbody>
      </table>

      <h3>상태 변경</h3>
      {d.status === 'TERMINATED' ? (
        <p className="muted">해지된 고객사는 상태를 바꿀 수 없어요.</p>
      ) : (
        <form className="form" onSubmit={submitStatus} noValidate aria-label="상태 변경">
          <label className="field">
            <span className="field__label">새 상태</span>
            <select className="input" aria-label="새 상태" value={next}
              onChange={(e) => setNext(e.target.value as SettableTenantStatus)}>
              {SETTABLE.map((s) => <option key={s} value={s}>{TENANT_STATUS_LABEL[s]}</option>)}
            </select>
          </label>
          {next === 'TRIAL' && (
            <label className="field">
              <span className="field__label">체험 종료일</span>
              <input className="input" type="date" aria-label="체험 종료일" value={trialEnd}
                onChange={(e) => setTrialEnd(e.target.value)} />
            </label>
          )}
          <label className="field">
            <span className="field__label">사유 (필수)</span>
            <input className="input" aria-label="사유" maxLength={150} value={reason}
              onChange={(e) => setReason(e.target.value)} />
          </label>
          <p className="muted sm">해지는 데이터 내보내기·파기 절차로만 할 수 있어요.</p>
          <button className="btn" type="submit" disabled={busy}>상태 바꾸기</button>
        </form>
      )}

      <h3>모듈</h3>
      <table className="code-table" aria-label="모듈 목록">
        <thead><tr><th>모듈</th><th>상태</th><th>기간</th><th /></tr></thead>
        <tbody>
          {d.modules.map((m) => (
            <tr key={m.moduleId}>
              <td>{MODULE_LABEL[m.moduleId] ?? m.moduleId}{m.required && <span className="muted sm"> (필수)</span>}</td>
              <td>{m.enabled ? '켜짐' : '꺼짐'}</td>
              <td>{m.startedAt ?? '-'} ~ {m.endsAt ?? ''}</td>
              <td>
                {!m.required && (
                  <button className="btn btn--ghost" disabled={busy}
                    onClick={() => void run(() => api.setModule(d.tenantId, m.moduleId, !m.enabled,
                      m.enabled ? m.startedAt : null, m.enabled ? m.endsAt : null),
                    m.enabled ? '모듈을 껐어요' : '모듈을 켰어요')}>
                    {m.enabled ? '끄기' : '켜기'}
                  </button>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </section>
  );
}

const SETTABLE: SettableTenantStatus[] = ['ACTIVE', 'TRIAL', 'SUSPENDED'];

function OpsHome({ api, loginId, onLogout }: { api: OpsApi; loginId: string; onLogout: () => void }) {
  const [tab, setTab] = useState<'tenants' | 'audit'>('tenants');
  const [selected, setSelected] = useState<string | null>(null);
  const [tenants, setTenants] = useState<OpsTenantRow[] | null>(null);
  const [logs, setLogs] = useState<OpsAuditEntry[] | null>(null);
  const [error, setError] = useState<string | null>(null);

  const fail = useCallback((ex: unknown) => {
    if (ex instanceof ApiError && ex.status === 401) { onLogout(); return; }
    setError(ex instanceof ApiError ? ex.message : '불러오지 못했어요');
  }, [onLogout]);

  useEffect(() => {
    setError(null);
    if (tab === 'tenants') { if (selected === null) api.tenants().then(setTenants, fail); }
    else api.auditLogs().then(setLogs, fail);
  }, [api, tab, fail, selected]);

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
      {tab === 'tenants' && selected !== null ? (
        <TenantDetail api={api} tenantId={selected} onClose={() => setSelected(null)} onFail={fail} />
      ) : tab === 'tenants' ? (
        tenants === null ? <p className="muted">불러오는 중…</p> : (
          <table className="code-table" aria-label="고객사 목록">
            <thead>
              <tr><th>고객사</th><th>이름</th><th>상태</th><th>법인 수</th><th>사원 수</th><th>체험 만료일</th></tr>
            </thead>
            <tbody>
              {tenants.map((t) => (
                <tr key={t.tenantId}>
                  <td>{t.tenantId}</td>
                  <td>
                    <button className="btn btn--ghost" aria-label={`${t.tenantName} 상세`}
                      onClick={() => setSelected(t.tenantId)}>{t.tenantName}</button>
                  </td>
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
