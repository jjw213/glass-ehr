import { useEffect, useState } from 'react';
import { httpMyPasswordApi, type MyPasswordRule } from '../../api/myPassword';
import { Card, CardHead } from '../ui';
import { MyPasswordForm } from '../layout/MyPassword';

/**
 * 첫 로그인 비밀번호 변경(#256, 저장소 주인 결정 2026-12-07). 관리자가 정해 준 비밀번호(법인·체험 첫 관리자, 관리자 초기화)로
 * 들어오면 메뉴·다른 화면 없이 이 화면만 보인다(App.tsx). 서버도 내 정보·내 비밀번호 변경·로그아웃 말고는 403 으로 막는다.
 * 바꾸면 onChanged 로 화면 데이터를 다시 받아 평소 화면으로 간다.
 */
export function ForcedPasswordChange({ loginId, onChanged, onLogout }: {
  loginId: string; onChanged: () => void; onLogout: () => void;
}) {
  const [rule, setRule] = useState<MyPasswordRule | null>(null);
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    let alive = true;
    httpMyPasswordApi.rule().then((r) => { if (alive) setRule(r); }, () => { if (alive) setFailed(true); });
    return () => { alive = false; };
  }, []);

  const logout = <button type="button" className="btn btn--ghost" onClick={onLogout}>로그아웃</button>;
  return (
    <main className="forced-password" aria-label="첫 로그인 비밀번호 변경">
      <Card>
        <CardHead title="비밀번호를 바꿔 주세요"
          sub={`${loginId} 계정은 관리자가 정해 준 비밀번호로 로그인했어요. 새 비밀번호로 바꿔야 다른 메뉴를 쓸 수 있어요`} />
        {rule?.available ? (
          <MyPasswordForm rule={rule} onChanged={onChanged}>{logout}</MyPasswordForm>
        ) : (
          <div className="form-grid">
            <p className="sm muted" role={failed || rule ? 'alert' : 'status'}>
              {failed || rule ? '지금은 비밀번호를 바꿀 수 없어요. 로그아웃한 뒤 관리자에게 문의해 주세요' : '불러오는 중…'}
            </p>
            <div className="btn-row actions">{logout}</div>
          </div>
        )}
      </Card>
    </main>
  );
}
