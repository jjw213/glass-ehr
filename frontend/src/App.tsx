import { useCallback, useEffect, useState } from 'react';
import { Scene } from './components/Scene';
import { LoginScreen } from './components/auth/LoginScreen';
import { AppShell } from './components/layout/AppShell';
import { StoreProvider, useStore } from './state/store';
import { SessionCtx } from './state/session';
import { OpsApp } from './pages/OpsConsole';
import { httpOpsApi, isOpsPath } from './api/ops';
import { TrialSignup } from './pages/TrialSignup';
import { applyTrial, isTrialPath } from './api/trial';

type Phase = 'login' | 'app';

function Root() {
  const { scene, night, data, enterSwitching, signOut, onSessionLost } = useStore();
  const [phase, setPhase] = useState<Phase>('login');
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

  const inApp = phase === 'app' && !!data;

  return (
    <SessionCtx.Provider value={{ logout }}>
      <div className={night ? 'theme night' : 'theme'}>
        <Scene mode={inApp ? 'app' : 'login'} variant={night ? 'night' : scene} />
        {phase === 'app' && enterSwitching ? (
          <main role="status" aria-live="polite">법인 데이터를 불러오는 중이에요…</main>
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
  return (
    <StoreProvider>
      <Root />
    </StoreProvider>
  );
}
