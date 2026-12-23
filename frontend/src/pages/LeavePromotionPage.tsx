import { useCallback, useEffect, useState } from 'react';
import { Actions, Badge, Card, CardHead, DateField, PageHead, Segmented } from '../components/ui';
import { TargetRuleEditor } from '../components/TargetRuleEditor';
import { EMPTY_TARGET_RULE } from '../api/targetRules';
import { seoulToday } from '../api/agreements';
import { seoulTime } from '../api/punches';
import {
  AUTO_ACTION_LABEL, canSubmitPlan, CHANNEL_LABEL, DEFAULT_PROMO_SETTING, leavePromotionApi, METHOD_LABEL, OVERDUE_LABEL,
  parseDates, SECOND_RULE_LABEL, SEND_MODE_LABEL, STAGE_LABEL, TRACK_LABEL,
  type DeliveryMethod, type DesignatedDayRow, type LeavePromotionApi, type PromoSetting, type PromoSettingInput,
  type PromoSettingsView, type PromoTemplateOption, type PromotionNotice, type PromotionTarget, type SecondDateRule,
  type SendMode,
} from '../api/leavePromotion';
import { saveFile } from '../api/employeeImport';
import { useData } from '../state/store';

/**
 * 연차 사용 촉진 (#35, 근로기준법 제61조).
 * - 사원: 받은 통지와 기한을 보고, 전자 통지를 수신 확인하고, 1차 촉구에 대해 사용 시기를 제출한다.
 * - 인사담당(EMP_READ_ALL·EMP_WRITE): 촉진 대상·기한 지난 미통지자 목록, 1차·2차 통지 발송, 서면 수령일 기록.
 * 기한 계산·권한 검사는 서버가 한다. 화면은 메뉴·버튼만 숨긴다.
 */
export function LeavePromotionPage() {
  const { me } = useData();
  return (
    <LeavePromotionWorkspace api={leavePromotionApi} empId={me.empId} today={seoulToday()}
      canRead={me.permissions.includes('EMP_READ_ALL')} canWrite={me.permissions.includes('EMP_WRITE')} />
  );
}

const errorOf = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);

