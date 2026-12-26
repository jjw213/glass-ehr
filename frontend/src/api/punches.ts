/**
 * 출퇴근 기록 API (#28). 백엔드: backend/ PunchController (Spring). 응답 형식은 backend PunchDtos 와 같다.
 *
 * - 기록 시각은 서버 시각이다. 화면은 단말 시각을 참고로만 보내고(clientTime), 경과 시간은 서버가 준
 *   serverNow 와 단말 시계의 차이를 보정해서 센다.
 * - 원시 기록은 추가만 한다(수정·삭제 API 없음). 중복 출근·출근 없는 퇴근도 저장되고 check 로 표시된다.
 * - 근무 경과 시간은 첫 출근부터의 단순 경과(휴게 미공제)이며 근로시간 산정값이 아니다.
 */
import { call } from './http';

export type PunchType = 'IN' | 'OUT';
export type PunchCheck = 'DUPLICATE_IN' | 'OUT_WITHOUT_IN';

export interface Punch {
  punchId: number;
  type: PunchType;
  /** 서버 기록 시각(ISO, +09:00) */
  punchedAt: string;
  workDate: string;
  check: PunchCheck | null;
  checkMessage: string | null;
}

/** 휴대폰 GPS 출퇴근(#73) 판정. 웹 기록은 null. INSIDE 밖은 관리자 확인 대상. */
export type GeoStatus = 'INSIDE' | 'OUTSIDE' | 'UNCERTAIN' | 'NO_CONSENT' | 'UNAVAILABLE' | 'NO_SITE';
/** 기록 경로. IOS·ANDROID 는 나중의 앱용 칸(지금은 보내지 않는다). */
export type PunchSource = 'WEB' | 'MOBILE_WEB' | 'IOS' | 'ANDROID' | 'IMPORT';

export interface Punch {
  punchId: number;
  type: PunchType;
  /** 서버 기록 시각(ISO, +09:00) */
  punchedAt: string;
  workDate: string;
  check: PunchCheck | null;
  checkMessage: string | null;
  source?: PunchSource;
  geoStatus?: GeoStatus | null;
  distanceM?: number | null;
  accuracyM?: number | null;
  geoMessage?: string | null;
}

/** 오늘 적용 정책의 휴대폰 GPS 상태. enabled 인 사원만 휴대폰 화면에서 출퇴근 버튼을 본다. */
export interface MobileGpsStatus {
  enabled: boolean;
  consented: boolean;
  consentVersion: string;
  accuracyLimitM: number | null;
  outsideAllowed: boolean;
}

export interface PunchToday {
  serverNow: string;
  workDate: string;
  firstInAt: string | null;
  lastOutAt: string | null;
  working: boolean;
  elapsedMinutes: number | null;
  punches: Punch[];
  mobileGps?: MobileGpsStatus;
  /** 오늘 적용 실적 방식이 간주(#285)일 때만 온다(#333). 없거나 null 이면 출퇴근 기록으로 센다. */
  deemed?: DeemedToday | null;
}

export interface DeemedSpan { start: string; end: string }

/**
 * 오늘 간주 근무 구간(서버가 근태 집계와 같은 규칙으로 정함, 저장 안 함). 승인 근로를 포함해 근무 구간이 없으면 workday=false.
 * works = 근무일정 구간(반차·근태 예외 반영, 승인된 연장·휴일근로 포함), breaks = 휴게 구간.
 */
export interface DeemedToday { workday: boolean; works: DeemedSpan[]; breaks: DeemedSpan[]; contractMinutes: number }

/** 화면이 서버로 보내는 위치(위도·경도·정확도·측정 시각만). 반경 판정은 서버가 한다. */
export interface PunchLocation { latitude: number; longitude: number; accuracy: number; measuredAt: string }

/** 휴대폰 GPS 기록 요청. mocked 는 앱용 칸(웹은 false). */
export interface MobilePunchRequest {
  type: PunchType;
  location: PunchLocation | null;
  locationError: string | null;
  retried: boolean;
}

/** 정확도가 기준보다 나빠 기록하지 않고 재측정을 안내(HTTP 202). */
export interface PunchRetry { retry: true; accuracyM: number; limitM: number; message: string }

