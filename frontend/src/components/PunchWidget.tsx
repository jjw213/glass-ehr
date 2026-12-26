import { useCallback, useEffect, useRef, useState } from 'react';
import { LuClock, LuMapPin } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, cx } from './ui';
import {
  deemedElapsed, elapsedMinutes, formatElapsed, getPunchLocation, isRetry, punchApi as defaultApi, seoulTime,
  type LocationConsent, type LocationResult, type Punch, type PunchApi, type PunchRetry, type PunchToday, type PunchType,
} from '../api/punches';
import { ApiError } from '../api/types';
import { usePhoneScreen } from '../hooks/useMediaQuery';
import { leavePromotionApi, type RefusalApi } from '../api/leavePromotion';
import { LeavePromoRefusalNotice } from './LeavePromoRefusalNotice';

/**
 * 대시보드 출퇴근 위젯 (#28). 오늘 출근 시각과 근무 경과 시간을 보여 주고 출근·퇴근 버튼으로 기록한다.
 * 기록 시각은 서버 시각이다. 경과 시간은 조회 때 받은 serverNow 로 단말 시계 차이를 보정해 센다.
 * 중복 출근·출근 없는 퇴근도 서버가 저장하고 안내 문구(checkMessage)를 돌려주므로 그대로 보여 준다.
 * 웹 출퇴근 버튼은 #285 부터 숨긴다(showButtons 기본 false, 기록 API 는 유지).
 *
 * 휴대폰 GPS 출퇴근(#73): 오늘 적용 정책이 타각 + 휴대폰 GPS 사용(today.mobileGps.enabled)인 사원에게만, 휴대폰 화면에서만
 * 출퇴근 버튼을 보인다(PC 에서는 안내만). 위치정보 수집에 동의했을 때만 {@link getPunchLocation}으로 위치를 한 번 재고,
 * 동의 전·철회 후에는 위치를 요청하지 않고 위치 없이 기록한다(서버가 NO_CONSENT 로 남김). 반경 판정은 서버가 한다.
 * 정확도가 기준보다 나쁘면 서버가 재측정을 안내하고(202), 다시 재면 결과와 상관없이 기록한다.
 */
