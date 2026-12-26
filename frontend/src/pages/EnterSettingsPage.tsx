import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import { LuChevronLeft, LuChevronRight, LuPencil, LuRefreshCw, LuSearch, LuShieldAlert } from 'react-icons/lu';
import { Badge, Card, CardHead, DateField, Modal, PageHead } from '../components/ui';
import {
  enterSettingApi, validateSetting, PUNCH_MAP_KEY, WEEK_START_KEYS, type EnterSetting, type EnterSettingApi, type SettingChange,
  type WeekStartImpact,
} from '../api/enterSettings';
import {
  tenantSettingApi, validateTenantSetting, type TenantSetting, type TenantSettingApi, type TenantSettings,
} from '../api/tenantSettings';
import { enterImageApi, type EnterImageApi } from '../api/enterImages';
import { canManageEnterCompanies, canManageEnterSettings } from '../nav';
import { EnterImageCard } from './EnterImageCard';
import { BackgroundPhotoCard } from '../components/BackgroundPhoto';
import {
  ACCENT_SETTING_KEY, ON_ACCENT_LIGHT, backgroundApi, hexToRgb, onAccent, rgbToHex, type BackgroundApi,
} from '../api/display';
import { useData, useStore } from '../state/store';
import { empNoRuleApi, type EmpNoRuleApi } from '../api/empNoRule';
import { EmpNoRuleCard } from './EmpNoRuleCard';

/**
 * 시스템관리 > 회사 설정 (#131). 지금 로그인한 법인의 운영 설정(상시근로자 수·알림 일수·주 52시간 근접 기준)을
 * 적용 시작일별로 조회·수정하고 변경 이력을 본다. 인사담당자·관리자만(서버가 EMP_WRITE 로 다시 막는다).
 * 값이 없는 법인은 서버 기본값(application.yml)을 쓴다. 상시근로자 수는 기본값이 없어 '미등록'으로 보인다(#171).
 */
export function EnterSettingsPage() {
  const { me } = useData();
  const { toast, refreshDisplay } = useStore();
  if (!canManageEnterSettings(me.role, me.permissions)) {
    return (
      <>
        <PageHead title="회사 설정" />
        <Card i={1}>
          <CardHead title="인사담당자만 볼 수 있어요" sub="회사 설정은 인사담당자·관리자 계정으로 관리해요" right={<LuShieldAlert className="muted" />} />
        </Card>
      </>
    );
  }
  return (
    <EnterSettingManager api={enterSettingApi} toast={toast} imageApi={enterImageApi} empNoApi={empNoRuleApi}
      photoApi={backgroundApi} onPhotoChanged={() => void refreshDisplay()}
      tenantApi={canManageEnterCompanies(me.permissions) ? tenantSettingApi : undefined} />
  );
}

/** 강조색 설정은 #rrggbb 로, 나머지는 숫자 그대로 보여 준다(#392). */
const settingText = (key: string, v: number) => (key === ACCENT_SETTING_KEY ? rgbToHex(v) : String(v));

/** 회사 강조색 견본과 그 위 자동 글자색(#392). */
function AccentValue({ n }: { n: number }) {
  const hex = rgbToHex(n);
  const on = onAccent(hex);
  return (
    <span className="badge" style={{ background: hex, color: on }}>
      {hex} · 글자 {on === ON_ACCENT_LIGHT ? '흰색' : '검정'}
    </span>
  );
}

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const todayText = () => {
  // 서울 기준 오늘(YYYY-MM-DD)
  const p = new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' }).format(new Date());
  return p;
};

/**
 * 고객사 설정 묶음(#172). 그룹 관리자만 보인다(서버가 ENTER_COMPANY_MANAGE 로 다시 막는다).
 * 적용 시작일 없이 저장 즉시 다음 로그인부터 쓴다.
 */