export interface LocationConsent {
  version: string;
  text: string;
  agreed: boolean;
  actedAt: string | null;
  history: { consentId: number; version: string; action: 'AGREE' | 'WITHDRAW'; actedAt: string }[];
  /**
   * 문안이 바뀐 날(#448). 회사 설정 '타각 위치 지도 표시'를 켠 법인은 서버가 문안 끝에 지도 제공자(OpenStreetMap) 전달
   * 문장을 붙이고 그 날짜를 준다(문안 버전 v2, v1 동의자는 다시 동의 — 사람 답변 2026-12-25). 끈 법인은 null.
   * 옛 서버 응답에는 없을 수 있다.
   */
  textChangedOn?: string | null;
}

export interface PunchApi {
  today(): Promise<PunchToday>;
  punch(type: PunchType): Promise<Punch>;
  /** 휴대폰 GPS 출퇴근(#73). 없으면 휴대폰 GPS 버튼을 쓸 수 없다. */
  punchMobile?(req: MobilePunchRequest): Promise<Punch | PunchRetry>;
  consent?(): Promise<LocationConsent>;
  /** version: 화면에 보여 준 동의 문안 버전(#448). 동의할 때 서버의 현재 버전과 다르면 409(저장하지 않음). */
  setConsent?(agree: boolean, version?: string): Promise<LocationConsent>;
}

export const isRetry = (r: Punch | PunchRetry): r is PunchRetry => 'retry' in r && r.retry === true;

export const httpPunchApi: PunchApi = {
  today: () => call('GET', '/attendance/punches/today'),
  punch: (type) => call('POST', '/attendance/punches', { type, clientTime: new Date().toISOString() }),
  punchMobile: (req) => call('POST', '/attendance/punches', {
    ...req, source: 'MOBILE_WEB', mocked: false, clientTime: new Date().toISOString(),
  }),
  consent: () => call('GET', '/attendance/location-consent'),
  setConsent: (agree, version) => call('POST', '/attendance/location-consent', { agree, version }),
};

/** 위치 결과: 받았으면 location, 못 받았으면 error(권한 거부·시간 초과 등). */
export type LocationResult = { location: PunchLocation; error: null } | { location: null; error: string };

/**
 * 출퇴근 순간의 위치를 한 번 잰다(#73). 위치를 받는 곳은 이 함수 하나뿐이다 — 나중에 앱이 나오면 앱 구현으로 바꾼다.
 * 동의 전·철회 후에는 부르지 않는다(호출하는 쪽 책임). 좌표는 콘솔·로그에 남기지 않는다.
 */
export function getPunchLocation(geo: Geolocation | undefined = typeof navigator === 'undefined' ? undefined : navigator.geolocation,
  timeoutMs = 15_000): Promise<LocationResult> {
  if (!geo) return Promise.resolve({ location: null, error: 'UNSUPPORTED' });
  return new Promise((resolve) => {
    geo.getCurrentPosition(
      (p) => resolve({ location: { latitude: p.coords.latitude, longitude: p.coords.longitude, accuracy: p.coords.accuracy,
        measuredAt: new Date(p.timestamp).toISOString() }, error: null }),
      (e) => resolve({ location: null, error: e.code === 1 ? 'PERMISSION_DENIED' : e.code === 3 ? 'TIMEOUT' : 'POSITION_UNAVAILABLE' }),
      { enableHighAccuracy: true, timeout: timeoutMs, maximumAge: 0 },
    );
  });
}

// ---- 표시 계산 ----

/**
 * 지금 시점의 근무 경과 분(버림). serverOffsetMs = 서버 시각 - 단말 시각(조회 때 잰 값).
 * 근무 중이면 첫 출근부터 (단말 시각 + 보정)까지, 퇴근했으면 마지막 퇴근까지. 출근 기록이 없으면 null.
 */
export function elapsedMinutes(t: Pick<PunchToday, 'firstInAt' | 'lastOutAt' | 'working'>, deviceNowMs: number, serverOffsetMs: number): number | null {
  if (!t.firstInAt) return null;
  const start = Date.parse(t.firstInAt);
  const end = t.working || !t.lastOutAt ? deviceNowMs + serverOffsetMs : Date.parse(t.lastOutAt);
  return Math.max(0, Math.floor((end - start) / 60000));
}

export type DeemedState = 'NOT_WORKDAY' | 'BEFORE' | 'WORKING' | 'BREAK' | 'DONE';

