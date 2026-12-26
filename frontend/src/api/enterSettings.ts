/**
 * 법인별 회사 설정 API (#131). 백엔드: backend/ EnterSettingController. 법인은 세션의 현재 법인(요청에 넣지 않는다).
 * 값은 법정 수치가 아니라 회사 운영 설정이다. 법정 기준값(적용 규모 하한 등)은 legal_rate 에 있다.
 */
import { call } from './http';
import { ApiError } from './types';

export interface SettingEntry { effectiveFrom: string; value: number; updatedBy: string; updatedAt: string }
/**
 * value·effectiveFrom = 오늘 적용되는 값(effectiveFrom null = 기본값 사용). entries = 적용시작일별 값(앞으로 적용될 값 포함).
 * group = 화면 묶음('규모', '운영 설정' #172). max 는 서버 상한이 있는 키면 그 상한까지(예: 첨부파일 크기).
 * 상시근로자 수는 기본값이 없다(#171): defaultValue null, 오늘 적용되는 값도 없으면 value null(미등록).
 */
export interface EnterSetting {
  key: string; label: string; group: string; unit: string; min: number; max: number; defaultValue: number | null;
  value: number | null; effectiveFrom: string | null; entries: SettingEntry[];
}
/** oldValue null = 그 적용시작일에 새로 등록. */
export interface SettingChange {
  histId: number; key: string; label: string; effectiveFrom: string; oldValue: number | null; newValue: number;
  changedBy: string; changedAt: string;
}
export interface SettingUpdate { effectiveFrom: string; value: number }

/**
 * 1주 시작 요일 설정 변경 안내(#355). 백엔드 WeekStartImpactService.Impact. from~to 의 저장된 근무 집계를 다시 계산해야 하고,
 * lockedMonths(근태 마감된 달)는 건너뛴다. recalcNeeded=false 면 다시 계산할 집계가 없다.
 */
export interface WeekStartImpact {
  effectiveFrom: string; from: string; to: string; recalcNeeded: boolean;
  openMonths: string[]; lockedMonths: string[]; message: string;
}
/** 저장하면 주 경계가 바뀌는 설정. 저장 뒤 영향 기간을 안내한다. */
export const WEEK_START_KEYS = ['WEEK_START_DAY', 'WEEK_START_TRANSITION'];
/** 타각 위치 지도 표시(#448). 켜면 좌표가 외부 지도 제공자로 가므로 회사 설정 화면이 켜기 전에 확인을 받는다. */
export const PUNCH_MAP_KEY = 'ATTENDANCE_PUNCH_MAP';

export interface EnterSettingApi {
  list(): Promise<EnterSetting[]>;
  update(key: string, input: SettingUpdate): Promise<EnterSetting>;
  history(): Promise<SettingChange[]>;
  /** 없으면(근태 모듈 없음·테스트) 안내하지 않는다. */
  weekStartImpact?(effectiveFrom: string): Promise<WeekStartImpact>;
}

export const httpEnterSettingApi: EnterSettingApi = {
  list: () => call('GET', '/enter-settings'),
  update: (key, input) => call('PUT', `/enter-settings/${encodeURIComponent(key)}`, input),
  history: () => call('GET', '/enter-settings/history'),
  weekStartImpact: (effectiveFrom) =>
    call('GET', `/attendance/week-start/impact?effectiveFrom=${encodeURIComponent(effectiveFrom)}`),
};

const DATE = /^\d{4}-\d{2}-\d{2}$/;

/** 입력 검사. 백엔드 EnterSettingService.update 와 같은 규칙(서버도 다시 검사한다). */
export function validateSetting(s: Pick<EnterSetting, 'label' | 'unit' | 'min' | 'max'>, effectiveFrom: string, value: string): string | null {
  if (!DATE.test(effectiveFrom) || Number.isNaN(Date.parse(effectiveFrom))) return '적용 시작일을 넣어 주세요';
  const n = Number(value);
  if (value.trim() === '' || !Number.isInteger(n) || n < s.min || n > s.max) {
    return `${s.label}은(는) ${s.min}~${s.max}${s.unit} 사이 정수로 넣어 주세요`;
  }
  return null;
}

