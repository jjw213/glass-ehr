import { useEffect, useRef, useState, type FormEvent } from 'react';
import { LuEye, LuEyeOff, LuLock, LuUser, LuArrowRight, LuLoaderCircle, LuBuilding2 } from 'react-icons/lu';
import { CursorBuilder } from '../../lib/cursorBuilder';
import { BuildText } from '../intro/BuildText';
import { ForgotPassword } from './ForgotPassword';
import { httpPasswordResetApi } from '../../api/passwordReset';
import { cx } from '../ui';
import { usePrefersReducedMotion } from '../../hooks/useMediaQuery';
import { useStore } from '../../state/store';
import { DEMO_TENANT_CODE } from '../../api/mock';
import { backgroundApi, type LoginBackground } from '../../api/display';
import { api, SHOW_DEMO_HINT, type EnterCompany, type TenantInfo } from '../../api';
import {
  clearLastTenantCode, initialEnter, readLastEnter, readLastTenantCode, saveLastEnter, saveLastTenantCode,
} from '../../lib/lastEnter';

interface Props {
  /** play the cursor-swarm build intro (first visit) */
  intro: boolean;
  /** called after the card has animated out */
  onLogin: () => void;
  /** 고른 법인의 로그인 배경(#391). 주면 법인이 바뀔 때마다 받아 알려 준다(없거나 못 받으면 null). */
  onBackground?: (bg: LoginBackground | null) => void;
}

/** 서버 SSO 콜백이 돌려준 실패 코드(SsoController)를 안내 문장으로. 없으면 빈 문자열. */
export function ssoErrorMessage(code: string | null): string {
  switch (code) {
    case null: case '': return '';
    case 'SSO_NO_MATCH': return '회사 계정에 연결된 사원이 없어요. 인사 담당자에게 회사 이메일·사번 등록을 요청해 주세요.';
    case 'SSO_STATE': return '로그인 요청이 만료됐어요. 다시 시도해 주세요.';
    case 'SSO_DENIED': return '회사 계정 로그인을 취소했어요.';
    case 'SSO_NOT_ENABLED': return '이 회사는 회사 계정 로그인을 쓰지 않아요.';
    case 'LOCKED': return '계정이 잠겨 있어요. 잠시 뒤 다시 시도해 주세요.';
    case 'TENANT_UNAVAILABLE': return '회사 이용이 중지된 상태예요. 담당자에게 문의해 주세요.';
    case 'TENANT_REQUIRED': return '회사 코드를 먼저 입력해 주세요.';
    default: return '회사 계정 로그인을 마치지 못했어요. 다시 시도해 주세요.';
  }
}