export function LeavePromotionWorkspace({ api, empId, today, canRead, canWrite }: {
  api: LeavePromotionApi; empId: number | null; today: string; canRead: boolean; canWrite: boolean;
}) {
  const [version, setVersion] = useState(0);
  const refresh = useCallback(() => setVersion((v) => v + 1), []);
  const [tab, setTab] = useState<(typeof TABS)[number]>(TABS[0]);
  const [settings, setSettings] = useState<PromoSettingsView | null>(null);
  const [settingsError, setSettingsError] = useState<string | null>(null);
  const hasSettings = canRead && !!api.settings;

  useEffect(() => {
    if (!hasSettings || !api.settings) return;
    let alive = true;
    api.settings()
      .then((v) => { if (alive) { setSettings(v); setSettingsError(null); } })
      .catch((e) => { if (alive) setSettingsError(errorOf(e, '설정을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, hasSettings, version]);

  // 설정이 없거나 못 불러오면 기본값(사용·담당자 발송)으로 그린다. 서버도 같은 기본값으로 판단한다.
  const setting = settings?.current ?? DEFAULT_PROMO_SETTING;
  return (
    <>
      <PageHead title="연차 사용 촉진" sub="사용기간이 끝나기 전 미사용 연차를 알리고 사용 시기를 정해요 (근로기준법 제61조)" />
      {empId != null && <MyNotices api={api} empId={empId} today={today} version={version} onDone={refresh} />}
      {hasSettings && <Segmented options={TABS} value={tab} onChange={setTab} label="연차 사용 촉진 화면" />}
      {settingsError && <p className="badge badge--red" role="alert">{settingsError}</p>}
      {canRead && tab === TABS[0] && (setting.enabled ? (
        <>
          <HrTargets api={api} canWrite={canWrite} version={version} onDone={refresh} secondRule={setting.secondDateRule} />
          {api.refusalDay && setting.refusalNotice && <DesignatedDay api={api} today={today} canWrite={canWrite} />}
        </>
      ) : (
        <Card i={2}>
          <p className="badge badge--amber" role="status">
            연차 사용 촉진 제도를 사용하지 않아요. 촉진 대상·미통지자 목록과 통지 버튼을 숨겼어요.
            촉진을 하지 않으면 사용하지 않은 연차에 대한 미사용수당은 면제되지 않아요 (근로기준법 제61조).
          </p>
        </Card>
      ))}
      {hasSettings && tab === TABS[1] && settings && (
        <PromoSettingsTab api={api} view={settings} today={today} canWrite={canWrite} onSaved={refresh} />
      )}
    </>
  );
}

const TABS = ['촉진 대상', '설정'] as const;

// ---------------------------------------------------------------- 설정 탭 (#303)

const toInput = (s: PromoSetting, effectiveFrom: string): PromoSettingInput => ({
  effectiveFrom, enabled: s.enabled, underOneYear: s.underOneYear, targetRule: s.targetRule,
  refusalNotice: s.refusalNotice, sendMode: s.sendMode, secondDateRule: s.secondDateRule, remindDays: s.remindDays,
  firstTemplateId: s.firstTemplateId, secondTemplateId: s.secondTemplateId,
});

/** 통지문 양식 선택. 빈 값 = 사용 중 양식(없으면 발송 때 기본 양식을 만든다). 사용 안 함 양식은 고를 수 없다. */
function TemplateSelect({ label, options, value, disabled, onChange }: {
  label: string; options: PromoTemplateOption[]; value: number | null; disabled: boolean; onChange: (v: number | null) => void;
}) {
  return (
    <label className="field">
      <span className="field__label">{label}</span>
      <select className="input" aria-label={label} value={value ?? ''} disabled={disabled}
        onChange={(e) => onChange(e.target.value === '' ? null : Number(e.target.value))}>
        <option value="">사용 중 양식 (없으면 기본 양식)</option>
        {options.map((o) => (
          <option key={o.templateId} value={o.templateId} disabled={!o.use}>{o.name}{o.use ? '' : ' (사용 안 함)'}</option>
        ))}
      </select>
    </label>
  );
}

/**
 * 법인별 촉진 설정. 법정 기한·일수는 설정하지 않는다(legal_rate). 저장은 적용 시작일 행으로 남고(오늘 이후만) 변경 기록이 쌓인다.
 * 통지문 양식은 문서 양식 엔진(#221)의 '연차 사용 촉진 1차·2차 통지문' 양식에서 고르고, 발송 때 PDF 로 보관한다.
 */
function PromoSettingsTab({ api, view, today, canWrite, onSaved }: {
  api: LeavePromotionApi; view: PromoSettingsView; today: string; canWrite: boolean; onSaved: () => void;
}) {
  const [f, setF] = useState<PromoSettingInput>(() => toInput(view.current, today));
  const [error, setError] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);
  const set = (p: Partial<PromoSettingInput>) => { setF((cur) => ({ ...cur, ...p })); setSaved(false); };
  const disabled = !canWrite || busy;

  const changeDate = (effectiveFrom: string) => {
    const row = view.rows.find((r) => r.effectiveFrom === effectiveFrom);
    set(row ? toInput(row, effectiveFrom) : { effectiveFrom });
  };

  const save = async () => {
    if (!api.saveSettings) return;
    if (!f.effectiveFrom || f.effectiveFrom < today) { setError('적용 시작일은 오늘 이후로 정해 주세요'); return; }
    if (!Number.isInteger(f.remindDays) || f.remindDays < 0 || f.remindDays > 60) { setError('사전 알림은 0~60일로 적어 주세요'); return; }
    setBusy(true);
    setError(null);
    try {
      await api.saveSettings(f);
      setSaved(true);
      onSaved();
    } catch (ex) {
      setError(errorOf(ex, '설정을 저장하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <Card i={2}>
        <CardHead title="촉진 설정" sub="법정 기한·일수는 법령 기준값을 그대로 써요. 바꾸면 적용 시작일부터 새 설정이 적용돼요" />
        <div className="form">
          <label className="field">
            <input type="checkbox" aria-label="촉진 제도 사용" checked={f.enabled} disabled={disabled} onChange={(e) => set({ enabled: e.target.checked })} />
            <span className="field__label">촉진 제도 사용</span>
          </label>
          {!f.enabled && <p className="badge badge--amber">끄면 촉진 대상 목록과 통지 버튼을 숨겨요. 미사용 연차 수당은 면제되지 않아요</p>}
          <label className="field">
            <input type="checkbox" aria-label="1년 미만 근로자 촉진" checked={f.underOneYear} disabled={disabled} onChange={(e) => set({ underOneYear: e.target.checked })} />
            <span className="field__label">계속근로 1년 미만 근로자도 촉진 (근로기준법 제61조 제2항)</span>
          </label>
          <label className="field">
            <input type="checkbox" aria-label="적용 대상 조건 사용" checked={f.targetRule !== null} disabled={disabled}
              onChange={(e) => set({ targetRule: e.target.checked ? EMPTY_TARGET_RULE : null })} />
            <span className="field__label">적용 대상 조건 (끄면 전체 사원)</span>
          </label>
          {f.targetRule && <TargetRuleEditor value={f.targetRule} onChange={(t) => set({ targetRule: t })} date={f.effectiveFrom || today} disabled={disabled} />}
          <label className="field">
            <span className="field__label">발송 방식</span>
            <select className="input" aria-label="발송 방식" value={f.sendMode} disabled={disabled} onChange={(e) => set({ sendMode: e.target.value as SendMode })}>
              {(Object.keys(SEND_MODE_LABEL) as SendMode[]).map((k) => <option key={k} value={k}>{SEND_MODE_LABEL[k]}</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field__label">2차 지정 통보 날짜</span>
            <select className="input" aria-label="2차 날짜 규칙" value={f.secondDateRule} disabled={disabled} onChange={(e) => set({ secondDateRule: e.target.value as SecondDateRule })}>
              {(Object.keys(SECOND_RULE_LABEL) as SecondDateRule[]).map((k) => <option key={k} value={k}>{SECOND_RULE_LABEL[k]}</option>)}
            </select>
          </label>
          <label className="field">
            <span className="field__label">담당자 사전 알림 (통지 기한 며칠 전, 사내 메시지)</span>
            <input className="input" type="number" min={0} max={60} aria-label="사전 알림 일수" value={f.remindDays} disabled={disabled}
              onChange={(e) => set({ remindDays: Number(e.target.value) })} />
          </label>
          <label className="field">
            <input type="checkbox" aria-label="노무수령 거부 통지 사용" checked={f.refusalNotice} disabled={disabled} onChange={(e) => set({ refusalNotice: e.target.checked })} />
            <span className="field__label">지정일 출근 시 노무수령 거부 통지</span>
          </label>
          <TemplateSelect label="1차 촉구 통지문 양식" options={view.firstTemplates} value={f.firstTemplateId} disabled={disabled}
            onChange={(v) => set({ firstTemplateId: v })} />
          <TemplateSelect label="2차 지정 통보 통지문 양식" options={view.secondTemplates} value={f.secondTemplateId} disabled={disabled}
            onChange={(v) => set({ secondTemplateId: v })} />
          <p className="muted sm">양식은 문서 양식 화면에서 고칠 수 있어요. 통지를 보낼 때 고른 양식으로 통지문 PDF 를 만들어 보관해요</p>
          <label className="field">
            <span className="field__label">적용 시작일</span>
            <DateField value={f.effectiveFrom} onChange={changeDate} min={today} aria-label="적용 시작일" />
          </label>
        </div>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {saved && <p className="badge badge--green" role="status">저장했어요</p>}
        {canWrite && api.saveSettings && (
          <Actions primary={<button className="btn btn--primary" type="button" disabled={busy} onClick={() => void save()}>설정 저장</button>} />
        )}
      </Card>
      <Card i={3}>
        <CardHead title="변경 기록" sub="저장할 때마다 이전 값과 새 값을 남겨요" />
        {view.changes.length === 0 ? <p className="muted code-empty">변경 기록이 없어요</p> : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="설정 변경 기록">
              <thead><tr><th>적용 시작일</th><th>변경자</th><th>변경 시각</th></tr></thead>
              <tbody>
                {view.changes.map((c) => (
                  <tr key={c.histId}>
                    <td className="table__main">{c.effectiveFrom}</td><td data-label="변경자">{c.changedBy}</td>
                    <td data-label="변경 시각">{c.changedAt.slice(0, 16).replace('T', ' ')}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
      <Card i={4}>
        <CardHead title="자동 발송 기록" sub="매일 새벽 배치가 1차 촉구 발송·담당자 알림을 남겨요" />
        {view.autoLogs.length === 0 ? <p className="muted code-empty">자동 발송 기록이 없어요</p> : (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="자동 발송 기록">
              <thead><tr><th>실행일</th><th>사원</th><th>사용기간 끝</th><th>결과</th></tr></thead>
              <tbody>
                {view.autoLogs.map((l) => (
                  <tr key={l.logId}>
                    <td className="table__main">{l.runDate}</td><td data-label="사원">{l.empId}</td>
                    <td data-label="사용기간 끝">{l.useEndDate}</td>
                    <td data-label="결과">{AUTO_ACTION_LABEL[l.action] ?? l.action}{l.detail ? ` · ${l.detail}` : ''}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Card>
    </>
  );
}

// ---------------------------------------------------------------- 지정일 출근 (#291)

/**
 * 근태 담당: 그날 2차 지정 통보로 정한 연차 사용일인 사원, 첫 출근 타각, 노무수령 거부 통지·사원 확인 현황.
 * 수동 통지는 오늘만(타각 없이 출근한 사원 등). 통지 기록은 고칠 수 없다(증빙). 서면 통지서 PDF 는 후속 제안.
 */
function DesignatedDay({ api, today, canWrite }: { api: LeavePromotionApi; today: string; canWrite: boolean }) {
  const [date, setDate] = useState(today);
  const [rows, setRows] = useState<DesignatedDayRow[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [version, setVersion] = useState(0);

  useEffect(() => {
    if (!api.refusalDay) return;
    let alive = true;
    api.refusalDay(date)
      .then((r) => { if (alive) { setRows(r); setError(null); } })
      .catch((e) => { if (alive) { setRows(null); setError(errorOf(e, '지정일 출근 현황을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, date, version]);

  const manual = async (r: DesignatedDayRow) => {
    if (!api.manualRefusal) return;
    setBusy(true);
    setError(null);
    try {
      await api.manualRefusal(r.empId);
      setVersion((v) => v + 1);
    } catch (ex) {
      setError(errorOf(ex, '통지하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Card i={3}>
      <CardHead title="지정일 출근 · 노무수령 거부 통지"
        sub="회사가 지정한 연차 사용일에 출근하면 근로를 받지 않는다고 알리고 기록해요(근로기준법 제61조). 기록은 고칠 수 없어요" />
      <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        <label className="field">
          <span className="field__label">날짜</span>
          <DateField value={date} onChange={setDate} aria-label="지정일 날짜" />
        </label>
        {error && <p className="badge badge--red" role="alert">{error}</p>}
        {rows && rows.length === 0 && <p className="muted code-empty">이날 연차 사용 시기 지정일인 사원이 없어요</p>}
        {rows && rows.length > 0 && (
          <div className="table-wrap">
            <table className="code-table table--cards" aria-label="지정일 출근 현황">
              <thead><tr><th>사번</th><th>이름</th><th>출근 타각</th><th>통지</th><th>사원 확인</th><th /></tr></thead>
              <tbody>
                {rows.map((r) => (
                  <tr key={r.empId}>
                    <td data-label="사번">{r.empNo}</td>
                    <td className="table__main">{r.name}</td>
                    <td data-label="출근 타각">{r.firstInAt ? seoulTime(r.firstInAt) : '—'}</td>
                    <td data-label="통지">
                      {r.notice
                        ? <>{seoulTime(r.notice.notifiedAt)} <Badge tone="amber">{CHANNEL_LABEL[r.notice.channel]}</Badge></>
                        : r.firstInAt ? <Badge tone="red">통지 없음</Badge> : '—'}
                    </td>
                    <td data-label="사원 확인">
                      {r.notice?.acknowledgedAt ? seoulTime(r.notice.acknowledgedAt) : r.notice ? <Badge>확인 전</Badge> : '—'}
                    </td>
                    <td className="code-table__actions btn-row">
                      {canWrite && api.manualRefusal && !r.notice && date === today && (
                        <button className="btn btn--primary" type="button" disabled={busy} onClick={() => void manual(r)}>수동 통지</button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </div>
    </Card>
  );
}

function deadlineText(t: PromotionTarget) {
  return `1차 촉구 ${t.firstNoticeFrom} ~ ${t.firstNoticeTo} · 2차 통보 ${t.secondNoticeDeadline}까지`;
}

// ---------------------------------------------------------------- 사원 화면

function MyNotices({ api, empId, today, version, onDone }: {
  api: LeavePromotionApi; empId: number; today: string; version: number; onDone: () => void;
}) {
  const [rows, setRows] = useState<PromotionTarget[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [plans, setPlans] = useState<Record<number, string>>({});
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    api.forEmployee(empId)
      .then((r) => { if (alive) setRows(r); })
      .catch((e) => { if (alive) setError(errorOf(e, '통지를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, empId, version]);

  const run = async (f: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await f();
      onDone();
    } catch (ex) {
      setError(errorOf(ex, '처리하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  const submit = (n: PromotionNotice) => {
    const parsed = parseDates(plans[n.noticeId] ?? '');
    if ('error' in parsed) { setError(parsed.error); return; }
    void run(() => api.submitPlan(n.noticeId, parsed.dates));
  };

  const notice = (n: PromotionNotice) => (
    <div key={n.noticeId} aria-label={`${STAGE_LABEL[n.stage]} 통지`}>
      <p><Badge tone={n.stage === 'FIRST' ? 'blue' : 'amber'}>{STAGE_LABEL[n.stage]}</Badge> {METHOD_LABEL[n.deliveryMethod]} · 발송 {n.sentAt.slice(0, 10)}
        {n.receivedAt ? ` · 수신 ${n.receivedAt.slice(0, 10)}` : ' · 수신 확인 전'}</p>
      <pre className="muted sm" style={{ whiteSpace: 'pre-wrap' }}>{n.noticeText}</pre>
      {api.noticePdf && (
        <button className="btn" type="button" disabled={busy} onClick={() => void run(async () => { if (api.noticePdf) saveFile(await api.noticePdf(n.noticeId)); })}>통지문 PDF</button>
      )}
      {n.receivedAt == null && n.deliveryMethod === 'ELECTRONIC' && (
        <button className="btn btn--primary" type="button" disabled={busy} onClick={() => void run(() => api.receive(n.noticeId))}>수신 확인</button>
      )}
      {n.useDates.length > 0 && <p>{n.stage === 'FIRST' ? '제출한 사용 시기' : '회사가 지정한 사용 시기'}: {n.useDates.join(', ')}</p>}
      {canSubmitPlan(n, today) && (
        <div>
          <label className="field">
            <span className="field__label">사용할 날짜({n.replyDeadline}까지 제출, 쉼표로 구분, 미사용 {n.unusedDays}일 이내)</span>
            <input className="input" value={plans[n.noticeId] ?? ''} placeholder="2099-08-01, 2099-08-02" aria-label="사용 시기"
              onChange={(e) => setPlans((p) => ({ ...p, [n.noticeId]: e.target.value }))} />
          </label>
          <button className="btn btn--primary" type="button" disabled={busy} onClick={() => submit(n)}>사용 시기 제출</button>
        </div>
      )}
    </div>
  );

  return (
    <Card i={1}>
      <CardHead title="내 연차 사용 촉진 통지" sub="1차 촉구를 받으면 회신 기한까지 사용할 날짜를 제출해 주세요. 제출하지 않으면 회사가 날짜를 정해 알려 드려요" />
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {rows && rows.length === 0 && <p className="muted code-empty">촉진 대상 연차가 없어요</p>}
      {rows?.map((t) => (
        <section key={`${t.track}-${t.useEndDate}`} aria-label={`사용기간 ${t.useEndDate}`}>
          <h4>{TRACK_LABEL[t.track]} · 사용기간 {t.useEndDate}까지 · 미사용 {t.unusedDays}일</h4>
          <p className="muted sm">{deadlineText(t)}</p>
          {t.firstNotice && notice(t.firstNotice)}
          {t.secondNotice && notice(t.secondNotice)}
        </section>
      ))}
    </Card>
  );
}

// ---------------------------------------------------------------- 인사담당 화면

const VIEWS = ['기한 지난 미통지자', '전체 대상'] as const;

function HrTargets({ api, canWrite, version, onDone, secondRule = 'MANUAL_ONLY' }: {
  api: LeavePromotionApi; canWrite: boolean; version: number; onDone: () => void; secondRule?: SecondDateRule;
}) {
  const [view, setView] = useState<(typeof VIEWS)[number]>(VIEWS[0]);
  const [method, setMethod] = useState<DeliveryMethod>('ELECTRONIC');
  const [rows, setRows] = useState<PromotionTarget[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const showDates = async (target: PromotionTarget) => {
    setBusy(true);
    setError(null);
    try {
      const details = await api.forEmployee(target.empId);
      const detail = details.find((t) => t.track === target.track && t.useEndDate === target.useEndDate);
      if (!detail) throw new Error('사원의 사용 시기 상세를 찾지 못했어요');
      setRows((current) => current?.map((t) => t.empId === target.empId && t.track === target.track
        && t.useEndDate === target.useEndDate ? detail : t) ?? current);
    } catch (ex) {
      setError(errorOf(ex, '사용 시기를 불러오지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  useEffect(() => {
    let alive = true;
    api.targets(view === VIEWS[0])
      .then((r) => { if (alive) setRows(r); })
      .catch((e) => { if (alive) { setRows(null); setError(errorOf(e, '목록을 불러오지 못했어요')); } });
    return () => { alive = false; };
  }, [api, view, version]);

  const run = async (f: () => Promise<unknown>) => {
    setBusy(true);
    setError(null);
    try {
      await f();
      onDone();
    } catch (ex) {
      setError(errorOf(ex, '처리하지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  const sendFirst = (t: PromotionTarget) => void run(() => api.send({ empId: t.empId, track: t.track, useEndDate: t.useEndDate, stage: 'FIRST', deliveryMethod: method }));
  const sendSecond = async (t: PromotionTarget) => {
    // 균등 배분 규칙이면 서버 초안을 입력칸에 채워 두고 담당자가 확인·수정해 보낸다(자동 확정 금지, #303).
    let draft = '';
    if (secondRule === 'EVEN_DRAFT' && api.secondDraft) {
      try {
        draft = (await api.secondDraft(t.empId, t.track, t.useEndDate)).dates.join(', ');
      } catch (ex) {
        setError(errorOf(ex, '균등 배분 초안을 만들지 못했어요'));
      }
    }
    const text = window.prompt(`회사가 지정할 사용 날짜(쉼표로 구분, 미사용 ${t.unusedDays}일 이내)`, draft);
    if (text == null) return;
    const parsed = parseDates(text);
    if ('error' in parsed) { setError(parsed.error); return; }
    void run(() => api.send({ empId: t.empId, track: t.track, useEndDate: t.useEndDate, stage: 'SECOND', deliveryMethod: method, useDates: parsed.dates }));
  };
  const recordPaper = (n: PromotionNotice) => {
    const d = window.prompt('서면 통지를 받은 날(YYYY-MM-DD)');
    if (!d) return;
    const parsed = parseDates(d);
    if ('error' in parsed || parsed.dates.length !== 1) { setError('수령일을 하나만 YYYY-MM-DD로 적어 주세요'); return; }
    void run(() => api.receive(n.noticeId, parsed.dates[0]));
  };

  const status = (n: PromotionNotice | null, label: string) => {
    if (!n) return null;
    return (
      <p className="sm">
        {label} {n.sentAt.slice(0, 10)} {METHOD_LABEL[n.deliveryMethod]}
        {n.receivedAt ? ` · 수신 ${n.receivedAt.slice(0, 10)}` : ' · 수신 전'}
        {n.planSubmittedAt ? ' · 사용 시기 제출' : ''}
        {n.useDates.length > 0 && ` · 사용 시기 ${n.useDates.join(', ')}`}
        {canWrite && n.receivedAt == null && n.deliveryMethod === 'PAPER' && (
          <> <button className="btn btn--ghost" type="button" disabled={busy} onClick={() => recordPaper(n)}>수령일 기록</button></>
        )}
      </p>
    );
  };

  return (
    <Card i={2}>
      <CardHead title="촉진 대상 · 미통지자" sub="통지 가능 기간 안에만 1차 촉구를 보낼 수 있어요. 사원 회신 기한이 지나도록 제출이 없으면 2차 지정 통보를 보내요"
        right={<Segmented options={VIEWS} value={view} onChange={setView} small />} />
      {canWrite && (
        <label className="field">
          <span className="field__label">통지 방법</span>
          <select className="input" value={method} onChange={(e) => setMethod(e.target.value as DeliveryMethod)} aria-label="통지 방법">
            <option value="ELECTRONIC">{METHOD_LABEL.ELECTRONIC}</option>
            <option value="PAPER">{METHOD_LABEL.PAPER}</option>
          </select>
        </label>
      )}
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {rows && rows.length === 0 && <p className="muted code-empty">{view === VIEWS[0] ? '기한이 지난 미통지자가 없어요' : '촉진 대상이 없어요'}</p>}
      {rows && rows.length > 0 && (
        <div className="table-wrap">
        <table className="code-table table--cards" aria-label="촉진 대상 목록">
          <thead><tr><th>사번</th><th>이름</th><th>구분</th><th>사용기간 끝</th><th>미사용</th><th className="hide-sm">기한</th><th>통지</th><th /></tr></thead>
          <tbody>
            {rows.map((t) => (
              <tr key={`${t.empId}-${t.track}-${t.useEndDate}`}>
                <td data-label="사번">{t.empNo}</td><td className="table__main">{t.name}</td><td data-label="구분">{TRACK_LABEL[t.track]}</td>
                <td data-label="사용기간 끝">{t.useEndDate}</td><td data-label="미사용">{t.unusedDays}일</td>
                <td className="hide-sm" data-label="기한">{deadlineText(t)}</td>
                <td data-label="통지">
                  {t.overdue && <Badge tone="red">{OVERDUE_LABEL[t.overdue]}</Badge>}
                  {status(t.firstNotice, '1차')}
                  {status(t.secondNotice, '2차')}
                </td>
                <td className="code-table__actions btn-row">
                  {(t.firstNotice?.planSubmittedAt || t.secondNotice)
                    && !(t.firstNotice?.useDates.length || t.secondNotice?.useDates.length) && (
                    <button className="btn btn--ghost" type="button" disabled={busy} onClick={() => void showDates(t)}>날짜 보기</button>
                  )}
                  {canWrite && !t.firstNotice && (
                    <button className="btn btn--primary" type="button" disabled={busy} onClick={() => sendFirst(t)}>1차 촉구</button>
                  )}
                  {canWrite && t.secondRequired && !t.secondNotice && (
                    <button className="btn btn--primary" type="button" disabled={busy} onClick={() => void sendSecond(t)}>2차 지정 통보</button>
                  )}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        </div>
      )}
    </Card>
  );
}
