import { useState } from 'react';
import { LuLogOut, LuPlay, LuMoon, LuBell, LuMessageCircle, LuPalette } from 'react-icons/lu';
import { Card, CardHead, PageHead, Toggle, Avatar } from '../components/ui';
import { ScenePicker } from '../components/BackgroundPhoto';
import { backgroundApi } from '../api/display';
import { useData, useStore, type SceneId } from '../state/store';
import { useSession } from '../state/session';
import { useSupport } from '../state/support';
import { SupportLoginStart } from '../components/SupportLoginStart';
import { MyAccountAccess } from './AccountAccessPage';

const SCENES: { id: SceneId; name: string }[] = [
  { id: 'sunset', name: '노을' },
  { id: 'dawn', name: '새벽' },
  { id: 'night', name: '밤' },
];

export function SettingsPage() {
  const { night, setNight, scene, setDisplay, displayLocked, displayEditable, refreshDisplay, toast, dept, refreshSession } = useStore();
  const { me: ME } = useData();
  const { logout } = useSession();
  const [notiApproval, setNotiApproval] = useState(true);
  const [notiMsg, setNotiMsg] = useState(true);
  const support = useSupport();
  // 사용자 지원 전환 시작(#199). 권한 검사·후보 거르기는 서버가 하고, 화면은 카드 표시만 정한다.
  const canSupportLogin = !support && (ME.permissions ?? []).includes('USER_SUPPORT_LOGIN');

  return (
    <>
      <PageHead title="설정" sub="화면과 알림, 계정을 관리하세요" />
      <div className="grid grid--settings">
        <Card i={1} className="span-2">
          <CardHead title="배경 장면" sub="유리 카드 뒤로 보이는 풍경을 골라요" right={<LuPalette className="muted" />} />
          {/* 회사가 디자인을 고정했으면(#390) 개인 값은 지우지 않고 적용만 하지 않는다. 지원 전환 중에도 바꿀 수 없다. */}
          {displayLocked && <p className="muted sm display-note" role="status">회사에서 정한 디자인을 쓰고 있어요</p>}
          {!displayLocked && support && <p className="muted sm display-note" role="status">사용자 지원 중에는 화면 설정을 바꿀 수 없어요</p>}
          {/* 내 사진(#391)은 장면과 나란히 고른다. 회사 고정·장면 선택만 허용이면 칸을 숨긴다. */}
          <ScenePicker api={backgroundApi} editable={displayEditable} locked={displayLocked} refresh={refreshDisplay} toast={toast}
            scenes={SCENES.map((s) => ({
              id: s.id, name: s.name, active: (night ? 'night' : scene) === s.id,
              onPick: () => setDisplay(s.id === 'night' ? { scene, night: true } : { scene: s.id, night: false }),
            }))} />
        </Card>

        <Card i={2}>
          <CardHead title="내 계정" />
          <div className="me">
            <Avatar name={ME.name} dept={ME.dept} size={56} ring />
            <div>
              <strong>{ME.name}</strong>
              {ME.dept && <span className="muted sm">{dept(ME.dept)?.name}</span>}
              <span className="muted sm">{ME.loginId}</span>
            </div>
          </div>
          <div className="form__actions">
            <button className="btn btn--ghost" onClick={() => logout(true)}><LuPlay /> 인트로 다시 보기</button>
            <button className="btn btn--primary" onClick={() => logout(false)}><LuLogOut /> 로그아웃</button>
          </div>
        </Card>

        <MyAccountAccess />
        {canSupportLogin && <SupportLoginStart onStarted={() => void refreshSession()} />}

        <Card i={3} className="span-3">
          <CardHead title="환경" />
          <ul className="settings-list">
            <li><LuMoon /><div className="grow"><strong>야간 모드</strong><span className="muted sm">유리를 어둡게, 배경을 밤 장면으로 바꿔요</span></div><Toggle checked={night} onChange={setNight} label="야간 모드" /></li>
            <li><LuBell /><div className="grow"><strong>결재 알림</strong><span className="muted sm">새 결재 요청이 오면 알려줘요</span></div><Toggle checked={notiApproval} onChange={(v) => { setNotiApproval(v); toast(v ? '결재 알림을 켰어요' : '결재 알림을 껐어요'); }} label="결재 알림" /></li>
            <li><LuMessageCircle /><div className="grow"><strong>메시지 알림</strong><span className="muted sm">새 메시지를 받으면 알려줘요</span></div><Toggle checked={notiMsg} onChange={(v) => { setNotiMsg(v); toast(v ? '메시지 알림을 켰어요' : '메시지 알림을 껐어요'); }} label="메시지 알림" /></li>
          </ul>
        </Card>
      </div>
    </>
  );
}
