import { useCallback, useEffect, useState } from 'react';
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
import { httpPasswordResetApi, isResetPasswordPath } from './api/passwordReset';

type Phase = 'loading' | 'login' | 'app';

function Root() {
  const { scene, night, data, enterSwitching, restoreSession, refreshSession, signOut, onSessionLost, toast, theme, themePreview } = useStore();
  // 설정 화면에서 고르는 중이면 미리 보기, 아니면 저장된 테마(#392)
  const shown = themePreview ?? theme;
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

  return (
    <SessionCtx.Provider value={{ logout }}>
      <div className={themeClass(night, shown)} style={themeStyle(shown)}>
        <Scene mode={inApp ? 'app' : 'login'} variant={night ? 'night' : scene} />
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
          <LoginScreen key={loginKey} intro={intro} onLogin={() => setPhase('app')} />
        )}
      </div>
    </SessionCtx.Provider>
  );
}

export default function App() {
  // 운영자 콘솔(/ops)은 고객사 화면·세션과 따로다(#176). 고객사 저장소(StoreProvider)를 띄우지 않는다.
  if (isOpsPath(window.location.pathname)) return <OpsApp api={httpOpsApi} />;
  // 무료체험 신청(/trial, #178)은 로그인 전 공개 화면이다. 고객사 저장소를 띄우지 않는다.
  if (isTrialPath(window.location.pathname)) return <TrialSignup apply={applyTrial} />;
  // 비밀번호 재설정 메일 링크(/reset-password?token=…, #257)도 로그인 전 공개 화면이다.
  if (isResetPasswordPath(window.location.pathname)) return <ResetPassword api={httpPasswordResetApi} />;
  return (
    <StoreProvider>
      <Root />
    </StoreProvider>
  );
}
