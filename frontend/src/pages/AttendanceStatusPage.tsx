import { useEffect, useState } from 'react';
import { LuChevronLeft, LuChevronRight, LuCopy, LuDownload, LuExternalLink } from 'react-icons/lu';
import { Badge, Card, CardHead, Modal, PageHead, Segmented, cx } from '../components/ui';
import { PunchLocationMap, kakaoMapUrl, naverMapUrl } from '../components/PunchLocationMap';
import { Actions } from '../components/ui/Actions';
import { DateField } from '../components/ui/DateFields';
import {
  CHECK_LABEL, DAY_KIND_LABEL, GEO_LABEL, SOURCE_LABEL, TODAY_LABEL, attendanceStatusApi, firstWeekday, hm, shiftMonth, timeOf, weekOf,
  type AttendanceStatusApi, type CalendarDay, type GeoStatus, type LeaveMark, type MyMonth, type PunchCheck, type PunchPage, type PunchQuery,
  type PunchLocation, type PunchRow, type PunchSourceFilter, type TeamMonth, type TeamToday, type TodayStatus,
} from '../api/attendanceStatus';
import { saveFile, type DownloadedFile } from '../api/employeeImport';
import { canSeeDashboard } from '../api/types';
import { seoulToday } from '../lib/orgTree';
import { useData, useStore } from '../state/store';

const TABS = ['내 근태', '팀 현황', '타각 기록'] as const;
type Tab = (typeof TABS)[number];
/** 팀 조회 권한이 없는 사원은 팀 현황만 빼고, 타각 기록은 서버가 본인 범위로 보여 준다(#394). */
const SELF_TABS: readonly Tab[] = ['내 근태', '타각 기록'];
const WEEKDAYS = ['일', '월', '화', '수', '목', '금', '토'];
const STATUS_TONE: Record<TodayStatus, 'green' | 'blue' | 'amber' | 'red' | 'neutral'> = { WORKING: 'green', DONE: 'blue', LEAVE: 'amber', NOT_IN: 'red', OFF: 'neutral' };
const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const leaveText = (l: LeaveMark) => `${l.typeName}${l.status === 'APPROVED' ? '' : ' (결재 중)'}`;

/**
 * 근태 현황(#40). 내 월간 캘린더와 타각 기록(#394, 팀 권한이 없으면 서버가 본인 것만)은 누구나, 팀 현황(오늘·월간 표·CSV)은 전체 조회 권한(인사)·부서장만 본다.
 * 서버가 권한·부서 범위를 다시 검사하고, CSV 내려받기는 서버가 대상 사원마다 개인정보 다운로드 로그를 남긴다.
 * 근무·연장 시간은 서버에 저장된 일별 집계(#32~#39)를 그대로 보여 준다(화면에서 다시 계산하지 않음).
 */
export function AttendanceStatusPage({ api = attendanceStatusApi, save = saveFile }: { api?: AttendanceStatusApi; save?: (f: DownloadedFile) => void }) {
  const { me } = useData();
  const team = canSeeDashboard(me.permissions);
  // 사원 정보가 없는 계정(시스템 관리자 등)은 본인 타각이 없으니, 팀 권한도 없으면 탭을 두지 않는다.
  const tabs: readonly Tab[] = team ? TABS : me.empId != null ? SELF_TABS : [];
  const [tab, setTab] = useState<Tab>('내 근태');
  return (
    <>
      <PageHead
        title="근태 현황"
        sub={team ? '내 월간 근태와 부서원의 오늘·월간 근태를 확인하세요' : '월간 출퇴근·휴가·연장근로와 타각 기록을 확인하세요'}
        right={tabs.length > 1 ? <Segmented options={tabs} value={tab} onChange={setTab} small /> : undefined}
      />
      {team && tab === '팀 현황' ? <TeamStatus api={api} save={save} />
        : tabs.includes('타각 기록') && tab === '타각 기록'
          ? <PunchLog api={api} save={save} canViewLocation={canViewPunchLocation(me.permissions)} selfEmpId={me.empId} />
        : <MyCalendar api={api} empId={me.empId} />}
    </>
  );
}