export function TenantSettingCard({ api, toast }: { api: TenantSettingApi; toast: (text: string) => void }) {
  const [data, setData] = useState<TenantSettings | null>(null);
  const [editing, setEditing] = useState<TenantSetting | null>(null);
  const [value, setValue] = useState('');
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    let alive = true;
    api.list().then((d) => { if (alive) setData(d); }, (e: unknown) => toast(errText(e, '고객사 설정을 불러오지 못했어요')));
    return () => { alive = false; };
  }, [api, toast]);

  const close = useCallback(() => setEditing(null), []);
  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!editing) return;
    const err = validateTenantSetting(editing, value);
    if (err) { setFormError(err); return; }
    setSaving(true);
    try {
      setData(await api.update(editing.key, Number(value)));
      setEditing(null);
      toast(`${editing.label}을(를) 저장했어요`);
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  return (
    <Card i={2}>
      <CardHead title="고객사 설정" sub="고객사의 모든 법인에 같이 적용돼요. 저장하면 다음 로그인부터 써요" />
      {data === null ? (
        <p className="muted code-empty">불러오는 중…</p>
      ) : (
        <div className="table-wrap">
        <table className="code-table table--fill" aria-label="고객사 설정">
          <thead><tr><th>설정</th><th>값</th><th className="hide-sm">범위</th><th /></tr></thead>
          <tbody>
            {data.settings.map((s) => (
              <tr key={s.key}>
                <td>{s.label}</td>
                <td className="num">{s.value}{s.unit} {!s.custom && <Badge tone="blue">기본값</Badge>}</td>
                <td className="hide-sm muted sm">{s.min}~{s.max}{s.unit}</td>
                <td className="code-table__actions btn-row">
                  <button className="btn btn--ghost icon-only" aria-label={`${s.label} 수정`}
                    onClick={() => { setEditing(s); setValue(String(s.value)); setFormError(null); }}><LuPencil /></button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        </div>
      )}
      <Modal open={editing !== null} onClose={close} title={editing ? `${editing.label} 수정` : '설정 수정'}>
        <form className="form" onSubmit={(e) => void submit(e)} noValidate>
          <label className="field">
            <span className="field__label">값 ({editing ? `${editing.min}~${editing.max}${editing.unit}, 기본값 ${editing.defaultValue}${editing.unit}` : ''})</span>
            <input className="input" inputMode="numeric" aria-label="고객사 설정 값" value={value} onChange={(e) => setValue(e.target.value)} />
          </label>
          {formError && <p className="badge badge--red" role="alert">{formError}</p>}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={close}>취소</button>
            <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
          </div>
        </form>
      </Modal>
    </Card>
  );
}

/** 설정 묶음 말고 나눠 보기 쪽 이름(회사 설정 나눠 보기, 2026-12-26). */
const PAGE_EMP_NO = '사번 규칙';
const PAGE_IMAGE = '회사 이미지';
const PAGE_PHOTO = '배경 사진';
const PAGE_TENANT = '고객사 설정';
const PAGE_HISTORY = '변경 이력';

/** 해시 `#enterSettings?group=…` 의 묶음 이름. 없으면 null(첫 묶음). */
function readGroupParam(): string | null {
  try {
    const query = window.location.hash.split('?')[1];
    return query ? new URLSearchParams(query).get('group') : null;
  } catch { return null; }
}

/** 지금 묶음을 해시에 남긴다. 뒤로 가기 기록을 쌓지 않게 바꿔 쓴다. */
function writeGroupParam(group: string) {
  try {
    const [pageId] = window.location.hash.slice(1).split('?');
    const hash = `#${pageId || 'enterSettings'}?${new URLSearchParams({ group }).toString()}`;
    window.history.replaceState(window.history.state, '', `${window.location.pathname}${window.location.search}${hash}`);
  } catch { /* 샌드박스 프레임 */ }
}

/**
 * 화면 본문. 스토어 없이 api·toast 만 받아서 테스트할 수 있다. tenantApi 가 있으면(그룹 관리자) 고객사 설정도 보인다.
 * imageApi 가 있으면 회사 이미지(로고·직인, #370) 묶음도 보인다.
 */
export function EnterSettingManager({ api, toast, tenantApi, imageApi, photoApi, onPhotoChanged, empNoApi }: {
  api: EnterSettingApi; toast: (text: string) => void; tenantApi?: TenantSettingApi; imageApi?: EnterImageApi;
  /** 사번 규칙(V143). 있으면 '사번 규칙' 묶음이 보인다. */
  empNoApi?: EmpNoRuleApi;
  /** 회사 배경 사진(#391). 바꾸면 onPhotoChanged 로 내 화면도 다시 받는다. */
  photoApi?: BackgroundApi; onPhotoChanged?: () => void;
}) {
  const [settings, setSettings] = useState<EnterSetting[] | null>(null);
  const [history, setHistory] = useState<SettingChange[] | null>(null);
  const [reload, setReload] = useState(0);
  const [editing, setEditing] = useState<EnterSetting | null>(null);
  const [effectiveFrom, setEffectiveFrom] = useState('');
  const [value, setValue] = useState('');
  const [formError, setFormError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [impact, setImpact] = useState<WeekStartImpact | null>(null);
  /** #448: 타각 위치 지도를 켤 때 한 번 더 확인(좌표가 외부 지도 제공자로 전달됨). */
  const [mapConfirm, setMapConfirm] = useState(false);

  const fail = useCallback((e: unknown) => toast(errText(e, '알 수 없는 오류가 발생했어요')), [toast]);

  useEffect(() => {
    let alive = true;
    api.list().then((s) => { if (alive) setSettings(s); }, fail);
    api.history().then((h) => { if (alive) setHistory(h); }, fail);
    return () => { alive = false; };
  }, [api, reload, fail]);

  const openEdit = (s: EnterSetting) => {
    setEditing(s); setEffectiveFrom(todayText()); setValue(s.value === null ? '' : String(s.value)); setFormError(null); setMapConfirm(false);
  };
  const close = useCallback(() => { setEditing(null); setMapConfirm(false); }, []);

  const submit = async (e: FormEvent | null, confirmed = false) => {
    e?.preventDefault();
    if (!editing) return;
    const err = validateSetting(editing, effectiveFrom, value);
    if (err) { setFormError(err); return; }
    if (editing.key === PUNCH_MAP_KEY && Number(value) === 1 && editing.value !== 1 && !confirmed) {
      setMapConfirm(true);
      return;
    }
    setMapConfirm(false);
    setSaving(true);
    try {
      await api.update(editing.key, { effectiveFrom, value: Number(value) });
      setEditing(null);
      setReload((n) => n + 1);
      toast(`${editing.label}을(를) 저장했어요`);
      // #355: 주 경계가 바뀌면 다시 계산할 기간(마감 월 제외)을 안내한다. 안내를 못 받아도 저장은 끝났다.
      if (WEEK_START_KEYS.includes(editing.key) && api.weekStartImpact) {
        api.weekStartImpact(effectiveFrom).then(setImpact, fail);
      }
    } catch (ex) {
      setFormError(errText(ex, '저장하지 못했어요'));
    } finally {
      setSaving(false);
    }
  };

  const unitOf = (key: string) => settings?.find((s) => s.key === key)?.unit ?? '';

  /*
   * 묶음별로 나눠 보기(2026-12-26 저장소 주인 요청: 설정이 너무 길다). 한 번에 한 묶음만 보여 주고 이전·다음·묶음 칩으로 옮긴다.
   * 지금 묶음은 주소 해시(#enterSettings?group=…)에 남겨 새로 고침에도 유지한다. 검색어가 있으면 맞는 설정을 묶음 상관없이 모은다.
   * 다른 묶음은 지우지 않고 hidden 으로 숨겨, 카드가 불러 둔 값과 입력 중 상태를 잃지 않게 한다.
   */
  const groups = useMemo(() => (settings ? [...new Set(settings.map((s) => s.group))] : []), [settings]);
  const pages = useMemo(() => [
    ...groups,
    ...(empNoApi ? [PAGE_EMP_NO] : []),
    ...(imageApi ? [PAGE_IMAGE] : []), ...(photoApi ? [PAGE_PHOTO] : []), ...(tenantApi ? [PAGE_TENANT] : []), PAGE_HISTORY,
  ], [groups, imageApi, photoApi, tenantApi, empNoApi]);
  const [page, setPageState] = useState<string | null>(readGroupParam);
  const current = page !== null && pages.includes(page) ? page : pages[0];
  const index = pages.indexOf(current);
  const setPage = (p: string) => { setPageState(p); writeGroupParam(p); };
  const [query, setQuery] = useState('');
  const q = query.trim().toLowerCase();
  const matches = (s: EnterSetting) => !q || s.label.toLowerCase().includes(q) || s.group.toLowerCase().includes(q);
  const showGroup = (g: string) => (q ? (settings ?? []).some((s) => s.group === g && matches(s)) : current === g);
  const showPage = (p: string) => !q && current === p;

  return (
    <>
      <PageHead
        title="회사 설정"
        sub="지금 법인의 운영 설정이에요. 상시근로자 수는 규모별 법령 적용 기준(적용 최소 상시근로자 수)과 비교해요"
        right={<button className="glass pill" onClick={() => setReload((n) => n + 1)} aria-label="새로 고침"><LuRefreshCw /> 새로 고침</button>}
      />

      {impact && (
        <Card i={1}>
          <CardHead title="1주 시작 요일이 바뀌었어요" sub={impact.message}
            right={<button className="btn btn--ghost" onClick={() => setImpact(null)}>닫기</button>} />
        </Card>
      )}

      <div className="settings-pager__top">
        <label className="glass search settings-pager__search">
          <LuSearch aria-hidden />
          <input type="search" placeholder="설정 이름 검색" aria-label="설정 이름 검색" value={query}
            onChange={(e) => setQuery(e.target.value)} />
        </label>
        {!q && (
          <div className="chips settings-pager__chips" role="tablist" aria-label="설정 묶음">
            {pages.map((p) => (
              <button key={p} type="button" role="tab" aria-selected={p === current}
                className={`btn btn--ghost btn--chip${p === current ? ' on' : ''}`} onClick={() => setPage(p)}>{p}</button>
            ))}
          </div>
        )}
      </div>

      <div hidden={settings !== null && !groups.some(showGroup)}>
      <Card i={1}>
        <CardHead title={q ? `'${query.trim()}' 검색 결과` : current} sub="적용 시작일별로 값을 둬요. 과거 날짜로 다시 계산하면 그 날짜의 값을 써요" />
        {settings === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : (
          // 묶음('규모', '운영 설정' #172)마다 표 하나.
          [...new Set(settings.map((s) => s.group))].map((g) => (
          <div className="table-wrap" key={g} hidden={!showGroup(g)}>
          <table className="code-table table--fill" aria-label={g}>
            <thead>
              <tr><th>{g}</th><th>오늘 값</th><th className="hide-sm">적용 시작일별 값</th><th /></tr>
            </thead>
            <tbody>
              {settings.filter((s) => s.group === g).map((s) => (
                <tr key={s.key} hidden={!matches(s)}>
                  <td>{s.label}</td>
                  <td className="num">
                    {s.value === null
                      ? <Badge tone="red">미등록</Badge>
                      : <>{s.key === ACCENT_SETTING_KEY ? <AccentValue n={s.value} /> : <>{s.value}{s.unit}</>} {s.effectiveFrom === null && <Badge tone="blue">기본값</Badge>}</>}
                  </td>
                  <td className="hide-sm muted sm">
                    {s.entries.length === 0 ? '—' : s.entries.map((e) => `${e.effectiveFrom}부터 ${settingText(s.key, e.value)}${s.unit}`).join(' · ')}
                  </td>
                  <td className="code-table__actions btn-row">
                    <button className="btn btn--ghost icon-only" onClick={() => openEdit(s)} aria-label={`${s.label} 수정`}><LuPencil /></button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          </div>
          ))
        )}
      </Card>
      </div>

      {empNoApi && <div hidden={!showPage(PAGE_EMP_NO)}><EmpNoRuleCard api={empNoApi} toast={toast} /></div>}

      {imageApi && <div hidden={!showPage(PAGE_IMAGE)}><EnterImageCard api={imageApi} toast={toast} /></div>}

      {photoApi && <div hidden={!showPage(PAGE_PHOTO)}><BackgroundPhotoCard api={photoApi} toast={toast} onChanged={onPhotoChanged} /></div>}

      {tenantApi && <div hidden={!showPage(PAGE_TENANT)}><TenantSettingCard api={tenantApi} toast={toast} /></div>}

      <div hidden={!showPage(PAGE_HISTORY)}>
      <Card i={2}>
        <CardHead title="변경 이력" sub="최근 것부터" />
        {history === null ? (
          <p className="muted code-empty">불러오는 중…</p>
        ) : history.length === 0 ? (
          <p className="muted code-empty">변경 이력이 없어요</p>
        ) : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="변경 이력">
              <thead>
                <tr><th>변경 시각</th><th>설정</th><th>적용 시작일</th><th>값</th><th className="hide-sm">변경자</th></tr>
              </thead>
              <tbody>
                {history.map((c) => (
                  <tr key={c.histId}>
                    <td className="sm nowrap" data-label="변경 시각">{c.changedAt.replace('T', ' ').slice(0, 16)}</td>
                    <td className="table__main">{c.label}</td>
                    <td data-label="적용 시작일">{c.effectiveFrom}</td>
                    <td data-label="값">{c.oldValue === null ? `새로 등록 ${settingText(c.key, c.newValue)}` : `${settingText(c.key, c.oldValue)} → ${settingText(c.key, c.newValue)}`}{unitOf(c.key)}</td>
                    <td className="hide-sm" data-label="변경자">{c.changedBy}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
      </div>

      {!q && pages.length > 1 && (
        <nav className="settings-pager" aria-label="설정 묶음 이동">
          <span className="muted sm" aria-live="polite">{current} · {index + 1} / {pages.length}</span>
          <div className="btn-row">
            <button type="button" className="btn btn--ghost" disabled={index <= 0} onClick={() => setPage(pages[index - 1])}><LuChevronLeft /> 이전</button>
            <button type="button" className="btn btn--primary" disabled={index >= pages.length - 1} onClick={() => setPage(pages[index + 1])}>다음 <LuChevronRight /></button>
          </div>
        </nav>
      )}

      <Modal open={editing !== null} onClose={close} title={editing ? `${editing.label} 수정` : '설정 수정'}>
        {mapConfirm ? (
          <div className="form" role="alertdialog" aria-label="타각 위치 지도 켜기 확인">
            <p>지도를 켜면 관리자가 타각 위치 창에서 좌표를 연 뒤 지도를 볼 때, 그 좌표가 외부 지도 제공자(OpenStreetMap)로 전달돼요.</p>
            <p className="muted sm">카카오맵·네이버 지도 열기 버튼은 누를 때만 그 서비스로 좌표가 전달돼요. 직원 위치정보 동의 안내에도 이 내용이 더해지고, 직원은 다음 휴대폰 출퇴근 때 위치정보 동의를 다시 해야 위치가 기록돼요.</p>
            <div className="form__actions">
              <button type="button" className="btn btn--ghost" onClick={() => setMapConfirm(false)}>취소</button>
              <button type="button" className="btn btn--primary" disabled={saving} onClick={() => void submit(null, true)}>켜기</button>
            </div>
          </div>
        ) : (
        <form className="form" onSubmit={(e) => void submit(e)}>
          <label className="field">
            <span className="field__label">적용 시작일 (이 날짜부터 새 값을 써요)</span>
            <DateField aria-label="적용 시작일" value={effectiveFrom} onChange={setEffectiveFrom} />
          </label>
          <label className="field">
            <span className="field__label">값 ({editing ? `${editing.min}~${editing.max}${editing.unit}, ${editing.defaultValue === null ? '기본값 없음' : `기본값 ${editing.defaultValue}${editing.unit}`}` : ''})</span>
            {editing?.key === ACCENT_SETTING_KEY ? (
              // 회사 강조색(#392): 로고 색에 맞춰 직접 고른다. 그 위 글자는 흰색·검정 중 대비가 큰 쪽을 자동으로 쓴다.
              <span className="enter-accent">
                <input type="color" aria-label="값" value={rgbToHex(Number(value) || 0)} onChange={(e) => setValue(String(hexToRgb(e.target.value)))} />
                <AccentValue n={Number(value) || 0} />
              </span>
            ) : (
              <input className="input" inputMode="numeric" aria-label="값" value={value} onChange={(e) => setValue(e.target.value)} />
            )}
          </label>
          {formError && <p className="badge badge--red" role="alert">{formError}</p>}
          <div className="form__actions">
            <button type="button" className="btn btn--ghost" onClick={close}>취소</button>
            <button type="submit" className="btn btn--primary" disabled={saving}>{saving ? '저장 중…' : '저장'}</button>
          </div>
        </form>
        )}
      </Modal>
    </>
  );
}