function mergeSpans(spans: DeemedSpan[]) {
  const sorted = spans.map(({ start, end }) => ({ s: Date.parse(start), e: Date.parse(end) }))
    .sort((a, b) => a.s - b.s);
  const merged: typeof sorted = [];
  for (const span of sorted) {
    const last = merged[merged.length - 1];
    if (last && span.s <= last.e) last.e = Math.max(last.e, span.e);
    else merged.push(span);
  }
  return merged;
}

/**
 * 간주 날(#333)의 지금 시점 근무 경과 분(버림). 근무 구간 시작부터 serverNowMs 까지에서 휴게 구간을 빼고 센다.
 * 근무 구간이 끝나면 더 늘지 않는다(근무일정 09:00~18:00·휴게 1시간이면 18:00 이후 8시간 고정).
 */
export function deemedElapsed(d: DeemedToday, serverNowMs: number): { state: DeemedState; minutes: number } {
  if (!d.workday || d.works.length === 0) return { state: 'NOT_WORKDAY', minutes: 0 };
  const works = mergeSpans(d.works);
  const breaks = mergeSpans(d.breaks);
  if (serverNowMs < works[0].s) return { state: 'BEFORE', minutes: 0 };
  let total = 0;
  for (const w of works) {
    const end = Math.min(w.e, serverNowMs);
    if (end <= w.s) continue;
    total += end - w.s;
    for (const b of breaks) {
      const bs = Math.max(b.s, w.s);
      const be = Math.min(b.e, end);
      if (be > bs) total -= be - bs;
    }
  }
  const minutes = Math.max(0, Math.floor(total / 60000));
  if (serverNowMs >= works[works.length - 1].e) return { state: 'DONE', minutes };
  const working = works.some((w) => serverNowMs >= w.s && serverNowMs < w.e)
    && !breaks.some((b) => serverNowMs >= b.s && serverNowMs < b.e);
  return { state: working ? 'WORKING' : 'BREAK', minutes };
}

/** 분 → "8시간 5분" */
export function formatElapsed(min: number): string {
  const h = Math.floor(min / 60);
  const m = min % 60;
  return h ? `${h}시간 ${m}분` : `${m}분`;
}

/** ISO 시각 또는 밀리초 타임스탬프 → 서울 기준 "09:00" */
export function seoulTime(iso: string | number): string {
  return new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(new Date(iso));
}

// ---- 데모용 가짜 백엔드 ----

const seoulDate = (ms: number) => new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Seoul' }).format(new Date(ms));
/** ms → "YYYY-MM-DDTHH:mm:ss+09:00" */
const seoulIso = (ms: number) => new Date(ms + 9 * 3600_000).toISOString().slice(0, 19) + '+09:00';

