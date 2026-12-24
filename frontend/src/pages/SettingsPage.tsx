import { useEffect, useState } from 'react';
import { LuLogOut, LuPlay, LuMoon, LuBell, LuMessageCircle, LuPalette, LuCheck } from 'react-icons/lu';
import { Card, CardHead, PageHead, Toggle, Avatar, Segmented, cx } from '../components/ui';
import { Actions } from '../components/ui/Actions';
import { ScenePicker } from '../components/BackgroundPhoto';
import { ACCENTS, FONT_SIZES, GLASS_LEVELS, backgroundApi, hasSavedTheme, onAccent, themeChanged, type Theme } from '../api/display';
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

const sameTheme = (a: Theme, b: Theme) => a.accent === b.accent && a.glass === b.glass && a.fontSize === b.fontSize;

/**
 * 화면 테마(#392): 강조색·유리 진하기·글자 크기. 고르는 즉시 미리 보이고(store.themePreview), 저장을 눌러야 남는다.
 * `기본값으로` 는 회사 기본값(회사가 안 정했으면 제품 기본값)을 미리 보여 준다. 화면을 떠나면 미리 보기를 버린다.
 */
function ThemeCard() {
  const { theme, companyTheme, savedTheme, themePreview, setThemePreview, saveTheme, displayEditable } = useStore();
  const draft = themePreview ?? theme;
  useEffect(() => () => setThemePreview(null), [setThemePreview]);
  const pick = (t: Partial<Theme>) => setThemePreview({ ...draft, ...t });
  const glassName = GLASS_LEVELS.find((g) => g.id === draft.glass)?.name ?? '보통';
  const fontName = FONT_SIZES.find((f) => f.id === draft.fontSize)?.name ?? '보통';
  // 회사가 로고 색으로 정한 강조색이 목록에 없으면 그 색도 고를 수 있게 앞에 보여 준다.
  const accents = ACCENTS.some((a) => a.color === companyTheme.accent)
    ? ACCENTS : [{ color: companyTheme.accent, name: '회사 색' }, ...ACCENTS];
  const [saving, setSaving] = useState(false);
  // 표시값이 같아도 저장된 원본(명시 값 ↔ 회사 기본값 따름)이 다르면 저장할 수 있다. 고르지 않은 상태에선 저장할 것이 없다.
  const canSave = themePreview !== null && themeChanged(draft, theme, companyTheme, savedTheme);
  const canReset = !sameTheme(draft, companyTheme) || (themePreview === null && hasSavedTheme(savedTheme));

  return (
    <Card i={2} className="span-2">
      <CardHead title="화면 테마" sub="강조색·유리 진하기·글자 크기를 골라요. 저장해야 다음에도 남아요" />
      <div className="theme-form">
        <div className="field">
          <span className="field__label" id="accent-label">강조색</span>
          <div className="accent-swatches" role="radiogroup" aria-labelledby="accent-label">
            {accents.map((a) => (
              <button key={a.color} type="button" role="radio" aria-checked={draft.accent === a.color} aria-label={a.name} title={a.name}
                disabled={!displayEditable} className={cx('accent-swatch', draft.accent === a.color && 'on')}
                style={{ background: a.color, color: onAccent(a.color) }} onClick={() => pick({ accent: a.color })}>
                {draft.accent === a.color && <LuCheck aria-hidden />}
              </button>
            ))}
          </div>
        </div>
        <div className="field">
          <span className="field__label">유리 진하기</span>
          {displayEditable
            ? <Segmented label="유리 진하기" options={GLASS_LEVELS.map((g) => g.name)} value={glassName}
              onChange={(n) => pick({ glass: GLASS_LEVELS.find((g) => g.name === n)?.id ?? 'normal' })} />
            : <span className="muted">{glassName}</span>}
        </div>
        <div className="field">
          <span className="field__label">글자 크기</span>
          {displayEditable
            ? <Segmented label="글자 크기" options={FONT_SIZES.map((f) => f.name)} value={fontName}
              onChange={(n) => pick({ fontSize: FONT_SIZES.find((f) => f.name === n)?.id ?? 'normal' })} />
            : <span className="muted">{fontName}</span>}
        </div>
      </div>
      {displayEditable && (
        <Actions label="화면 테마"
          primary={<button type="button" className="btn btn--primary" disabled={saving || !canSave}
            onClick={async () => { setSaving(true); await saveTheme(draft); setSaving(false); }}>저장</button>}>
          <button type="button" className="btn btn--ghost" disabled={!canReset} onClick={() => setThemePreview(companyTheme)}>기본값으로</button>
        </Actions>
      )}
    </Card>
  );
}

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

        <ThemeCard />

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