export function LoginScreen({ intro, onLogin, onBackground }: Props) {
  const rootRef = useRef<HTMLDivElement>(null);
  const canvasRef = useRef<HTMLCanvasElement>(null);
  const builderRef = useRef<CursorBuilder | null>(null);
  const idRef = useRef<HTMLInputElement>(null);
  const reduced = usePrefersReducedMotion();
  const { login } = useStore();

  const codeRef = useRef<HTMLInputElement>(null);
  const [built, setBuilt] = useState(!intro);
  // 고객사(#153). undefined = 확인 중, null = 미식별(회사 코드 입력)
  const [tenant, setTenant] = useState<TenantInfo | null | undefined>(undefined);
  const [code, setCode] = useState('');
  // 회사 선택(#120). null = 목록을 아직 못 받음
  const [companies, setCompanies] = useState<EnterCompany[] | null>(null);
  const [enterCd, setEnterCd] = useState('');
  const [id, setId] = useState('');
  const [pw, setPw] = useState('');
  const [showPw, setShowPw] = useState(false);
  const [remember, setRemember] = useState(true);
  // SSO 로그인 실패로 돌아왔으면(?sso_error=코드, #205) 안내를 보이고 주소에서 지운다.
  const [error, setError] = useState(() => ssoErrorMessage(new URLSearchParams(window.location.search).get('sso_error')));
  // SSO 강제 고객사에서 비상용 관리자가 비밀번호 칸을 연다(#205).
  const [passwordMode, setPasswordMode] = useState(false);
  // 비밀번호 찾기 화면(#257)
  const [forgot, setForgot] = useState(false);
  const formRef = useRef<HTMLFormElement>(null);
  const [loading, setLoading] = useState(false);
  const [leaving, setLeaving] = useState(false);

  // run the cursor build intro
  useEffect(() => {
    const root = rootRef.current, canvas = canvasRef.current;
    if (!root || !canvas) return;
    if (!intro || reduced) {
      CursorBuilder.revealAll(root);
      setBuilt(true);
      return;
    }
    const b = new CursorBuilder(canvas, root, { onComplete: () => setBuilt(true) });
    builderRef.current = b;
    b.start();
    return () => { b.destroy(); builderRef.current = null; };
  }, [intro, reduced]);

  useEffect(() => {
    if (!built || tenant === undefined) return;
    (tenant ? idRef : codeRef).current?.focus({ preventScroll: true });
  }, [built, tenant]);

  // 고객사 식별(#153): 서브도메인·로그인 세션으로 이미 정해졌으면 그 고객사, 아니면 마지막에 쓴 회사 코드를 자동으로 확인하고,
  // 그것도 없거나 틀리면 회사 코드 입력 칸을 보인다.
  useEffect(() => {
    let alive = true;
    (async () => {
      let found: TenantInfo | null = null;
      try {
        found = await api.currentTenant();
        const last = readLastTenantCode();
        if (!found && last) {
          setCode(last);
          found = await api.enterTenantCode(last).catch(() => null);
        }
      } catch { found = null; }
      if (alive) setTenant(found);
    })();
    return () => { alive = false; };
  }, []);

  // 식별된 고객사의 사용 중 법인 목록(공개 API). 하나뿐이면 자동 선택하고 선택 칸을 숨긴다. 마지막 선택은 브라우저에 기억한다.
  useEffect(() => {
    if (!tenant) { setCompanies(null); return; }
    let alive = true;
    api.enterCompanies().then((list) => {
      if (!alive) return;
      setCompanies(list);
      setEnterCd(initialEnter(list, readLastEnter()));
    }).catch(() => { if (alive) setCompanies([]); });
    return () => { alive = false; };
  }, [tenant]);

  // 로그인 배경(#391): 회사 코드로 정한 고객사의 법인일 때만 서버가 준다. 못 받으면 장면으로 둔다.
  useEffect(() => {
    if (!onBackground) return;
    if (!tenant || !enterCd) { onBackground(null); return; }
    let alive = true;
    backgroundApi.login(enterCd).then((bg) => { if (alive) onBackground(bg); }, () => { if (alive) onBackground(null); });
    return () => { alive = false; };
  }, [tenant, enterCd, onBackground]);

  useEffect(() => {
    const url = new URL(window.location.href);
    if (!url.searchParams.has('sso_error')) return;
    url.searchParams.delete('sso_error');
    window.history.replaceState(null, '', url.pathname + url.search + url.hash);
  }, []);

  const skip = () => builderRef.current?.skip();

  // SSO 를 강제하는 고객사는 비밀번호 칸을 숨긴다(비상용 관리자는 링크로 연다).
  const showPassword = !tenant?.ssoEnforced || passwordMode;

  /** "회사 계정으로 로그인"(#205): 서버가 state·nonce·PKCE 를 세션에 두고 회사 계정 화면으로 보낸다. */
  const startSso = () => {
    if (!built) { skip(); return; }
    if (companies === null || companies.length === 0) { fail('회사 목록을 불러오고 있어요. 잠시 뒤 다시 눌러 주세요.'); return; }
    if (!enterCd) { fail('회사를 선택해 주세요.'); return; }
    saveLastEnter(enterCd);
    setLoading(true);
    window.location.assign(`/api/auth/sso/start?enterCd=${encodeURIComponent(enterCd)}`);
  };

  const confirmCode = async () => {
    const value = code.trim();
    if (!value) { fail('회사 코드를 입력해 주세요.'); return; }
    setError('');
    setLoading(true);
    try {
      const t = await api.enterTenantCode(value);
      saveLastTenantCode(value);
      setTenant(t);
    } catch (err) {
      fail(err instanceof Error ? err.message : '회사 코드를 확인해 주세요');
    } finally {
      setLoading(false);
    }
  };

  /** 회사 코드 지우기: 기억한 코드와 이 브라우저 세션의 고객사를 지우고 입력 칸으로 돌아간다. */
  const changeCode = async () => {
    clearLastTenantCode();
    setCode('');
    setError('');
    await api.clearTenant().catch(() => undefined);
    setTenant(null);
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!built) { skip(); return; }
    if (loading) return;
    if (tenant === undefined) return;
    if (tenant === null) { await confirmCode(); return; }
    if (companies === null) { fail('회사 목록을 불러오고 있어요. 잠시 뒤 다시 눌러 주세요.'); return; }
    if (companies.length === 0) { fail('회사 목록을 불러올 수 없어요. 잠시 뒤 다시 시도해 주세요.'); return; }
    if (!enterCd) { fail('회사를 선택해 주세요.'); return; }
    if (!showPassword) { startSso(); return; }
    if (!id.trim() || !pw) { fail('아이디와 비밀번호를 입력해 주세요.'); return; }
    setError('');
    setLoading(true);
    try {
      await login(enterCd, id.trim(), pw);       // server checks the password and loads the data
    } catch (err) {
      setLoading(false);
      fail(err instanceof Error ? err.message : '로그인에 실패했어요');
      return;
    }
    saveLastEnter(enterCd);
    setLeaving(true);
    setTimeout(onLogin, 620);
  };

  // 비밀번호 찾기(#257): 로그인과 같은 고객사·회사 선택을 쓴다. 고객사가 정해져야 연다.
  const openForgot = () => {
    if (loading || !built) return;
    if (tenant === null) { fail('회사 코드를 먼저 입력해 주세요.'); return; }
    if (!tenant || !companies || companies.length === 0) { fail('회사 목록을 불러오고 있어요. 잠시 뒤 다시 눌러 주세요.'); return; }
    setError('');
    setForgot(true);
  };

  const fail = (msg: string) => {
    setError(msg);
    formRef.current?.animate(
      [{ transform: 'translateX(0)' }, { transform: 'translateX(-10px)' }, { transform: 'translateX(8px)' }, { transform: 'translateX(-5px)' }, { transform: 'translateX(0)' }],
      { duration: 380, easing: 'ease-out' },
    );
  };

  return (
    <div ref={rootRef} className={cx('login', built && 'intro-done', leaving && 'leaving')}>
      <canvas ref={canvasRef} className="intro-canvas" />

      <div className="login__brand">
        <span className="logo-mark" data-build="block">H</span>
        <BuildText text="Glass HR" className="login__brand-name" />
      </div>

      {forgot && companies ? (
        <ForgotPassword api={httpPasswordResetApi} companies={companies} enterCd={enterCd} loginId={id.trim()}
          onBack={() => setForgot(false)} />
      ) : <form
        ref={formRef}
        className="glass login-card"
        data-build="block"
        onSubmit={submit}
        noValidate
      >
        <div className="login-card__head">
          <span className="login-card__mark" data-build="block"><LuLock /></span>
          <h1><BuildText text="다시 오신 걸 환영해요" /></h1>
          <p className="muted"><BuildText text="인사 시스템에 로그인하세요" /></p>
        </div>

        {tenant === null ? (
          <label className="field">
            <span className="field__label">회사 코드</span>
            <span className="input-wrap" data-build="block">
              <LuBuilding2 className="input-wrap__icon" />
              <input ref={codeRef} aria-label="회사 코드" value={code} onChange={(e) => setCode(e.target.value)} autoComplete="organization" autoCapitalize="none" spellCheck={false} placeholder="회사에서 받은 회사 코드" disabled={!built || loading} />
            </span>
          </label>
        ) : <>
        {tenant && (
          <div className="login-card__row">
            <span className="muted"><LuBuilding2 /> {tenant.tenantName}</span>
            {tenant.source === 'CODE' && (
              <button type="button" className="link" onClick={() => void changeCode()} disabled={loading}>회사 코드 지우기</button>
            )}
          </div>
        )}

        {companies && companies.length > 1 && (
          <label className="field">
            <span className="field__label">회사</span>
            <span className="input-wrap" data-build="block">
              <LuBuilding2 className="input-wrap__icon" />
              <select aria-label="회사" value={enterCd} onChange={(e) => setEnterCd(e.target.value)} disabled={!built || loading}>
                <option value="" disabled>회사를 선택하세요</option>
                {companies.map((c) => <option key={c.enterCd} value={c.enterCd}>{c.enterName}</option>)}
              </select>
            </span>
          </label>
        )}

        {showPassword && <>
        <label className="field">
          <span className="field__label"><BuildText text="아이디" /></span>
          <span className="input-wrap" data-build="block">
            <LuUser className="input-wrap__icon" />
            <input ref={idRef} value={id} onChange={(e) => setId(e.target.value)} autoComplete="username" placeholder="사번 또는 아이디" disabled={!built || loading} />
          </span>
        </label>

        <label className="field">
          <span className="field__label"><BuildText text="비밀번호" /></span>
          <span className="input-wrap" data-build="block">
            <LuLock className="input-wrap__icon" />
            <input type={showPw ? 'text' : 'password'} value={pw} onChange={(e) => setPw(e.target.value)} autoComplete="current-password" placeholder="••••••••" disabled={!built || loading} />
            <button type="button" className="input-wrap__eye" onClick={() => setShowPw((v) => !v)} aria-label={showPw ? '비밀번호 숨기기' : '비밀번호 보기'}>
              {showPw ? <LuEyeOff /> : <LuEye />}
            </button>
          </span>
        </label>
        </>}

        </>}

        <div className="login-card__row">
          <label className="check" data-build="block">
            <input type="checkbox" checked={remember} onChange={(e) => setRemember(e.target.checked)} />
            <span>로그인 상태 유지</span>
          </label>
          <a href="#" className="link" onClick={(e) => { e.preventDefault(); openForgot(); }}><BuildText text="비밀번호 찾기" /></a>
        </div>

        <p className={cx('login-card__error', error && 'show')} role="alert">{error}</p>

        {showPassword && (
          <button className="btn btn--primary btn--block" data-build="block" disabled={loading}>
            {loading ? <LuLoaderCircle className="spin" /> : <>{tenant === null ? '다음' : '로그인'} <LuArrowRight /></>}
          </button>
        )}

        {tenant?.ssoEnabled && (
          <button type="button" className={cx('btn btn--block', !showPassword && 'btn--primary')} data-build="block" onClick={startSso} disabled={loading}>
            {loading && !showPassword ? <LuLoaderCircle className="spin" /> : <>회사 계정으로 로그인 <LuArrowRight /></>}
          </button>
        )}
        {tenant?.ssoEnforced && (
          <p className="login-card__hint muted sm">
            <button type="button" className="link" onClick={() => { setError(''); setPasswordMode((v) => !v); }} disabled={loading}>
              {passwordMode ? '회사 계정 로그인으로 돌아가기' : '비상용 관리자 비밀번호 로그인'}
            </button>
          </p>
        )}

        {SHOW_DEMO_HINT && <p className="login-card__hint muted sm"><BuildText text={`데모 회사 코드 ${DEMO_TENANT_CODE}  ·  hr / 1234`} /></p>}
        {/* 무료체험 신청(#178) */}
        <p className="login-card__hint muted sm"><a className="link" href="/trial">회사 계정이 없나요? 무료체험 신청</a></p>
      </form>}

      {!built && (
        <button type="button" className="glass skip" onClick={skip}>건너뛰기</button>
      )}
    </div>
  );
}