function MonthNav({ month, onChange }: { month: string; onChange: (m: string) => void }) {
  return (
    <div className="month-nav">
      <button type="button" className="glass iconbtn" aria-label="이전 달" onClick={() => onChange(shiftMonth(month, -1))}><LuChevronLeft /></button>
      <strong aria-live="polite">{month}</strong>
      <button type="button" className="glass iconbtn" aria-label="다음 달" onClick={() => onChange(shiftMonth(month, 1))}><LuChevronRight /></button>
    </div>
  );
}

// ---------------------------------------------------------------- 개인 캘린더

function MyCalendar({ api, empId }: { api: AttendanceStatusApi; empId: number | null }) {
  const [month, setMonth] = useState(() => seoulToday().slice(0, 7));
  const [data, setData] = useState<MyMonth | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [selected, setSelected] = useState<string | null>(null);

  useEffect(() => {
    let alive = true;
    setData(null); setError(null); setSelected(null);
    api.mine(month).then((d) => { if (alive) setData(d); }, (e: unknown) => { if (alive) setError(errText(e, '근태를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, month]);

  const day = data?.days.find((d) => d.date === selected) ?? null;
  return (
    <div className="grid grid--att-status">
      <Card i={1} className="att-cal-card">
        <CardHead title="월간 근태" sub={data ? `${data.empName} · 날짜를 누르면 상세를 볼 수 있어요` : undefined} right={<MonthNav month={month} onChange={setMonth} />} />
        {error ? <p className="badge badge--red" role="alert">{error}</p>
          : !data ? <p className="muted">불러오는 중…</p>
          : (
            <>
              <div className="att-cal" role="grid" aria-label={`${month} 근태 캘린더`}>
                {WEEKDAYS.map((w) => <div key={w} className="att-cal__wd" role="columnheader">{w}</div>)}
                {Array.from({ length: firstWeekday(month) }, (_, i) => <div key={`b${i}`} className="att-cal__blank" aria-hidden />)}
                {data.days.map((d) => (
                  <button
                    key={d.date} type="button" role="gridcell" aria-selected={d.date === selected}
                    aria-label={`${d.date} ${dayLabel(d)}`}
                    className={cx('att-cal__day', d.dayKind !== 'WORKDAY' && d.dayKind && 'off', d.date === selected && 'on', d.issues && 'warn', d.provisional && 'provisional')}
                    onClick={() => setSelected(d.date)}
                  >
                    <span className="att-cal__n">{Number(d.date.slice(8))}</span>
                    {d.workedMinutes != null && d.workedMinutes > 0 && <span className="att-cal__h">{hm(d.workedMinutes)}</span>}
                    {d.overtimeMinutes != null && d.overtimeMinutes > 0 && <span className="att-cal__ot">+{hm(d.overtimeMinutes)}</span>}
                    {d.leaves.map((l, i) => <span key={i} className={cx('att-cal__leave', l.status !== 'APPROVED' && 'pending')}>{l.typeName}</span>)}
                  </button>
                ))}
              </div>
              <dl className="att-totals">
                {([['근무', data.totals.workedMinutes], ['연장', data.totals.overtimeMinutes], ['야간', data.totals.nightMinutes], ['휴일', data.totals.holidayMinutes]] as const).map(([k, v]) => (
                  <div key={k} className={cx(data.totals.provisional && 'provisional')}><dt>{k}</dt><dd>{hm(v)}</dd></div>
                ))}
                <div><dt>휴가</dt><dd>{data.totals.leaveDays}일</dd></div>
              </dl>
              {data.totals.provisional && <p className="muted sm att-note" role="note">{PROVISIONAL_NOTE} 합계에도 포함돼 있어요.</p>}
            </>
          )}
      </Card>
      <Card i={2} className="att-day-card">
        {day ? <DayDetail d={day} api={api} empId={empId} /> : <CardHead title="일별 상세" sub="캘린더에서 날짜를 누르세요" />}
      </Card>
    </div>
  );
}

/** 칸 읽어 주기(스크린 리더): 근무시간·연장·휴가 */
function dayLabel(d: CalendarDay) {
  const p: string[] = [];
  if (d.provisional) p.push('미확정(계산 전)');
  if (d.workedMinutes) p.push(`근무 ${hm(d.workedMinutes)}`);
  if (d.overtimeMinutes) p.push(`연장 ${hm(d.overtimeMinutes)}`);
  d.leaves.forEach((l) => p.push(leaveText(l)));
  return p.join(', ');
}

function DayDetail({ d, api, empId }: { d: CalendarDay; api: AttendanceStatusApi; empId: number | null }) {
  const row = (k: string, v: string) => <div><dt>{k}</dt><dd>{v || '—'}</dd></div>;
  const [punches, setPunches] = useState<PunchRow[] | null>(null);
  const [punchError, setPunchError] = useState<string | null>(null);
  useEffect(() => {
    let alive = true;
    setPunches(null); setPunchError(null);
    // 사원 정보가 없는 계정(시스템 관리자 등)은 타각이 없다.
    if (empId == null) { setPunches([]); return () => { alive = false; }; }
    // 본인 것만(empId): 법인 전체 조회 권한자도 내 달력에서는 내 타각만 본다.
    api.punches({ from: d.date, to: d.date, empId }, 0)
      .then((p) => { if (alive) setPunches(p.rows); }, (e: unknown) => { if (alive) setPunchError(errText(e, '타각 기록을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, d.date, empId]);
  return (
    <>
      <CardHead title={`${d.date} 상세`} sub={d.dayKind ? DAY_KIND_LABEL[d.dayKind] ?? d.dayKind : undefined} />
      <dl className="att-detail" aria-label="일별 상세">
        {row('출근', timeOf(d.firstIn))}
        {row('퇴근', timeOf(d.lastOut))}
        {row('근무시간', hm(d.workedMinutes))}
        {row('연장근로', hm(d.overtimeMinutes))}
        {row('야간근로', hm(d.nightMinutes))}
        {row('휴일근로', hm(d.holidayMinutes))}
        {row('휴가', d.leaves.map(leaveText).join(', '))}
      </dl>
      {d.provisional
        ? <p className="muted sm att-note" role="note">{PROVISIONAL_NOTE}</p>
        : !d.calculated && (d.firstIn || d.lastOut) && <p className="muted sm">아직 일별 집계 전이에요. 집계가 끝나면 근무시간이 표시돼요</p>}
      {d.issues && <p className="badge badge--amber" role="note">확인 필요: {d.issues}</p>}
      <h3 className="att-punch-day__title">그날 타각</h3>
      {punchError ? <p className="badge badge--red" role="alert">{punchError}</p>
        : !punches ? <p className="muted sm">불러오는 중…</p>
        : punches.length === 0 ? <p className="muted sm">타각 기록이 없어요</p>
        : (
          <ul className="att-punch-day" aria-label="그날 타각">
            {punches.map((p) => (
              <li key={p.punchId}>
                <strong className="num">{p.punchedAt.slice(11, 16)}</strong> {p.type === 'IN' ? '출근' : '퇴근'}
                <span className="muted sm"> · {SOURCE_LABEL[p.source] ?? p.source}</span>
                <PunchMarks p={p} />
              </li>
            ))}
          </ul>
        )}
    </>
  );
}

const GEO_TONE: Record<GeoStatus, 'green' | 'red' | 'amber' | 'neutral'> = {
  INSIDE: 'green', OUTSIDE: 'red', UNCERTAIN: 'amber', NO_CONSENT: 'neutral', UNAVAILABLE: 'neutral', NO_SITE: 'neutral',
};

/** GPS 판정·거리·정확도·조작 의심·점검·정정 표시. 좌표 원문은 없다. */
function PunchMarks({ p }: { p: PunchRow }) {
  return (
    <span className="att-punch-marks">
      {p.geoStatus && <Badge tone={GEO_TONE[p.geoStatus]}>{GEO_LABEL[p.geoStatus]}</Badge>}
      {p.distanceM != null && <span className="muted sm">거리 {p.distanceM}m</span>}
      {p.accuracyM != null && <span className="muted sm">정확도 {p.accuracyM}m</span>}
      {p.mocked && <Badge tone="red">위치 조작 의심</Badge>}
      {p.check && <Badge tone="amber">{CHECK_LABEL[p.check] ?? p.check}</Badge>}
      {p.corrected && <Badge tone="blue">정정 반영</Badge>}
    </span>
  );
}

// ---------------------------------------------------------------- 타각 기록(#394)

const QUICK = ['전체', '반경 밖·정확도 미달만'] as const;
const SOURCE_OPTIONS: Array<[PunchSourceFilter | '', string]> = [['', '출처 전체'], ['WEB', '웹'], ['MOBILE', '휴대폰'], ['IMPORT', '외부 가져오기']];
const CHECK_OPTIONS: Array<[PunchCheck | '', string]> = [['', '점검 전체'], ['ANY', '점검 있는 것'], ['DUPLICATE_IN', '중복 출근'], ['OUT_WITHOUT_IN', '출근 없는 퇴근']];

/**
 * 타각 원본 목록. 첫 화면은 이번 주(월~일)·내가 볼 수 있는 범위(서버가 법인 전체·맡은 부서·본인으로 가린다).
 * 다른 사람 기록 조회·내려받기는 서버가 사원마다 개인정보 조회 기록을 남긴다.
 */
function PunchLog({ api, save, canViewLocation, selfEmpId }: {
  api: AttendanceStatusApi; save: (f: DownloadedFile) => void; canViewLocation: boolean; selfEmpId: number | null;
}) {
  const { toast } = useStore();
  const [locationOf, setLocationOf] = useState<PunchRow | null>(null);
  const [range, setRange] = useState(() => weekOf(seoulToday()));
  const [deptId, setDeptId] = useState<number | null>(null);
  const [source, setSource] = useState<PunchSourceFilter | ''>('');
  const [check, setCheck] = useState<PunchCheck | ''>('');
  const [quick, setQuick] = useState<(typeof QUICK)[number]>('전체');
  const [page, setPage] = useState(0);
  const [data, setData] = useState<PunchPage | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const query: PunchQuery = {
    from: range.from, to: range.to, deptId, source: source || null, check: check || null,
    geo: quick === '전체' ? undefined : ['OUTSIDE', 'UNCERTAIN'],
  };
  const key = JSON.stringify(query);

  useEffect(() => {
    let alive = true;
    setData(null); setError(null);
    api.punches(JSON.parse(key) as PunchQuery, page)
      .then((p) => { if (alive) setData(p); }, (e: unknown) => { if (alive) setError(errText(e, '타각 기록을 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, key, page]);

  const change = <T,>(set: (v: T) => void) => (v: T) => { set(v); setPage(0); };
  const download = async () => {
    setBusy(true);
    try {
      save(await api.exportPunches(query));
      toast('내려받았어요. 내려받기 기록이 남아요');
    } catch (e) {
      toast(errText(e, '내려받지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  const pages = data ? Math.max(1, Math.ceil(data.total / data.pageSize)) : 1;

  return (
    <Card i={1}>
      <CardHead title="타각 기록" sub="출퇴근 원본과 휴대폰 GPS 판정이에요. 기간은 최대 1개월까지 볼 수 있어요" />
      <div className="form form--filters" role="group" aria-label="타각 기록 조회 조건">
        <label className="field">
          <span className="field__label">시작 날짜</span>
          <DateField aria-label="시작 날짜" value={range.from} onChange={(v) => change(setRange)({ ...range, from: v })} />
        </label>
        <label className="field">
          <span className="field__label">끝 날짜</span>
          <DateField aria-label="끝 날짜" value={range.to} onChange={(v) => change(setRange)({ ...range, to: v })} />
        </label>
        {data && data.depts.length > 0 && (
          <label className="field">
            <span className="field__label">부서</span>
            <select className="input" aria-label="부서" value={deptId ?? ''} onChange={(e) => change(setDeptId)(e.target.value ? Number(e.target.value) : null)}>
              <option value="">{data.scope === 'ALL' ? '법인 전체' : '맡은 부서 전체'}</option>
              {data.depts.map((d) => <option key={d.deptId} value={d.deptId}>{d.name}</option>)}
            </select>
          </label>
        )}
        <label className="field">
          <span className="field__label">출처</span>
          <select className="input" aria-label="출처" value={source} onChange={(e) => change(setSource)(e.target.value as PunchSourceFilter | '')}>
            {SOURCE_OPTIONS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
          </select>
        </label>
        <label className="field">
          <span className="field__label">점검</span>
          <select className="input" aria-label="점검" value={check} onChange={(e) => change(setCheck)(e.target.value as PunchCheck | '')}>
            {CHECK_OPTIONS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
          </select>
        </label>
      </div>
      <div className="att-punch-bar">
        <Segmented options={QUICK} value={quick} onChange={change(setQuick)} small label="GPS 빠른 필터" />
        <Actions>
          <button type="button" className="btn btn--ghost" disabled={busy || !data} onClick={download}><LuDownload /> 엑셀(CSV) 내려받기</button>
        </Actions>
      </div>
      {error ? <p className="badge badge--red" role="alert">{error}</p>
        : !data ? <p className="muted">불러오는 중…</p>
        : data.rows.length === 0 ? <p className="muted">조건에 맞는 타각 기록이 없어요</p>
        : (
          <>
            <p className="muted sm">{data.total}건</p>
            <div className="table-wrap">
              <table className="code-table table--cards" aria-label="타각 기록">
                <thead><tr><th>사원 · 근무일</th><th>시각</th><th>구분</th><th>출처</th><th>GPS 판정</th><th>거리(m)</th><th>정확도(m)</th><th>표시</th><th><span className="sr-only">위치</span></th></tr></thead>
                <tbody>
                  {data.rows.map((p) => (
                    <tr key={p.punchId}>
                      <td className="table__main">{p.empName} <span className="muted sm">{p.empNo} · {p.workDate}</span></td>
                      <td className="num" data-label="시각">{p.punchedAt.slice(11, 19)}</td>
                      <td data-label="구분">{p.type === 'IN' ? '출근' : '퇴근'}</td>
                      <td data-label="출처">{SOURCE_LABEL[p.source] ?? p.source}</td>
                      <td data-label="GPS 판정">{p.geoStatus ? <Badge tone={GEO_TONE[p.geoStatus]}>{GEO_LABEL[p.geoStatus]}</Badge> : '—'}</td>
                      <td className="num" data-label="거리(m)">{p.distanceM ?? '—'}</td>
                      <td className="num" data-label="정확도(m)">{p.accuracyM ?? '—'}</td>
                      <td data-label="표시">
                        {p.mocked && <Badge tone="red">위치 조작 의심</Badge>}
                        {p.check && <> <Badge tone="amber">{CHECK_LABEL[p.check] ?? p.check}</Badge></>}
                        {p.corrected && <> <Badge tone="blue">정정 반영</Badge></>}
                      </td>
                      <td className="table__actions">
                        {p.accuracyM != null && (canViewLocation || (selfEmpId != null && p.empId === selfEmpId)) && (
                          <button type="button" className="btn btn--ghost btn--sm" onClick={() => setLocationOf(p)}>위치 보기</button>
                        )}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {pages > 1 && (
              <Actions label="쪽 넘기기">
                <span className="muted sm">{page + 1} / {pages}쪽</span>
                <button type="button" className="btn btn--ghost" disabled={page === 0} onClick={() => setPage(page - 1)}>이전</button>
                <button type="button" className="btn btn--ghost" disabled={page + 1 >= pages} onClick={() => setPage(page + 1)}>다음</button>
              </Actions>
            )}
          </>
        )}
      {locationOf && (
        <PunchLocationDialog api={api} punch={locationOf} self={selfEmpId != null && locationOf.empId === selfEmpId}
          onClose={() => setLocationOf(null)} />
      )}
    </Card>
  );
}

/** 타각 좌표 열람 권한(#395). 기본 역할에는 없고 역할·권한 화면에서 준다. 버튼 표시용이며 실제 차단은 서버가 한다(403). */
export const canViewPunchLocation = (permissions: readonly string[]) => permissions.includes('PUNCH_LOCATION_VIEW');

/** 이슈 #395: 열람 사유 2~200자(서버도 같은 기준으로 다시 검사). */
const REASON_MIN = 2;
const REASON_MAX = 200;

/**
 * 타각 한 건의 좌표 원문(#395). 다른 사람 타각은 사유를 받은 뒤에만 열고, 열 때마다 서버가 개인정보 조회 기록을 남긴다.
 * 본인 타각은 사유 없이 바로 연다(기록 없음). 기본은 좌표가 외부 서비스로 나가지 않게 지도·외부 링크 없이 복사 버튼만 둔다.
 * 회사 설정 '타각 위치 지도 표시'를 켠 법인(서버 응답 mapEnabled, #448)만 좌표를 연 뒤 OpenStreetMap 지도와
 * 카카오맵·네이버 지도 열기 버튼을 보인다.
 */
function PunchLocationDialog({ api, punch, self, onClose }: { api: AttendanceStatusApi; punch: PunchRow; self: boolean; onClose: () => void }) {
  const { toast } = useStore();
  const [reason, setReason] = useState('');
  const [loc, setLoc] = useState<PunchLocation | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const trimmed = reason.trim();
  const reasonOk = trimmed.length >= REASON_MIN && trimmed.length <= REASON_MAX;

  const open = async (why: string | null) => {
    setBusy(true); setError(null);
    try {
      setLoc(await api.punchLocation(punch.punchId, why));
    } catch (e) {
      setError(errText(e, '위치를 불러오지 못했어요'));
    } finally {
      setBusy(false);
    }
  };
  useEffect(() => {
    if (self) void open(null);
    // 본인 타각은 열자마자 한 번만 불러온다
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const coords = loc?.latitude != null && loc.longitude != null ? `${loc.latitude.toFixed(6)}, ${loc.longitude.toFixed(6)}` : null;
  // #448: 좌표가 있을 때(AVAILABLE)만. 지워졌거나(PURGED) 없으면(NONE) 지도·외부 버튼 없음
  const showMap = loc?.status === 'AVAILABLE' && loc.mapEnabled && coords != null;
  const copy = async () => {
    if (!coords) return;
    try {
      await navigator.clipboard.writeText(coords);
      toast('좌표를 복사했어요');
    } catch {
      toast('복사하지 못했어요');
    }
  };

  return (
    <Modal open onClose={onClose} title="타각 위치">
      <p className="muted sm">{punch.empName} · {punch.workDate} {punch.punchedAt.slice(11, 19)} {punch.type === 'IN' ? '출근' : '퇴근'}</p>
      {error && <p className="badge badge--red" role="alert">{error}</p>}
      {!loc && !self && (
        <form className="form" onSubmit={(e) => { e.preventDefault(); if (reasonOk && !busy) void open(trimmed); }}>
          <label className="field">
            <span className="field__label">열람 사유 (필수, {REASON_MIN}~{REASON_MAX}자)</span>
            <textarea className="input" aria-label="열람 사유" rows={3} maxLength={REASON_MAX} value={reason}
              placeholder="예: 반경 밖 판정 이의 신청 확인" onChange={(e) => setReason(e.target.value)} />
          </label>
          <p className="muted sm">좌표 원문은 개인위치정보예요. 열 때마다 누가·언제·어느 타각을·왜 봤는지 개인정보 조회 기록에 남아요.</p>
          <Actions>
            <button type="button" className="btn btn--ghost" onClick={onClose}>닫기</button>
            <button type="submit" className="btn btn--primary" disabled={!reasonOk || busy}>위치 열기</button>
          </Actions>
        </form>
      )}
      {!loc && self && !error && <p className="muted">불러오는 중…</p>}
      {loc && (
        <>
          {loc.status === 'PURGED' ? <p className="badge badge--amber" role="status">보관 기간이 지나 지워졌어요</p>
            : loc.status === 'NONE' ? <p className="muted" role="status">이 타각에는 저장된 좌표가 없어요</p>
            : (
              <dl className="att-punch-location" aria-label="타각 좌표">
                <dt>위도</dt><dd className="num">{loc.latitude?.toFixed(6)}</dd>
                <dt>경도</dt><dd className="num">{loc.longitude?.toFixed(6)}</dd>
                <dt>정확도</dt><dd className="num">{loc.accuracyM == null ? '—' : `${loc.accuracyM}m`}</dd>
                <dt>측정 시각</dt><dd className="num">{loc.measuredAt ? loc.measuredAt.replace('T', ' ').slice(0, 19) : '—'}</dd>
                <dt>사업장 기준점까지</dt><dd className="num">{loc.distanceM == null ? '—' : `${loc.distanceM}m`}</dd>
              </dl>
            )}
          {showMap && loc.latitude != null && loc.longitude != null && (
            <>
              <PunchLocationMap latitude={loc.latitude} longitude={loc.longitude} accuracyM={loc.accuracyM} site={loc.site} />
              <p className="muted sm">카카오맵·네이버 지도 버튼은 누를 때만 그 서비스로 좌표가 전달돼요.</p>
            </>
          )}
          <Actions>
            <button type="button" className="btn btn--ghost" onClick={onClose}>닫기</button>
            {showMap && loc.latitude != null && loc.longitude != null && (
              <>
                <a className="btn btn--ghost" href={kakaoMapUrl(loc.latitude, loc.longitude)} target="_blank" rel="noopener noreferrer"><LuExternalLink /> 카카오맵에서 열기</a>
                <a className="btn btn--ghost" href={naverMapUrl(loc.latitude, loc.longitude)} target="_blank" rel="noopener noreferrer"><LuExternalLink /> 네이버 지도에서 열기</a>
              </>
            )}
            {coords && <button type="button" className="btn btn--primary" onClick={copy}><LuCopy /> 좌표 복사</button>}
          </Actions>
        </>
      )}
    </Modal>
  );
}

/** 미확정 값(#333) 안내. */
const PROVISIONAL_NOTE = '흐린 값은 미확정(계산 전)이에요. 간주근로 날이라 근무일정대로 미리 계산했고, 근태 집계가 끝나면 확정돼요.';

// ---------------------------------------------------------------- 팀 현황

function TeamStatus({ api, save }: { api: AttendanceStatusApi; save: (f: DownloadedFile) => void }) {
  const { toast } = useStore();
  const [deptId, setDeptId] = useState<number | null>(null);
  const [month, setMonth] = useState(() => seoulToday().slice(0, 7));
  const [today, setToday] = useState<TeamToday | null>(null);
  const [table, setTable] = useState<TeamMonth | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    setError(null);
    api.teamToday(deptId).then((t) => { if (alive) setToday(t); }, (e: unknown) => { if (alive) setError(errText(e, '팀 근태를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, deptId]);

  useEffect(() => {
    let alive = true;
    setTable(null);
    api.teamMonth(deptId, month).then((t) => { if (alive) setTable(t); }, (e: unknown) => { if (alive) setError(errText(e, '팀 근태를 불러오지 못했어요')); });
    return () => { alive = false; };
  }, [api, deptId, month]);

  const download = async () => {
    setBusy(true);
    try {
      save(await api.exportTeamMonth(deptId, month));
      toast('내려받았어요. 내려받기 기록이 남아요');
    } catch (e) {
      toast(errText(e, '내려받지 못했어요'));
    } finally {
      setBusy(false);
    }
  };

  if (error) return <Card i={1}><p className="badge badge--red" role="alert">{error}</p></Card>;
  const depts = today?.depts ?? table?.depts ?? [];
  const shownDept = deptId ?? today?.deptId ?? null;

  return (
    <div className="grid grid--att-team">
      <Card i={1}>
        <CardHead
          title={`오늘 근태${today?.deptName ? ` · ${today.deptName}` : ''}`}
          sub={today?.date}
          right={depts.length > 1 ? (
            <select className="input" aria-label="부서" value={shownDept ?? ''} onChange={(e) => setDeptId(Number(e.target.value))}>
              {depts.map((d) => <option key={d.deptId} value={d.deptId}>{d.name}</option>)}
            </select>
          ) : undefined}
        />
        {!today ? <p className="muted">불러오는 중…</p> : (
          <>
            <ul className="att-today" aria-label="오늘 상태 요약">
              {(Object.keys(TODAY_LABEL) as TodayStatus[]).map((s) => (
                <li key={s}><span className="muted sm">{TODAY_LABEL[s]}</span><strong>{today.counts[s] ?? 0}</strong></li>
              ))}
            </ul>
            <div className="table-wrap">
              <table className="code-table table--cards">
                <thead><tr><th>사번</th><th>성명</th><th>상태</th><th>출근</th><th>퇴근</th></tr></thead>
                <tbody>
                  {today.employees.map((e) => (
                    <tr key={e.empId}>
                      <td className="hide-sm"><code>{e.empNo}</code></td>
                      <td className="table__main">{e.name}</td>
                      <td>
                        <Badge tone={STATUS_TONE[e.status]}>{e.status === 'LEAVE' && e.leaveName ? e.leaveName : TODAY_LABEL[e.status]}</Badge>
                        {e.typeName && <> <Badge tone="neutral">{e.typeName}</Badge></>}
                      </td>
                      <td className="num" data-label="출근">{timeOf(e.firstIn) || '—'}</td>
                      <td className="num" data-label="퇴근">{timeOf(e.lastOut) || '—'}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </>
        )}
      </Card>

      <Card i={2}>
        <CardHead
          title="월간 근태표"
          sub="칸: 근무시간(연장) · 휴가·근태 구분 · ! 퇴근 기록 없음"
          right={(
            <div className="toolbar">
              <MonthNav month={month} onChange={setMonth} />
              <button type="button" className="btn btn--ghost" disabled={busy || !table} onClick={download}><LuDownload /> 엑셀(CSV) 내려받기</button>
            </div>
          )}
        />
        {!table ? <p className="muted">불러오는 중…</p> : table.employees.length === 0 ? <p className="muted">부서원이 없어요</p> : (
          <div className="table-wrap att-month-wrap">
            <table className="code-table att-month" aria-label={`${table.month} 월간 근태표`}>
              <thead>
                <tr>
                  <th className="att-month__name">성명</th>
                  {table.employees[0].days.map((d) => <th key={d.date} className={cx(d.dayKind !== 'WORKDAY' && d.dayKind && 'off')}>{Number(d.date.slice(8))}</th>)}
                  <th>근무</th><th>연장</th><th>휴가</th>
                </tr>
              </thead>
              <tbody>
                {table.employees.map((e) => (
                  <tr key={e.empId}>
                    <th scope="row" className="att-month__name">{e.name}</th>
                    {e.days.map((d) => (
                      <td key={d.date} className={cx('num', d.dayKind !== 'WORKDAY' && d.dayKind && 'off', d.provisional && 'provisional')} title={`${e.name} ${d.date}${d.provisional ? ' 미확정(계산 전)' : ''}`}>
                        {d.workedMinutes ? <>{hm(d.workedMinutes)}{d.overtimeMinutes ? <span className="att-cal__ot"> ({hm(d.overtimeMinutes)})</span> : null}</> : null}
                        {d.leaveName ? <span className={cx('att-cal__leave', d.leavePending && 'pending')}>{d.leaveName}</span> : null}
                        {d.typeName ? <span className="att-cal__leave">{d.typeName}</span> : null}
                        {d.missingOut && <span className="att-month__warn" aria-label="퇴근 기록 없음">!</span>}
                      </td>
                    ))}
                    <td className={cx('num', e.totals.provisional && 'provisional')} title={e.totals.provisional ? '미확정 값 포함' : undefined}>{hm(e.totals.workedMinutes)}</td>
                    <td className={cx('num', e.totals.provisional && 'provisional')} title={e.totals.provisional ? '미확정 값 포함' : undefined}>{hm(e.totals.overtimeMinutes)}</td>
                    <td className="num">{e.totals.leaveDays}일</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {table?.employees.some((e) => e.totals.provisional) && <p className="muted sm att-note" role="note">{PROVISIONAL_NOTE} 합계에도 포함돼 있어요.</p>}
      </Card>
    </div>
  );
}