export function PunchWidget({ api = defaultApi, now = Date.now, i = 0, onPunched, showButtons = false, phone, locate = getPunchLocation, refusalApi }: {
  api?: PunchApi; now?: () => number; i?: number; onPunched?: () => void; showButtons?: boolean;
  /** 연차 지정일 노무수령 거부 통지(#291). 없으면 기본 API 를 쓸 때만 서버 통지를 읽는다(테스트용 api 는 읽지 않음). */
  refusalApi?: Pick<RefusalApi, 'refusalMine' | 'ackRefusal'>;
  /** 휴대폰 화면 여부(테스트용). 없으면 화면 폭·입력 방식으로 판단한다. */
  phone?: boolean;
  /** 위치 측정(테스트용). 앱이 나오면 앱 구현으로 바꾼다. */
  locate?: () => Promise<LocationResult>;
}) {
  const [today, setToday] = useState<PunchToday | null>(null);
  const [offset, setOffset] = useState(0);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [retryType, setRetryType] = useState<PunchType | null>(null);
  const [consent, setConsent] = useState<LocationConsent | null>(null);
  // 동의서를 불러올 때의 문안 버전(today 의 mobileGps.consentVersion). 관리자가 지도를 켜고 끄면 버전이 바뀌므로 다시 불러온다.
  const [consentFor, setConsentFor] = useState<string | null>(null);
  const [consentFailed, setConsentFailed] = useState(false);
  const saving = useRef(false);
  const loading = useRef(false);
  const request = useRef(0);
  const alive = useRef(true);
  const detectedPhone = usePhoneScreen();
  const isPhone = phone ?? detectedPhone;
  const [refusalReloadKey, setRefusalReloadKey] = useState(0);
  const defaultRefusal = leavePromotionApi.refusalMine && leavePromotionApi.ackRefusal
    ? leavePromotionApi as Pick<RefusalApi, 'refusalMine' | 'ackRefusal'> : undefined;
  const refusals = refusalApi ?? (api === defaultApi ? defaultRefusal : undefined);

  const load = useCallback(async () => {
    const version = ++request.current;
    loading.current = true;
    try {
      const t = await api.today();
      if (!alive.current || version !== request.current) return;
      setOffset(Date.parse(t.serverNow) - now());
      setToday(t);
      setError(null);
    } catch (e) {
      if (alive.current && version === request.current) setError(e instanceof Error ? e.message : '출퇴근 기록을 불러오지 못했어요');
    } finally {
      if (version === request.current) loading.current = false;
    }
  }, [api, now]);

  useEffect(() => {
    alive.current = true;
    void load();
    // 날짜 변경·다른 탭 기록도 반영하도록 서버의 오늘 기록을 다시 읽는다.
    const id = setInterval(() => {
      if (!saving.current && !loading.current) void load();
      // 타각 없이 받은 관리자 수동 통지도 반영한다.
      setRefusalReloadKey((key) => key + 1);
    }, 30_000);
    return () => { alive.current = false; clearInterval(id); };
  }, [load]);

  const gps = today?.mobileGps;
  const gpsMode = !!gps?.enabled && !!api.punchMobile;
  const gpsButtons = gpsMode && isPhone;
  const showPunch = gpsMode ? gpsButtons : showButtons;

  // 휴대폰 GPS 사원이 동의하지 않았으면 동의서 문안을 불러온다(위치는 요청하지 않는다).
  // 문안 버전이 바뀌었으면 옛 문안은 보이지도, 동의 버튼을 켜지도 않는다(새 문안을 보여 준 뒤에만 동의 — #448).
  const requiredVersion = gps?.consentVersion ?? null;
  const currentConsent = consent && consentFor === requiredVersion ? consent : null;
  useEffect(() => {
    if (!gpsButtons || gps?.consented || currentConsent || consentFailed || !api.consent) return;
    let live = true;
    api.consent().then((c) => {
      if (!live) return;
      if (c.text?.trim()) { setConsent(c); setConsentFor(requiredVersion); }
      else setConsentFailed(true);
    }).catch(() => { if (live) setConsentFailed(true); });
    return () => { live = false; };
  }, [gpsButtons, gps?.consented, requiredVersion, currentConsent, consentFailed, api]);

  const run = async (record: () => Promise<Punch | PunchRetry>, type: PunchType) => {
    if (saving.current) return;
    saving.current = true;
    setBusy(true);
    setNotice(null);
    try {
      const p = await record();
      if (!alive.current) return;
      if (isRetry(p)) {
        setRetryType(type);
        setNotice(p.message);
        return;
      }
      setRetryType(null);
      setNotice(p.geoMessage ?? p.checkMessage ?? `${type === 'IN' ? '출근' : '퇴근'} ${seoulTime(p.punchedAt)} 기록했어요`);
      if (type === 'IN') setRefusalReloadKey((c) => c + 1);
      await load();
      if (alive.current) onPunched?.();
    } catch (e) {
      if (alive.current) setError(e instanceof Error ? e.message : '기록하지 못했어요');
    } finally {
      saving.current = false;
      if (alive.current) setBusy(false);
    }
  };

  const punch = (type: PunchType) => run(() => api.punch(type), type);

  const punchGps = (type: PunchType, retried: boolean) => run(async () => {
    // 동의한 사원만 위치를 잰다. 동의 전·철회 후에는 브라우저 위치 권한도 묻지 않는다.
    const r: LocationResult = gps?.consented ? await locate() : { location: null, error: 'NO_CONSENT' };
    return api.punchMobile!({ type, location: r.location, locationError: r.error, retried });
  }, type);

  const changeConsent = async (agree: boolean) => {
    if (!api.setConsent || saving.current || (agree && !currentConsent?.text.trim())) return;
    saving.current = true;
    setBusy(true);
    try {
      // 화면에 보여 준 문안 버전을 함께 보낸다. 그사이 문안이 바뀌었으면 서버가 저장하지 않고 409 로 돌려준다(#448).
      const c = await api.setConsent(agree, currentConsent?.version);
      if (!alive.current) return;
      setConsent(c);
      setConsentFor(c.version);
      setToday((prev) => prev?.mobileGps
        ? { ...prev, mobileGps: { ...prev.mobileGps, consented: c.agreed } }
        : prev);
      if (!c.agreed) setRetryType(null);
      setNotice(c.agreed ? '위치정보 수집에 동의했어요. 출퇴근 때만 위치를 한 번 확인해요' : '동의를 철회했어요. 이제 위치를 확인하지 않고 기록해요');
      await load();
    } catch (e) {
      if (!alive.current) return;
      // 문안이 바뀌었으면 옛 문안을 내리고 오늘 상태(문안 버전)를 다시 읽어 새 문안을 불러온다.
      // 다시 읽기가 오류 문구를 지우므로 안내는 그 뒤에 띄운다.
      if (e instanceof ApiError && e.status === 409) {
        setConsent(null);
        setConsentFor(null);
        await load();
        if (!alive.current) return;
      }
      setError(e instanceof Error ? e.message : '동의를 저장하지 못했어요');
    } finally {
      saving.current = false;
      if (alive.current) setBusy(false);
    }
  };

  const onPunch = (type: PunchType) => void (gpsMode ? punchGps(type, false) : punch(type));
  // 간주(#333): 출퇴근 기록 대신 근무일정 구간에서 휴게를 빼고 서버 시각(단말 시각 + 보정)까지 센다.
  const deemed = today?.deemed ?? null;
  const deemedNow = deemed ? deemedElapsed(deemed, now() + offset) : null;
  const elapsed = today && !deemed ? elapsedMinutes(today, now(), offset) : null;
  const elapsedText = deemedNow
    ? deemedNow.state === 'NOT_WORKDAY' ? '근무일 아님'
      : deemedNow.state === 'BEFORE' ? '시작 전'
        : `${formatElapsed(deemedNow.minutes)}${deemedNow.state === 'BREAK' ? ' · 휴게 중' : ''}`
    : elapsed === null ? '—' : formatElapsed(elapsed);
  let schedule = null;
  if (deemed?.workday && deemed.works.length) {
    const start = Math.min(...deemed.works.map(w => Date.parse(w.start)));
    const end = Math.max(...deemed.works.map(w => Date.parse(w.end)));
    schedule = `${seoulTime(start)}~${seoulTime(end)}`;
  }

  return (
    <Card i={i} className="punch-widget">
      <CardHead
        title="출퇴근"
        sub={today ? `${today.workDate} 기준 · 서버 시각으로 기록` : '서버 시각으로 기록'}
        right={today && (deemed ? <Badge tone="blue">간주근로</Badge>
          : today.working ? <Badge tone="green">근무 중</Badge> : today.firstInAt ? <Badge tone="blue">퇴근</Badge> : <Badge>출근 전</Badge>)}
      />
      {error && (
        <p className="muted sm" role="alert">
          {error} <button className="link" onClick={() => void load()}>다시 불러오기</button>
        </p>
      )}
      {today && (
        <dl className="punch-widget__stats">
          {deemed
            ? <div><dt className="muted sm">근무일정</dt><dd aria-label="오늘 근무일정">{schedule ?? '—'}</dd></div>
            : <div><dt className="muted sm">오늘 출근</dt><dd aria-label="오늘 출근 시각">{today.firstInAt ? seoulTime(today.firstInAt) : '—'}</dd></div>}
          <div>
            <dt className="muted sm"><LuClock /> 근무 경과</dt>
            <dd aria-label="근무 경과 시간">{elapsedText}</dd>
          </div>
          {today.lastOutAt && <div><dt className="muted sm">퇴근</dt><dd aria-label="퇴근 시각">{seoulTime(today.lastOutAt)}</dd></div>}
        </dl>
      )}
      {gpsMode && !isPhone && (
        <p className="muted sm" aria-label="휴대폰 출퇴근 안내"><LuMapPin /> 휴대폰 GPS 출퇴근 대상이에요. 휴대폰 브라우저에서 출퇴근을 기록해 주세요.</p>
      )}
      {gpsButtons && !gps?.consented && (
        <div className="punch-widget__consent" aria-label="위치정보 수집 동의">
          <p className="sm"><LuMapPin /> 위치정보 수집 동의 {currentConsent && <span className="muted">({currentConsent.version})</span>}</p>
          {consentFailed && (
            <p role="alert" className="muted sm">
              동의서를 불러오지 못했어요. <button className="link" onClick={() => setConsentFailed(false)}>동의서 다시 불러오기</button>
            </p>
          )}
          {currentConsent?.history[0]?.action === 'AGREE' && currentConsent.history[0].version !== currentConsent.version && (
            <p className="muted sm" role="status">동의서 문안이 바뀌어 다시 동의해야 위치가 기록돼요.</p>
          )}
          {currentConsent && <p className="muted sm" style={{ whiteSpace: 'pre-line' }}>{currentConsent.text}</p>}
          {currentConsent?.textChangedOn && <p className="muted sm">문안 변경일: {currentConsent.textChangedOn}</p>}
          <Actions primary={<button className="btn btn--primary" disabled={busy || !currentConsent?.text.trim()} onClick={() => void changeConsent(true)}>동의</button>} />
          <p className="muted sm">동의하지 않아도 출퇴근은 기록할 수 있어요(위치 없이 기록되고 관리자 확인 대상이 돼요).</p>
        </div>
      )}
      {notice && <p className="sm" role="status">{notice}</p>}
      {refusals && <LeavePromoRefusalNotice api={refusals} reloadKey={refusalReloadKey} />}
      {gpsButtons && retryType && (
        <Actions primary={<button className="btn btn--primary" disabled={busy} onClick={() => void punchGps(retryType, true)}>다시 측정해서 기록</button>} />
      )}
      {/* 퇴근 취소(#78): 원시 기록은 추가만 하고(#28 결정) 마지막 퇴근이 퇴근 시각이므로, 지우는 대신 다시 퇴근을 누른다. */}
      {showPunch && today?.lastOutAt && !today.working && (
        <p className="muted sm" aria-label="퇴근 취소 안내">퇴근을 잘못 눌렀다면 일을 마칠 때 퇴근을 다시 누르세요. 마지막 퇴근이 퇴근 시각이 돼요.</p>
      )}
      {showPunch && (
        <div className="punch-widget__actions">
          <button className={cx('btn', today?.working ? 'btn--ghost' : 'btn--primary')} disabled={busy || !today} onClick={() => onPunch('IN')}>출근</button>
          <button className={cx('btn', today?.working ? 'btn--primary' : 'btn--ghost')} disabled={busy || !today} onClick={() => onPunch('OUT')}>퇴근</button>
        </div>
      )}
      {gpsButtons && gps?.consented && (
        <p className="muted sm">출퇴근 버튼을 누를 때만 위치를 한 번 확인해요. <button className="link" disabled={busy} onClick={() => void changeConsent(false)}>위치정보 동의 철회</button></p>
      )}
      <p className="muted sm">
        {deemed
          ? '간주근로: 출퇴근 기록 대신 근무일정 시작부터 휴게시간을 빼고 세며, 일정이 끝나면 소정근로시간에서 멈춰요.'
          : '경과 시간은 첫 출근부터의 시간(휴게 미공제)이에요.'}
        {showPunch && ' 남긴 기록은 고칠 수 없고, 정정 기능은 따로 준비 중이에요.'}
      </p>
    </Card>
  );
}