/** 브라우저 안의 가짜 백엔드(VITE_API=mock). 서버와 같은 판정 규칙(backend PunchRules)을 흉내 낸다. */
export function createMockPunchApi(now: () => number = Date.now, mobile: MobileGpsStatus | null = null): PunchApi {
  const rows: Punch[] = [];
  const gps: MobileGpsStatus = mobile ?? { enabled: false, consented: false, consentVersion: 'v1', accuracyLimitM: null, outsideAllowed: true };
  const consentRows: LocationConsent['history'] = [];
  const consentView = (): LocationConsent => ({ version: 'v1', text: MOCK_CONSENT_TEXT, agreed: gps.consented,
    actedAt: consentRows[0]?.actedAt ?? null, history: structuredClone(consentRows) });
  const todayRows = () => rows.filter((r) => r.workDate === seoulDate(now()));
  const MSG: Record<PunchCheck, string> = {
    DUPLICATE_IN: '오늘 이미 출근 기록이 있어요. 출근 시각은 첫 출근 기록으로 보고, 이 기록은 관리자 확인 대상이에요',
    OUT_WITHOUT_IN: '오늘 출근 기록이 없어 퇴근만 기록했어요. 관리자 확인 대상이며 출근 누락은 정정 신청으로 고쳐 주세요',
  };
  return {
    async today() {
      const n = now();
      const list = todayRows();
      const firstIn = list.find((r) => r.type === 'IN')?.punchedAt ?? null;
      const working = list.length > 0 && list[list.length - 1].type === 'IN';
      const outs = firstIn ? list.filter((r) => r.type === 'OUT' && r.punchedAt >= firstIn) : [];
      const lastOutAt = !working && outs.length ? outs[outs.length - 1].punchedAt : null;
      const base = { firstInAt: firstIn, lastOutAt, working };
      return { serverNow: seoulIso(n), workDate: seoulDate(n), ...base, elapsedMinutes: elapsedMinutes(base, n, 0),
        punches: structuredClone(list), mobileGps: { ...gps } };
    },
    async punch(type) {
      if (gps.enabled) throw new Error('휴대폰 GPS 출퇴근 정책이에요. 휴대폰 브라우저에서 기록해 주세요');
      return add(type, null, null, 'WEB');
    },
    async punchMobile(req) {
      if (!gps.enabled) throw new Error('휴대폰 GPS 출퇴근을 쓰지 않는 근태 정책이에요. 출퇴근 버튼으로 기록해 주세요');
      if (!gps.consented) return add(req.type, 'NO_CONSENT', null, 'MOBILE_WEB');
      if (!req.location) return add(req.type, 'UNAVAILABLE', null, 'MOBILE_WEB');
      const acc = Math.ceil(req.location.accuracy);
      const limit = gps.accuracyLimitM ?? 100;
      if (acc > limit) {
        if (!req.retried) return { retry: true, accuracyM: acc, limitM: limit, message: `위치 정확도가 낮아요(±${acc}m, 기준 ${limit}m). 하늘이 트인 곳에서 다시 측정해 주세요` };
        return add(req.type, 'UNCERTAIN', acc, 'MOBILE_WEB');
      }
      // 데모: 사업장 반경 판정은 서버가 한다. 가짜 백엔드는 반경 안으로 본다.
      return add(req.type, 'INSIDE', acc, 'MOBILE_WEB');
    },
    async consent() { return consentView(); },
    async setConsent(agree) {
      if (gps.consented !== agree) {
        gps.consented = agree;
        consentRows.unshift({ consentId: consentRows.length + 1, version: 'v1', action: agree ? 'AGREE' : 'WITHDRAW', actedAt: seoulIso(now()) });
      }
      return consentView();
    },
  };

  function add(type: PunchType, geoStatus: GeoStatus | null, accuracyM: number | null, source: PunchSource): Punch {
    const n = now();
    const hasIn = todayRows().some((r) => r.type === 'IN');
    const check: PunchCheck | null = type === 'IN' ? (hasIn ? 'DUPLICATE_IN' : null) : (hasIn ? null : 'OUT_WITHOUT_IN');
    const p: Punch = { punchId: rows.length + 1, type, punchedAt: seoulIso(n), workDate: seoulDate(n), check, checkMessage: check && MSG[check],
      source, geoStatus, distanceM: geoStatus === 'INSIDE' ? 0 : null, accuracyM, geoMessage: geoStatus && geoStatus !== 'INSIDE' ? GEO_MSG[geoStatus] : null };
    rows.push(p);
    return structuredClone(p);
  }
}

/** backend MobileGpsService.message 와 같은 안내. */
const GEO_MSG: Record<Exclude<GeoStatus, 'INSIDE'>, string> = {
  OUTSIDE: '사업장 반경 밖에서 기록했어요. 관리자 확인 대상이에요',
  UNCERTAIN: '위치 정확도가 낮아 반경을 판정하지 못했어요. 관리자 확인 대상이에요',
  NO_CONSENT: '위치정보 수집에 동의하지 않아 위치 없이 기록했어요. 관리자 확인 대상이에요',
  UNAVAILABLE: '위치를 받지 못해 위치 없이 기록했어요. 관리자 확인 대상이에요',
  NO_SITE: '사업장 좌표가 등록되지 않아 반경을 판정하지 못했어요. 관리자 확인 대상이에요',
};

/** 데모용 동의서 문안(실제 문안은 서버 MobileGpsService.CONSENT_TEXT). */
const MOCK_CONSENT_TEXT = '회사는 휴대폰 출퇴근 기록 때 위치정보(위도·경도·정확도·측정 시각)를 출퇴근 위치 확인 목적으로 수집합니다.'
  + ' 좌표 원문은 회사가 정한 기간(기본 30일) 뒤 파기합니다. 동의를 거부·철회할 수 있으며, 거부해도 출퇴근 기록은 할 수 있어요.';

export const punchApi: PunchApi = import.meta.env.VITE_API === 'mock' ? createMockPunchApi() : httpPunchApi;