const SEED: Omit<EnterSetting, 'value' | 'effectiveFrom' | 'entries'>[] = [
  { key: 'WORKPLACE_REGULAR_HEADCOUNT', label: '상시근로자 수', group: '규모', unit: '명', min: 1, max: 1_000_000, defaultValue: null },
  { key: 'CONTRACT_EXPIRY_ALERT_DAYS', label: '근로계약 만료 알림', group: '운영 설정', unit: '일', min: 0, max: 3650, defaultValue: 30 },
  { key: 'CONTRACT_FIXED_TERM_LIMIT_ALERT_DAYS', label: '기간제 사용기간 상한 알림', group: '운영 설정', unit: '일', min: 0, max: 3650, defaultValue: 30 },
  { key: 'AGREEMENT_EXPIRY_ALERT_DAYS', label: '서면합의서 만료 예정 알림', group: '운영 설정', unit: '일', min: 0, max: 3650, defaultValue: 30 },
  { key: 'WEEKLY_HOURS_WARN_REMAIN_MINUTES', label: '주 52시간 근접 경고 기준', group: '운영 설정', unit: '분', min: 0, max: 10_080, defaultValue: 240 },
  { key: 'APPOINTMENT_CANCEL_REASON_REQUIRED', label: '취소 발령 사유 필수(1=필수, 0=선택)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'AGREEMENT_MAX_FILE_MB', label: '서면합의서 첨부파일 최대 크기', group: '운영 설정', unit: 'MB', min: 1, max: 10, defaultValue: 10 },
  { key: 'OVERTIME_COMP_DEFAULT_METHOD', label: '연장근로 기본 보상 방식(0=가산수당, 1=보상휴가)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'OVERTIME_COMP_EMP_CHOICE', label: '사원 신청 시 보상 방식 선택(1=허용, 0=불가)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'COMP_LEAVE_VALID_DAYS', label: '보상휴가 사용기한', group: '운영 설정', unit: '일', min: 1, max: 3650, defaultValue: 365 },
  // #255: 8 미만은 저장하지 않는다(서버 EnterSettingKey.PASSWORD_MIN_LENGTH)
  { key: 'PASSWORD_MIN_LENGTH', label: '비밀번호 최소 길이', group: '운영 설정', unit: '자', min: 8, max: 64, defaultValue: 8 },
  // #296: 근로계약서 전자 교부 미확인 재알림(3일 간격) 최대 횟수, 0 = 재알림 안 함
  { key: 'CONTRACT_EDELIVERY_REMIND_MAX', label: '근로계약서 미확인 재알림 최대 횟수', group: '운영 설정', unit: '회', min: 0, max: 30, defaultValue: 3 },
  // #372: 연장·휴일근로 신청 시점(사전만·사후 허용)과 사후 신청 조건
  { key: 'OVERTIME_REQUEST_TIMING', label: '신청 시점(0=사전만, 1=사후도 허용)', group: '연장·휴일근로 신청', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'OVERTIME_POST_DEADLINE_DAYS', label: '사후 신청 기한(근무일로부터)', group: '연장·휴일근로 신청', unit: '일', min: 0, max: 31, defaultValue: 7 },
  { key: 'OVERTIME_POST_NO_RECORD', label: '기록 없는 날 사후 신청(0=거부, 1=허용·경고)', group: '연장·휴일근로 신청', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'OVERTIME_POST_APPROVAL_LINE', label: '사후 신청 결재선(0=사전과 같음, 1=사후용 따로)', group: '연장·휴일근로 신청', unit: '', min: 0, max: 1, defaultValue: 0 },
  // #356: 외부 근태 가져오기에서 같은 날 직접 찍은 기록과 가져온 기록이 함께 있을 때
  { key: 'ATTENDANCE_IMPORT_PUNCH_CONFLICT', label: '가져온 출퇴근과 직접 찍은 기록이 겹칠 때(0=가져온 기록 사용, 1=직접 찍은 기록 우선, 2=오류)', group: '운영 설정', unit: '', min: 0, max: 2, defaultValue: 0 },
  { key: 'ATTENDANCE_IMPORT_OVERTIME_APPROVAL', label: '가져온 연장·휴일근로 승인(0=승인 열 Y면 승인된 신청으로 등록, 1=가져오지 않음, 2=가져온 날은 미승인 표시 안 함)', group: '운영 설정', unit: '', min: 0, max: 2, defaultValue: 0 },
  { key: 'ATTENDANCE_IMPORT_DEEMED', label: '가져온 간주 날(0=그 날만 간주 인정, 1=근무정책이 간주인 사원만 허용)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'ATTENDANCE_IMPORT_LEAVE_DEDUCT', label: '가져온 휴가의 잔여(0=잔여에서 차감, 1=차감 없이 기록만)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'ATTENDANCE_IMPORT_LEAVE_SHORTAGE', label: '가져온 휴가의 잔여가 모자랄 때(0=그 행 거부, 1=경고 후 확정 허용)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 0 },
  // #448: 타각 위치 지도(켜면 OpenStreetMap 지도·외부 지도 앱 버튼). 서버 EnterSettingKey.ATTENDANCE_PUNCH_MAP 과 같은 값.
  { key: PUNCH_MAP_KEY, label: '타각 위치 지도 표시(1=켬, 0=끔)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 0 },
  // #355: 1주 시작 요일(근로기준법 제2조 제1항 제7호는 시작 요일을 정하지 않음 — 취업규칙에 따른 회사 설정)
  { key: 'WEEK_START_DAY', label: '1주 시작 요일(1=월 … 7=일)', group: '운영 설정', unit: '', min: 1, max: 7, defaultValue: 1 },
  { key: 'WEEK_START_TRANSITION', label: '시작 요일 변경 주 처리(0=바꾼 날짜부터 새 주, 1=다음 새 주 시작일부터)', group: '운영 설정', unit: '', min: 0, max: 1, defaultValue: 0 },
  // #371: 문서 종류별 법인 로고·직인 표시(1=표시, 0=안 함)와 셀프 발급 직인 포함. 서버 EnterSettingKey 와 같은 값.
  { key: 'DOC_LOGO_EMPLOYMENT_CERT', label: '재직증명서 로고 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'DOC_SEAL_EMPLOYMENT_CERT', label: '재직증명서 직인 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'DOC_LOGO_CAREER_CERT', label: '경력증명서 로고 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'DOC_SEAL_CAREER_CERT', label: '경력증명서 직인 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'DOC_LOGO_USE_CERT', label: '사용증명서 로고 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'DOC_SEAL_USE_CERT', label: '사용증명서 직인 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'DOC_LOGO_HR_CARD', label: '인사기록카드 로고 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'DOC_SEAL_HR_CARD', label: '인사기록카드 직인 표시(1=표시, 0=안 함)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'DOC_SEAL_SELF_ISSUE', label: '셀프 발급에 직인 포함(1=포함, 0=담당자 발급에만)', group: '문서 로고·직인', unit: '', min: 0, max: 1, defaultValue: 1 },
  // #445: 입사·퇴직 때 로그인 계정 처리. 서버 EnterSettingKey.HR_ACCOUNT_* 와 같은 값.
  { key: 'HR_ACCOUNT_AUTO_CREATE', label: '입사 시 로그인 계정 자동 만들기(1=켬, 0=끔)', group: '인사', unit: '', min: 0, max: 1, defaultValue: 1 },
  { key: 'HR_ACCOUNT_LOGIN_ID_RULE', label: '자동 계정 아이디(0=사번, 1=회사 이메일 앞부분)', group: '인사', unit: '', min: 0, max: 1, defaultValue: 0 },
  { key: 'HR_ACCOUNT_RETIRE_ACTION', label: '퇴직 시 계정(0=퇴직일 다음 날 사용 중지, 1=직접 처리)', group: '인사', unit: '', min: 0, max: 1, defaultValue: 0 },
];

/** 데모 모드·테스트용 메모리 구현. today 기준으로 오늘 값을 고른다. */
export function createMockEnterSettingApi(today: () => string = () => new Date().toISOString().slice(0, 10)): EnterSettingApi {
  const entries = new Map<string, SettingEntry[]>();
  const changes: SettingChange[] = [];
  let seq = 0;
  const view = (s: (typeof SEED)[number]): EnterSetting => {
    const es = [...(entries.get(s.key) ?? [])].sort((a, b) => a.effectiveFrom.localeCompare(b.effectiveFrom));
    const cur = es.filter((e) => e.effectiveFrom <= today()).pop();
    return { ...s, value: cur?.value ?? s.defaultValue, effectiveFrom: cur?.effectiveFrom ?? null, entries: es };
  };
  return {
    list: async () => SEED.map(view),
    update: async (key, input) => {
      const s = SEED.find((x) => x.key === key);
      if (!s) throw new ApiError(404, `없는 설정이에요: ${key}`);
      const err = validateSetting(s, input.effectiveFrom, String(input.value));
      if (err) throw new ApiError(400, err);
      const es = entries.get(key) ?? [];
      const old = es.find((e) => e.effectiveFrom === input.effectiveFrom);
      const now = new Date().toISOString();
      if (!old || old.value !== input.value) {
        changes.unshift({ histId: ++seq, key, label: s.label, effectiveFrom: input.effectiveFrom, oldValue: old?.value ?? null,
          newValue: input.value, changedBy: 'demo', changedAt: now });
        if (old) Object.assign(old, { value: input.value, updatedBy: 'demo', updatedAt: now });
        else es.push({ effectiveFrom: input.effectiveFrom, value: input.value, updatedBy: 'demo', updatedAt: now });
        entries.set(key, es);
      }
      return view(s);
    },
    history: async () => [...changes],
    // 데모에는 저장된 집계·마감이 없으므로 기간만 안내한다.
    weekStartImpact: async (effectiveFrom) => ({
      effectiveFrom, from: effectiveFrom, to: today(), recalcNeeded: effectiveFrom <= today(), openMonths: [], lockedMonths: [],
      message: effectiveFrom <= today()
        ? `${effectiveFrom} ~ ${today()} 의 저장된 근무 집계를 다시 계산해야 해요.`
        : `적용 시작일이 아직 오지 않아 다시 계산할 집계가 없어요. ${effectiveFrom}부터 새 주 경계로 계산해요.`,
    }),
  };
}

export const enterSettingApi = import.meta.env.VITE_API === 'mock' ? createMockEnterSettingApi() : httpEnterSettingApi;
