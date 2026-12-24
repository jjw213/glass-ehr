import { useCallback, useEffect, useState, type FormEvent } from 'react';
import { LuShieldAlert } from 'react-icons/lu';
import { Card, CardHead, PageHead } from '../components/ui';
import { parseDomains, ssoApi, validateSso, type SaveSso, type SsoAdminView, type SsoApi, type SsoMatchBy } from '../api/sso';
import { canManageEnterCompanies } from '../nav';
import { useData, useStore } from '../state/store';

/**
 * 시스템관리 > 회사 계정 로그인(SSO) (#205). 그룹 관리자가 고객사 OIDC 설정을 넣는다.
 * 고객사는 세션에서 정하고, client secret 은 다시 보여 주지 않는다(비워 두면 저장된 값 유지).
 * 실제 차단은 서버 ENTER_COMPANY_MANAGE 검사가 한다.
 */
export function SsoSettingsPage() {
  const { me } = useData();
  const { toast } = useStore();
  if (!canManageEnterCompanies(me.permissions)) {
    return (
      <>
        <PageHead title="회사 계정 로그인(SSO)" />
        <Card i={1}>
          <CardHead title="그룹 관리자만 볼 수 있어요" sub="SSO 설정은 그룹 관리자 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return <SsoSettingsForm api={ssoApi} toast={toast} />;
}

interface FormState {
  issuer: string; clientId: string; clientSecret: string; matchBy: SsoMatchBy; empNoClaim: string;
  domains: string; enabled: boolean; enforced: boolean; breakGlassEnterCd: string; breakGlassLoginId: string;
}

const EMPTY: FormState = {
  issuer: '', clientId: '', clientSecret: '', matchBy: 'EMAIL', empNoClaim: '', domains: '',
  enabled: false, enforced: false, breakGlassEnterCd: '', breakGlassLoginId: '',
};

function toForm(v: SsoAdminView): FormState {
  const c = v.config;
  if (!c) return EMPTY;
  return {
    issuer: c.issuer, clientId: c.clientId, clientSecret: '', matchBy: c.matchBy, empNoClaim: c.empNoClaim ?? '',
    domains: c.allowedDomains.join(', '), enabled: c.enabled, enforced: c.enforced,
    breakGlassEnterCd: c.breakGlassEnterCd ?? '', breakGlassLoginId: c.breakGlassLoginId ?? '',
  };
}

function toRequest(f: FormState): SaveSso {
  const opt = (s: string) => (s.trim() ? s.trim() : null);
  return {
    issuer: f.issuer.trim(), clientId: f.clientId.trim(), clientSecret: f.clientSecret ? f.clientSecret : null,
    matchBy: f.matchBy, empNoClaim: f.matchBy === 'EMP_NO' ? opt(f.empNoClaim) : null,
    allowedDomains: parseDomains(f.domains), enabled: f.enabled, enforced: f.enforced,
    breakGlassEnterCd: opt(f.breakGlassEnterCd), breakGlassLoginId: opt(f.breakGlassLoginId),
  };
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

/** 화면 본문. 스토어 없이 api·toast 만 받아서 테스트할 수 있다. */
export function SsoSettingsForm({ api, toast }: { api: SsoApi; toast: (text: string) => void }) {
  const [view, setView] = useState<SsoAdminView | null>(null);
  const [form, setForm] = useState<FormState>(EMPTY);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);

  useEffect(() => {
    let alive = true;
    api.get().then((v) => { if (alive) { setView(v); setForm(toForm(v)); } }, fail);
    return () => { alive = false; };
  }, [api, fail]);

  const set = <K extends keyof FormState>(k: K, v: FormState[K]) => setForm((f) => ({ ...f, [k]: v }));
  const hasSecret = !!view?.config?.hasClientSecret;

  const submit = async (ev: FormEvent) => {
    ev.preventDefault();
    const req = toRequest(form);
    const err = validateSso(req, hasSecret);
    if (err) { setError(err); return; }
    setError(null);
    setSaving(true);
    try {
      const v = await api.save(req);
      setView(v);
      setForm(toForm(v));
      toast('SSO 설정을 저장했어요');
    } catch (ex) {
      setError(errText(ex, '저장하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  return (
    <>
      <PageHead
        title="회사 계정 로그인(SSO)"
        sub="회사 계정 시스템(OIDC)으로 로그인해요. 사원으로 등록된 사람만 로그인할 수 있고, 자동 가입은 없어요"
      />
      <Card i={1}>
        <CardHead title="OIDC 설정" sub={view ? `발급자에 등록할 콜백 주소: ${view.redirectUri}` : '불러오는 중…'} />
        {view && (
          <form className="form" onSubmit={(e) => void submit(e)} noValidate>
            <label className="field">
              <span className="field__label">발급자(issuer) 주소</span>
              <input className="input" aria-label="발급자 주소" value={form.issuer} placeholder="https://login.example.com"
                onChange={(e) => set('issuer', e.target.value)} />
            </label>
            <label className="field">
              <span className="field__label">client id</span>
              <input className="input" aria-label="client id" value={form.clientId} onChange={(e) => set('clientId', e.target.value)} />
            </label>
            <label className="field">
              <span className="field__label">client secret {hasSecret ? '(저장됨 — 바꿀 때만 입력)' : ''}</span>
              <input className="input" type="password" autoComplete="new-password" aria-label="client secret"
                value={form.clientSecret} onChange={(e) => set('clientSecret', e.target.value)} />
            </label>
            <fieldset className="field" aria-label="사용자 연결 방식">
              <span className="field__label">사용자 연결 방식</span>
              <label className="check sm">
                <input type="radio" name="matchBy" aria-label="이메일로 연결" checked={form.matchBy === 'EMAIL'}
                  onChange={() => set('matchBy', 'EMAIL')} />
                <span>회사 이메일(사원 정보의 회사 이메일과 같아야 해요)</span>
              </label>
              <label className="check sm">
                <input type="radio" name="matchBy" aria-label="사번으로 연결" checked={form.matchBy === 'EMP_NO'}
                  onChange={() => set('matchBy', 'EMP_NO')} />
                <span>사번(ID 토큰 클레임)</span>
              </label>
            </fieldset>
            {form.matchBy === 'EMP_NO' && (
              <label className="field">
                <span className="field__label">사번이 들어 있는 클레임 이름</span>
                <input className="input" aria-label="사번 클레임" value={form.empNoClaim} placeholder="employee_number"
                  onChange={(e) => set('empNoClaim', e.target.value)} />
              </label>
            )}
            <label className="field">
              <span className="field__label">허용 이메일 도메인 (쉼표로 구분{form.matchBy === 'EMAIL' ? ', 하나 이상' : ''})</span>
              <input className="input" aria-label="허용 이메일 도메인" value={form.domains} placeholder="example.com"
                onChange={(e) => set('domains', e.target.value)} />
            </label>
            <label className="check sm">
              <input type="checkbox" aria-label="SSO 켜기" checked={form.enabled} onChange={(e) => set('enabled', e.target.checked)} />
              <span>로그인 화면에 "회사 계정으로 로그인" 버튼을 보여요</span>
            </label>
            <label className="check sm">
              <input type="checkbox" aria-label="SSO 강제" checked={form.enforced} onChange={(e) => set('enforced', e.target.checked)} />
              <span>비밀번호 로그인 끄기(SSO 강제) — 아래 비상용 그룹 관리자 1명만 비밀번호로 로그인할 수 있어요</span>
            </label>
            <label className="field">
              <span className="field__label">비상용 그룹 관리자 — 법인 코드</span>
              <input className="input" aria-label="비상용 법인 코드" value={form.breakGlassEnterCd}
                onChange={(e) => set('breakGlassEnterCd', e.target.value)} />
            </label>
            <label className="field">
              <span className="field__label">비상용 그룹 관리자 — 아이디</span>
              <input className="input" aria-label="비상용 아이디" value={form.breakGlassLoginId}
                onChange={(e) => set('breakGlassLoginId', e.target.value)} />
            </label>
            {error && <p className="badge badge--red" role="alert">{error}</p>}
            <div className="form__actions">
              <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
            </div>
          </form>
        )}
      </Card>
    </>
  );
}
