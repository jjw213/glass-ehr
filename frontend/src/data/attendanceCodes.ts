/**
 * 데모(VITE_API=mock)용 근태코드 시드(#143). 백엔드 V041__attendance_code.sql·V091(#162 표시 이름)·V116(#373 근태 구분 속성) 과 같게 유지한다
 * (src/api/attendanceCodes.test.ts 가 SQL 파일과 비교한다).
 * 법정 기준값(legal_rate)은 데모에 두지 않는다(값은 서버 기준값 테이블에서만 읽는다). 데모 화면은 '기준값 미등록'으로 보인다.
 */
import type { AttendanceCode, LegalValue, WorkRecognition } from '../api/attendanceCodes';
import type { CodeGroup } from '../api/codes';

export const ATTENDANCE_CODE_GROUPS: CodeGroup[] = [
  { groupCode: 'LEAVE_TYPE', name: '휴가 종류', description: '연차·법정휴가·회사 약정휴가·무급휴가. 근태관리 > 근태코드 관리에서 편집', sortOrder: 70, active: true, system: true, editPage: 'attendanceCodes' },
  { groupCode: 'ATTENDANCE_TYPE', name: '근태 구분', description: '출장·외근·재택·교육 등 근무 인정 구분(코드별 속성)과 결근·지각·조퇴·외출 예외 신청 구분. 근태관리 > 근태코드 관리에서 편집', sortOrder: 80, active: true, system: true, editPage: 'attendanceCodes' },
];

/** 기본 코드별 법정 기준값 항목(백엔드 AttendanceCodeService.LEGAL_ITEMS 와 같은 키·이름). 데모는 값 없음. */
const legal = (...items: [string, string][]): LegalValue[] =>
  items.map(([itemCode, label]) => ({ itemCode, label, value: null, unit: 'DAYS', effectiveFrom: null }));
const LEGAL: Record<string, LegalValue[]> = {
  ANNUAL: legal(['ANNUAL_LEAVE_BASE_DAYS', '기본 일수'], ['ANNUAL_LEAVE_MONTHLY_DAYS', '1년 미만 매월 발생'], ['ANNUAL_LEAVE_MAX_DAYS', '최대 일수']),
  MATERNITY: legal(['MATERNITY_LEAVE_DAYS', '휴가 일수'], ['MATERNITY_LEAVE_MULTIPLE_DAYS', '휴가 일수(다태아)'],
    ['MATERNITY_LEAVE_PAID_DAYS', '유급 일수'], ['MATERNITY_LEAVE_MULTIPLE_PAID_DAYS', '유급 일수(다태아)']),
  SPOUSE_MATERNITY: legal(['SPOUSE_MATERNITY_LEAVE_DAYS', '휴가 일수'], ['SPOUSE_MATERNITY_LEAVE_PAID_DAYS', '유급 일수']),
  MENSTRUAL: legal(['MENSTRUAL_LEAVE_DAYS_PER_MONTH', '월 일수']),
  FAMILY_CARE: legal(['FAMILY_CARE_LEAVE_DAYS_PER_YEAR', '연간 일수'], ['FAMILY_CARE_LEAVE_PAID_DAYS', '유급 일수']),
  INFERTILITY_TREATMENT: legal(['INFERTILITY_TREATMENT_LEAVE_DAYS_PER_YEAR', '연간 일수'], ['INFERTILITY_TREATMENT_LEAVE_PAID_DAYS', '유급 일수']),
};

const SPOUSE_LAW = '남녀고용평등과 일ㆍ가정 양립 지원에 관한 법률 제18조의2';
const FAMILY_LAW = '남녀고용평등과 일ㆍ가정 양립 지원에 관한 법률 제22조의2 제2항';
const INFERTILITY_LAW = '남녀고용평등과 일ㆍ가정 양립 지원에 관한 법률 제18조의3';

const leave = (
  code: string, name: string, description: string, sortOrder: number, system: boolean, processType: string,
  d: { halfDay?: boolean; hour?: boolean; active?: boolean; paid: boolean | null; proof: boolean; gender?: 'F' | 'M'; basis?: string },
): AttendanceCode => ({
  groupCode: 'LEAVE_TYPE', code, name, description, sortOrder, active: d.active ?? true, system, processType, inUse: false, usageCount: 0,
  work: null, sameNameActiveElsewhere: false,
  leave: {
    unitDay: true, unitHalfDay: d.halfDay ?? false, unitHour: d.hour ?? false, paid: d.paid, proofRequired: d.proof,
    annualLimitDays: null, genderLimit: d.gender ?? null, legalBasis: d.basis ?? null, legalValues: system ? LEGAL[code] ?? [] : [],
    // V091(#162): 법정휴가(임신·출산·건강·가족 돌봄)와 병가는 팀원에게 '휴가'로 보인다. 사유는 결재선 밖에 숨김.
    unitQuarterDay: false, displayName: processType === 'STATUTORY' || code === 'SICK' ? '휴가' : null, hideReason: true,
    minConsecutiveDays: null, maxConsecutiveDays: null,
  },
});
/**
 * 근태 구분(처리방식 WORK, #373). 속성 [근무 인정 방식, 'Y/N' 7자리(종일·반일·시간·기록 면제·결재·증빙·장소), 표시 이름]
 * 은 V116 의 기본값과 같다.
 */
