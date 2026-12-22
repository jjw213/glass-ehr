import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { LuPlus, LuRefreshCw, LuShieldAlert } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, Modal, PageHead } from '../components/ui';
import {
  addDays, apiKeyApi, seoulToday, validateIssue,
  type ApiCallLog, type ApiKey, type ApiKeyApi, type ApiKeys, type IssueApiKey,
} from '../api/apiKeys';
import { canManageApiKeys } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 시스템관리 > API 키 (#203). 그룹 관리자가 Open API(/open-api/v1, 읽기) 키를 발급·폐기한다.
 * 키는 지금 법인 데이터만 읽는다. 원문은 발급 직후 한 번만 보여 주고 서버는 해시만 저장한다.
 * 실제 차단은 서버 API_KEY_MANAGE 검사가 한다.
 */
export function ApiKeysPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManageApiKeys(me.permissions)) {
    return (
      <>
        <PageHead title="API 키" />
        <Card i={1}>
          <CardHead title="그룹 관리자만 볼 수 있어요" sub="API 키는 그룹 관리자 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <ApiKeyManager api={apiKeyApi} toast={toast} />;
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const when = (t: string | null) => (t ? t.slice(0, 16).replace('T', ' ') : '—');
const STATUS: Record<ApiKey['status'], { text: string; tone?: 'amber' | 'red' }> = {
  ACTIVE: { text: '사용 중' }, EXPIRED: { text: '만료', tone: 'amber' }, REVOKED: { text: '폐기', tone: 'red' },
};

/** 화면 본문. 스토어 없이 api·toast 만 받아서 테스트할 수 있다. */
export function ApiKeyManager({ api, toast, today = seoulToday() }: { api: ApiKeyApi; toast: (text: string) => void; today?: string }) {
  const [data, setData] = useState<ApiKeys | null>(null);
  const [reload, setReload] = useState(0);
  const [form, setForm] = useState<IssueApiKey | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [issued, setIssued] = useState<string | null>(null);
  const [calls, setCalls] = useState<{ key: ApiKey; logs: ApiCallLog[] } | null>(null);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);

  useEffect(() => {
    let alive = true;
    api.list().then((d) => { if (alive) setData(d); }, fail);
    return () => { alive = false; };
  }, [api, reload, fail]);

  const scopeLabel = (s: string) => data?.scopes.find((x) => x.scope === s)?.label ?? s;
  const closeForm = useCallback(() => setForm(null), []);
  const closeIssued = useCallback(() => setIssued(null), []);
  const closeCalls = useCallback(() => setCalls(null), []);

  const openNew = () => {
    setForm({ name: '', scopes: [], expiresOn: addDays(today, 90), rateLimitPerMin: 60 });
    setFormError(null);
  };
  const toggleScope = (s: string) => setForm((f) => f && ({
    ...f, scopes: f.scopes.includes(s) ? f.scopes.filter((x) => x !== s) : [...f.scopes, s],
  }));

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    if (!form || !data) return;
    const req = { ...form, name: form.name.trim() };
    const err = validateIssue(req, today, data.maxValidDays, data.maxRateLimit);
    if (err) { setFormError(err); return; }
    setSaving(true);
    try {
      const r = await api.issue(req);
      setForm(null);
      setIssued(r.apiKey);
      setReload((n) => n + 1);
    } catch (ex) {
      setFormError(errText(ex, '발급하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  const revoke = async (k: ApiKey) => {
    if (!window.confirm(`${k.name} 키를 폐기할까요? 이 키로 부르는 연동은 바로 멈춰요`)) return;
    try {
      await api.revoke(k.keyId);
      setReload((n) => n + 1);
      toast(`${k.name} 키를 폐기했어요`);
    } catch (ex) {
      fail(ex);
    }
  };

  const openCalls = async (k: ApiKey) => {
    try {
      setCalls({ key: k, logs: await api.calls(k.keyId) });
    } catch (ex) {
      fail(ex);
    }
  };

  const copy = async () => {
    if (!issued) return;
    try {
      await navigator.clipboard.writeText(issued);
      toast('키를 복사했어요');
    } catch {
      toast('복사하지 못했어요. 직접 선택해 복사해 주세요');
    }
  };

  return (
    <>
      <PageHead
        title="API 키"
        sub="Open API(/open-api/v1, 읽기)를 부를 키예요. 키는 지금 법인 데이터만 읽고, 주민번호·연락처는 어떤 키로도 나오지 않아요"
        right={
          <>
            <button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>
            <button className="glass pill" onClick={openNew} aria-label="키 발급" disabled={data === null}><LuPlus /> 키 발급</button>
          </>
        }
      />

      <Card i={1}>
        <CardHead title="키 목록" sub="문서: /open-api/v1/openapi.json · 요청 헤더 Authorization: Bearer 키" />
        {data === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : data.keys.length === 0 ? (
          <p className="muted code-empty">발급한 키가 없어요</p>
        ) : (
          <div className="table-wrap">
          <table className="code-table table--cards" aria-label="API 키 목록">
            <thead>
              <tr><th>이름</th><th className="hide-sm">범위</th><th className="hide-sm">만료</th><th>상태</th><th /></tr>
            </thead>
            <tbody>
              {data.keys.map((k) => (
                <tr key={k.keyId}>
                  <td className="table__main">{k.name} <span className="muted sm">{k.keyPrefix}… · {k.enterCd}</span></td>
                  <td className="hide-sm sm" data-label="범위">{k.scopes.map(scopeLabel).join(', ')} · 분당 {k.rateLimitPerMin}회</td>
                  <td className="hide-sm sm" data-label="만료">{when(k.expiresAt)} · 마지막 사용 {when(k.lastUsedAt)}</td>
                  <td data-label="상태"><Badge tone={STATUS[k.status].tone}>{STATUS[k.status].text}</Badge></td>
                  <td className="code-table__actions btn-row">
                    <button className="btn btn--ghost" onClick={() => void openCalls(k)} aria-label={`${k.name} 호출 기록`}>기록</button>
                    {k.status !== 'REVOKED' && (
                      <button className="btn btn--ghost" onClick={() => void revoke(k)} aria-label={`${k.name} 폐기`}>폐기</button>
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          </div>
        )}
      </Card>

      <Modal open={form !== null} onClose={closeForm} title="API 키 발급">
        {form && data && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate>
            <label className="field">
              <span className="field__label">키 이름 (1~50자)</span>
              <input className="input" aria-label="키 이름" value={form.name}
                onChange={(e) => { const v = e.target.value; setForm((f) => f && ({ ...f, name: v })); }} />
            </label>
            <fieldset className="field" aria-label="권한 범위">
              <span className="field__label">권한 범위</span>
              {data.scopes.map((s) => (
                <label key={s.scope} className="sm">
                  <input type="checkbox" aria-label={`범위 ${s.scope}`} checked={form.scopes.includes(s.scope)}
                    onChange={() => toggleScope(s.scope)} /> {s.label}
                </label>
              ))}
            </fieldset>
            <label className="field">
              <span className="field__label">만료일 (이 날까지 사용, 최대 {data.maxValidDays}일)</span>
              <DateField aria-label="만료일" value={form.expiresOn}
                min={addDays(today, 1)} max={addDays(today, data.maxValidDays)}
                onChange={(v) => setForm((f) => f && ({ ...f, expiresOn: v }))} />
            </label>
            <label className="field">
              <span className="field__label">분당 호출 한도 (1~{data.maxRateLimit})</span>
              <input className="input" type="number" aria-label="분당 호출 한도" value={form.rateLimitPerMin}
                onChange={(e) => { const v = Number(e.target.value); setForm((f) => f && ({ ...f, rateLimitPerMin: v })); }} />
            </label>
            {formError && <p className="badge badge--red" role="alert">{formError}</p>}
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={closeForm}>취소</button>
              <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '발급 중…' : '발급'}</button>
            </div>
          </form>
        )}
      </Modal>

      <Modal open={issued !== null} onClose={closeIssued} title="발급한 키">
        {issued && (
          <>
            <p className="badge badge--amber" role="alert">이 키는 지금 한 번만 보여요. 창을 닫으면 다시 볼 수 없어요</p>
            <input className="input" aria-label="발급한 키" readOnly value={issued} onFocus={(e) => e.target.select()} />
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => void copy()}>복사</button>
              <button type="button" className="btn btn--primary" onClick={closeIssued}>저장했어요</button>
            </div>
          </>
        )}
      </Modal>

      <Modal open={calls !== null} onClose={closeCalls} title={calls ? `${calls.key.name} 호출 기록` : '호출 기록'}>
        {calls && (calls.logs.length === 0 ? (
          <p className="muted">호출 기록이 없어요</p>
        ) : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="호출 기록">
              <thead><tr><th>시각</th><th>요청</th><th>결과</th></tr></thead>
              <tbody>
                {calls.logs.map((l, i) => (
                  <tr key={i}>
                    <td className="sm nowrap table__main" data-label="시각">{when(l.calledAt)}</td>
                    <td className="sm" data-label="요청">{l.method} {l.uri}</td>
                    <td className="sm" data-label="결과">{l.status} {l.result}{l.rowCount !== null && ` · ${l.rowCount}건`}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ))}
      </Modal>
    </>
  );
}
