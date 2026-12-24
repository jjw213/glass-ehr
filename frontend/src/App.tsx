import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { themeClass, themeStyle } from './theme';
import { Scene } from './components/Scene';
import { LoginScreen } from './components/auth/LoginScreen';
import { ForcedPasswordChange } from './components/auth/ForcedPasswordChange';
import { AppShell } from './components/layout/AppShell';
import { StoreProvider, useStore } from './state/store';
import { SessionCtx } from './state/session';
import { OpsApp } from './pages/OpsConsole';
import { httpOpsApi, isOpsPath } from './api/ops';
import { TrialSignup } from './pages/TrialSignup';
import { applyTrial, isTrialPath } from './api/trial';
import { ResetPassword } from './pages/ResetPassword';
import { backgroundApi, loginPhoto, type LoginBackground, type PhotoRef } from './api/display';
import { httpPasswordResetApi, isResetPasswordPath } from './api/passwordReset';

type Phase = 'loading' | 'login' | 'app';

/** 서비스 기본 로그인 배경(#412). 로그인 전 공개 조회라 고객사 정보가 없다. 못 받으면 null(장면). */
function useDefaultLoginPhoto(): PhotoRef | null {
  const [photo, setPhoto] = useState<PhotoRef | null>(null);
  useEffect(() => {
    let alive = true;
    backgroundApi.defaultLogin().then((p) => { if (alive) setPhoto(p); }, () => { if (alive) setPhoto(null); });
    return () => { alive = false; };
  }, []);
  return photo;
}

/**
 * 로그인 전 공개 화면(무료체험 신청·비밀번호 재설정) 뒤 배경. 기본 로그인 배경이 있으면 깔고, 없거나 못 불러오면 지금처럼 아무것도 깔지 않는다.
 */
function PublicFrame({ children }: { children: ReactNode }) {
  const fallback = useDefaultLoginPhoto();
  const [badUrl, setBadUrl] = useState<string | null>(null);
  const shown = fallback && fallback.url !== badUrl ? fallback : null;
  return (
    <div className={shown ? 'public-frame has-photo' : 'public-frame'}>
      {shown && <Scene mode="login" variant="sunset" photo={shown} sharp onPhotoError={setBadUrl} />}
      {children}
    </div>
  );
}

function Root() {
  const { scene, night, photo, data, enterSwitching, restoreSession, refreshSession, signOut, onSessionLost, toast, theme, themePreview } = useStore();
  // 설정 화면에서 고르는 중이면 미리 보기, 아니면 저장된 테마(#392)
  const shownTheme = themePreview ?? theme;
  const [phase, setPhase] = useState<Phase>('loading');
  const [intro, setIntro] = useState(true);   // cursor intro only on first entry
  const [loginKey, setLoginKey] = useState(0);

  const toLogin = useCallback((replayIntro: boolean) => {
    setIntro(replayIntro);
    setLoginKey((k) => k + 1);
    setPhase('login');
  }, []);

  const logout = useCallback(async (replayIntro = false) => {
    await signOut();
    toLogin(replayIntro);
  }, [signOut, toLogin]);

  useEffect(() => onSessionLost(() => toLogin(false)), [onSessionLost, toLogin]);
  useEffect(() => {
    let active = true;
    void restoreSession().then((restored) => {
      if (active) setPhase(restored ? 'app' : 'login');
    });
    return () => { active = false; };
  }, [restoreSession]);

  const inApp = phase === 'app' && !!data;
  // 배경 사진(#391): 앱에서는 서버가 정한 사진, 로그인 화면에서는 loginPhoto 순서(고른 법인의 배경 → 서비스 기본 배경(#412) → 장면).
  // 못 불러온 주소는 빼고 장면으로 돌아간다.
  const [loginBg, setLoginBg] = useState<LoginBackground | null>(null);
  const defaultPhoto = useDefaultLoginPhoto();
  const [badUrl, setBadUrl] = useState<string | null>(null);
  const onLogin = loginPhoto(loginBg, defaultPhoto);
  const wanted = inApp ? photo : onLogin?.photo ?? null;
  const shown = wanted && wanted.url !== badUrl ? wanted : null;

  return (
    <SessionCtx.Provider value={{ logout }}>
      <div className={`${themeClass(night, shownTheme)}${shown ? ' has-photo' : ''}`} style={themeStyle(shownTheme)}>
        <Scene mode={inApp ? 'app' : 'login'} variant={night ? 'night' : scene} photo={shown}
          sharp={!inApp && !!onLogin?.sharp} onPhotoError={setBadUrl} />

        {phase === 'loading' ? (
          <main role="status" aria-live="polite">로그인 상태를 확인하는 중이에요…</main>
        ) : phase === 'app' && enterSwitching ? (
          <main role="status" aria-live="polite">법인 데이터를 불러오는 중이에요…</main>
        ) : inApp && data.me.passwordMustChange ? (
          // 관리자가 정해 준 비밀번호로 들어온 세션(#256): 메뉴 없이 비밀번호 변경 화면만. 바꾸면 화면 데이터를 다시 받는다.
          <ForcedPasswordChange loginId={data.me.loginId}
            onChanged={() => { toast('비밀번호를 바꿨어요'); void refreshSession(); }}
            onLogout={() => void logout()} />
        ) : inApp ? (
          <>
            <div className="sweep" aria-hidden />
            <AppShell />
          </>
        ) : (
          <LoginScreen key={loginKey} intro={intro} onLogin={() => setPhase('app')} onBackground={setLoginBg} />
        )}
      </div>
    </SessionCtx.Provider>
  );
}

/**
 * 로그인 전 공개 화면(무료체험 신청·비밀번호 재설정)의 틀. 앱과 같은 테마 변수·밤 배경 위에 유리 카드로 띄운다.
 * 예전에는 테마 밖에 그려서 입력 칸·체크박스·간격이 하나도 적용되지 않았다(2026-12-25).
 */
function PublicFrame({ children }: { children: ReactNode }) {
  return (
    <div className="theme night public-frame">
      <Scene mode="login" variant="night" />
      <div className="public-frame__body">{children}</div>
    </div>
  );
}

export default function App() {
  // 운영자 콘솔(/ops)은 고객사 화면·세션과 따로다(#176). 고객사 저장소(StoreProvider)를 띄우지 않는다.
  if (isOpsPath(window.location.pathname)) return <OpsApp api={httpOpsApi} />;
  // 무료체험 신청(/trial, #178)은 로그인 전 공개 화면이다. 고객사 저장소를 띄우지 않는다.
  if (isTrialPath(window.location.pathname)) return <PublicFrame><TrialSignup apply={applyTrial} /></PublicFrame>;
  // 비밀번호 재설정 메일 링크(/reset-password?token=…, #257)도 로그인 전 공개 화면이다.
  if (isResetPasswordPath(window.location.pathname)) return <PublicFrame><ResetPassword api={httpPasswordResetApi} /></PublicFrame>;
  return (
    <StoreProvider>
      <Root />
    </StoreProvider>
  );
}