const att = (
  code: string, name: string, sortOrder: number, recognition: WorkRecognition, flags: string, displayName: string,
  opt: { active?: boolean; description?: string } = {},
): AttendanceCode => {
  const f = [...flags].map((x) => x === 'Y');
  return {
    groupCode: 'ATTENDANCE_TYPE', code, name, description: opt.description ?? null, sortOrder, active: opt.active ?? true, system: false,
    processType: 'WORK', inUse: false, usageCount: 0, leave: null, sameNameActiveElsewhere: false,
    work: {
      workRecognition: recognition, unitDay: f[0], unitHalfDay: f[1], unitHour: f[2], recordExempt: f[3],
      approvalRequired: f[4], proofRequired: f[5], placeRequired: f[6], displayName,
    },
  };
};
const EXAMPLE = '예시 코드(회사가 켜서 써요)';
const DUTY = '예시 코드. 근로시간 인정 여부는 근무 인정 방식으로 회사가 정해요';
const EITHER = '휴가 종류(공가)와 근태 구분 중 한쪽을 켜서 써요';
const off = (description: string) => ({ active: false, description });

export const ATTENDANCE_CODES: AttendanceCode[] = [
  leave('ANNUAL', '연차', '근로기준법 제60조 연차 유급휴가', 10, true, 'ANNUAL', { halfDay: true, paid: true, proof: false, basis: '근로기준법 제60조' }),
  leave('MATERNITY', '출산전후휴가', '근로기준법 제74조', 20, true, 'STATUTORY', { paid: null, proof: true, gender: 'F', basis: '근로기준법 제74조' }),
  leave('SPOUSE_MATERNITY', '배우자 출산휴가', SPOUSE_LAW, 30, true, 'STATUTORY', { paid: null, proof: true, basis: SPOUSE_LAW }),
  leave('MENSTRUAL', '생리휴가', '근로기준법 제73조', 40, true, 'STATUTORY', { paid: false, proof: false, gender: 'F', basis: '근로기준법 제73조(무급)' }),
  leave('FAMILY_CARE', '가족돌봄휴가', FAMILY_LAW, 50, true, 'STATUTORY', { paid: null, proof: false, basis: FAMILY_LAW }),
  leave('INFERTILITY_TREATMENT', '난임치료휴가', INFERTILITY_LAW, 60, true, 'STATUTORY', { paid: null, proof: true, basis: INFERTILITY_LAW }),
  leave('CONDOLENCE', '경조사', '회사 약정휴가 예시', 110, false, 'COMPANY', { paid: true, proof: true }),
  leave('SICK', '병가', '회사 약정휴가 예시(무급·증빙 필요)', 120, false, 'COMPANY', { paid: false, proof: true }),
  leave('FOUNDATION_DAY', '창립기념일', '회사 약정휴가 예시', 130, false, 'COMPANY', { paid: true, proof: false }),
  // V116(#373): 공가 예시(회사 약정휴가, 사용 안 함). 근태 구분 쪽 같은 코드와 한쪽만 켠다.
  leave('MILITARY_TRAINING', '훈련(예비군·민방위)', `공가 예시. ${EITHER}`, 140, false, 'COMPANY', { active: false, paid: true, proof: true }),
  leave('CIVIC_DUTY', '공민권 행사', `공가 예시. ${EITHER}`, 150, false, 'COMPANY', { active: false, halfDay: true, hour: true, paid: true, proof: false }),
  leave('HEALTH_CHECKUP', '건강검진', `공가 예시. ${EITHER}`, 160, false, 'COMPANY', { active: false, halfDay: true, hour: true, paid: true, proof: true }),
  att('BUSINESS_TRIP', '출장', 10, 'SCHEDULE', 'YYNYYNY', '출장'),
  att('OUTSIDE_WORK', '외근', 20, 'RECORD', 'NNYNYNY', '외근'),
  att('REMOTE', '재택근무', 30, 'RECORD', 'YNNNYNN', '재택'),
  att('EDUCATION', '교육', 40, 'SCHEDULE', 'YNYNYNN', '교육'),
  att('DISPATCH', '파견', 50, 'SCHEDULE', 'YNNYYNY', '파견', off(EXAMPLE)),
  att('FLEX_START', '시차출근', 60, 'RECORD', 'YNNNYNN', '시차', off(EXAMPLE)),
  att('DAY_DUTY', '당직', 70, 'NONE', 'NNYNYNN', '당직', off(DUTY)),
  att('NIGHT_DUTY', '숙직', 80, 'NONE', 'YNNNYNN', '숙직', off(DUTY)),
  att('MILITARY_TRAINING', '훈련(예비군·민방위)', 90, 'SCHEDULE', 'YYNYYYN', '훈련', off(EITHER)),
  att('CIVIC_DUTY', '공민권 행사', 91, 'SCHEDULE', 'YYYYYNN', '공민권', off(EITHER)),
  att('HEALTH_CHECKUP', '건강검진', 92, 'SCHEDULE', 'YYYYYYN', '검진', off(EITHER)),
];
