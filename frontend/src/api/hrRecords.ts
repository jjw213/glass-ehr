/**
 * 인사기록카드의 가족·학력·자격 API (#292). 백엔드: backend/ HrRecordController (Spring).
 * 응답 형식은 backend HrRecordDtos 와 같다. 날짜는 YYYY-MM-DD(입학·졸업 연월도 그 달 1일).
 * 조회는 인사담당자(남의 기록) 또는 본인, 등록·수정·삭제는 인사·관리자만 한다(서버 검사).
 * 관계·학교 구분·졸업 구분·자격 종류는 공통코드 그룹(FAMILY_RELATION, SCHOOL_TYPE, GRADUATION_TYPE, LICENSE_TYPE, V094).
 */
import { call } from './http';
import { ApiError } from './types';

/** 가족 등록·수정 요청(백엔드 FamilyRequest 와 같다). */
export interface FamilyInput {
  relationCode: string; name: string; birthDate: string | null; live: boolean; support: boolean; note: string | null;
}
/** 가족 한 건(백엔드 FamilyView 와 같다). relationName 은 코드 그룹에서 찾아 붙인 이름이다. */
export interface FamilyView {
  familyId: number; empId: number; relationCode: string; relationName: string | null;
  name: string; birthDate: string | null; live: boolean; support: boolean; note: string | null;
}

/** 학력 등록·수정 요청(백엔드 EducationRequest 와 같다). enterYm·gradYm 은 그 달 1일 날짜. */
export interface EducationInput {
  schoolTypeCode: string; schoolName: string; major: string | null;
  enterYm: string | null; gradYm: string | null; graduateTypeCode: string | null; note: string | null;
}
/** 학력 한 건(백엔드 EducationView 와 같다). */
export interface EducationView {
  educationId: number; empId: number; schoolTypeCode: string; schoolTypeName: string | null;
  schoolName: string; major: string | null; enterYm: string | null; gradYm: string | null;
  graduateTypeCode: string | null; graduateTypeName: string | null; note: string | null;
}

/** 자격 등록·수정 요청(백엔드 LicenseRequest 와 같다). */
export interface LicenseInput {
  licenseTypeCode: string; licenseName: string; issuer: string | null;
  acquiredDate: string | null; expiryDate: string | null; licenseNo: string | null;
}
/** 자격 한 건(백엔드 LicenseView 와 같다). */
export interface LicenseView {
  licenseId: number; empId: number; licenseTypeCode: string; licenseTypeName: string | null;
  licenseName: string; issuer: string | null; acquiredDate: string | null; expiryDate: string | null; licenseNo: string | null;
}

/** 만료 앞 자격(대시보드widget, 백엔드 ExpiringLicenseView 와 같다). daysLeft 는 오늘 기준 남은 일수(지난 만료면 음수). */
export interface ExpiringLicenseView {
  licenseId: number; empId: number; empNo: string; empName: string;
  licenseTypeCode: string; licenseTypeName: string | null; licenseName: string; expiryDate: string; daysLeft: number;
}

/** 변경 이력(백엔드 ChangeView 와 같다). recordKind: FAMILY·EDUCATION·LICENSE, changeKind: CREATE·UPDATE·DELETE. */
export interface RecordChangeView {
  logId: number; recordKind: 'FAMILY' | 'EDUCATION' | 'LICENSE'; changeKind: 'CREATE' | 'UPDATE' | 'DELETE';
  recordId: number | null; changedAt: string; changedBy: string; detail: string;
}

export const RECORD_KIND_LABEL: Record<RecordChangeView['recordKind'], string> = { FAMILY: '가족', EDUCATION: '학력', LICENSE: '자격' };
export const CHANGE_KIND_LABEL: Record<RecordChangeView['changeKind'], string> = { CREATE: '추가', UPDATE: '수정', DELETE: '삭제' };

export interface HrRecordApi {
  listFamily(empId: number): Promise<FamilyView[]>;
  createFamily(empId: number, input: FamilyInput): Promise<FamilyView>;
  updateFamily(familyId: number, input: FamilyInput): Promise<FamilyView>;
  removeFamily(familyId: number): Promise<void>;
  listEducation(empId: number): Promise<EducationView[]>;
  createEducation(empId: number, input: EducationInput): Promise<EducationView>;
  updateEducation(educationId: number, input: EducationInput): Promise<EducationView>;
  removeEducation(educationId: number): Promise<void>;
  listLicense(empId: number): Promise<LicenseView[]>;
  createLicense(empId: number, input: LicenseInput): Promise<LicenseView>;
  updateLicense(licenseId: number, input: LicenseInput): Promise<LicenseView>;
  removeLicense(licenseId: number): Promise<void>;
  /** 가족·학력·자격 추가·수정·삭제 이력(최신 먼저). */
  listChanges(empId: number): Promise<RecordChangeView[]>;
  /** {days}일 안에 만료(지난 만료 포함)되는 자격 목록(인사 전용, 0~365). */
  expiringLicenses(days: number): Promise<ExpiringLicenseView[]>;
}

/** 서버 API. */
export const httpHrRecordApi: HrRecordApi = {
  listFamily: (empId) => call('GET', `/employees/${empId}/family-records`),
  createFamily: (empId, input) => call('POST', `/employees/${empId}/family-records`, input),
  updateFamily: (id, input) => call('PUT', `/hr-records/family/${id}`, input),
  removeFamily: async (id) => { await call('DELETE', `/hr-records/family/${id}`); },
  listEducation: (empId) => call('GET', `/employees/${empId}/educations`),
  createEducation: (empId, input) => call('POST', `/employees/${empId}/educations`, input),
  updateEducation: (id, input) => call('PUT', `/hr-records/education/${id}`, input),
  removeEducation: async (id) => { await call('DELETE', `/hr-records/education/${id}`); },
  listLicense: (empId) => call('GET', `/employees/${empId}/licenses`),
  createLicense: (empId, input) => call('POST', `/employees/${empId}/licenses`, input),
  updateLicense: (id, input) => call('PUT', `/hr-records/license/${id}`, input),
  removeLicense: async (id) => { await call('DELETE', `/hr-records/license/${id}`); },
  listChanges: (empId) => call('GET', `/employees/${empId}/record-changes`),
  expiringLicenses: (days) => call('GET', `/licenses/expiring?days=${days}`),
};

/** 오늘 날짜(Asia/Seoul 기준 근사 — 데모용). 데모 데이터의 만료일·남은 일수를 오늘 기준으로 만든다. */
const seoulToday = (): string => new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul' }).format(new Date());
const shiftDays = (days: number): string => {
  const d = new Date(`${seoulToday()}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
};

/** 데모 사원 이름(EMP_SEED 의 명백한 가짜 성명을 그대로 쓴다). */
const demoName = (n: number) => `예시사원${String(n).padStart(2, '0')}`;

/**
 * 데모·테스트용 메모리 구현. 모두 명백한 가짜 값이다(이름 `예시 가족NN`). 권한 검사는 하지 않는다(서버가 한다).
 * 데모 사원 3명에게 가족·학력·자격 몇 건을 넣어 두고, 자격 1건은 30일 안에 만료되게 만들어 만료 앞 목록을 보여 준다.
 */
export function createMockHrRecordApi(): HrRecordApi {
  let family: FamilyView[] = [
    { familyId: 1, empId: 1, relationCode: 'SPOUSE', relationName: '배우자', name: '예시 가족01', birthDate: '1972-05-05', live: true, support: true, note: null },
    { familyId: 2, empId: 1, relationCode: 'CHILD', relationName: '자녀', name: '예시 가족02', birthDate: '2010-03-03', live: true, support: true, note: null },
    { familyId: 3, empId: 3, relationCode: 'MOTHER', relationName: '모', name: '예시 가족03', birthDate: '1960-01-01', live: false, support: false, note: '비고 예시' },
    { familyId: 4, empId: 8, relationCode: 'FATHER', relationName: '부', name: '예시 가족04', birthDate: '1965-07-07', live: false, support: true, note: null },
  ];
  let education: EducationView[] = [
    { educationId: 1, empId: 1, schoolTypeCode: 'UNIVERSITY', schoolTypeName: '대학교', schoolName: '예시대학교(가상)', major: '경영학', enterYm: '1989-03-01', gradYm: '1993-02-01', graduateTypeCode: 'GRADUATED', graduateTypeName: '졸업', note: null },
    { educationId: 2, empId: 3, schoolTypeCode: 'HIGH', schoolTypeName: '고등학교', schoolName: '예시고등학교(가상)', major: null, enterYm: '2001-03-01', gradYm: '2004-02-01', graduateTypeCode: 'GRADUATED', graduateTypeName: '졸업', note: null },
    { educationId: 3, empId: 8, schoolTypeCode: 'UNIVERSITY', schoolTypeName: '대학교', schoolName: '예시대학교(가상)', major: '컴퓨터공학', enterYm: '2017-03-01', gradYm: '2021-02-01', graduateTypeCode: 'GRADUATED', graduateTypeName: '졸업', note: null },
  ];
  let license: LicenseView[] = [
    { licenseId: 1, empId: 8, licenseTypeCode: 'NATIONAL_TECHNICAL', licenseTypeName: '국가기술자격', licenseName: '예시기사(가상)', issuer: '예시 발급기관(가상)', acquiredDate: '2021-08-01', expiryDate: shiftDays(20), licenseNo: 'EXAMPLE-0001' },
    { licenseId: 2, empId: 6, licenseTypeCode: 'LICENSE', licenseTypeName: '면허', licenseName: '예시운전면허(가상)', issuer: '예시 관할청(가상)', acquiredDate: '2019-01-01', expiryDate: null, licenseNo: null },
    { licenseId: 3, empId: 3, licenseTypeCode: 'LANGUAGE', licenseTypeName: '어학', licenseName: '예시어학자격(가상)', issuer: '예시 발급기관(가상)', acquiredDate: '2015-05-05', expiryDate: shiftDays(-5), licenseNo: null },
  ];
  let logId = 0;
  const log: (RecordChangeView & { empId: number })[] = [
    { empId: 1, logId: ++logId, recordKind: 'FAMILY', changeKind: 'CREATE', recordId: 1, changedAt: `${shiftDays(-30)}T09:00:00`, changedBy: 'demo-hr', detail: '가족 추가: 예시 가족01 (배우자)' },
    { empId: 8, logId: ++logId, recordKind: 'LICENSE', changeKind: 'UPDATE', recordId: 1, changedAt: `${shiftDays(-3)}T10:30:00`, changedBy: 'demo-hr', detail: '자격 수정: 만료일' },
  ];
  /** idKey(familyId·educationId·licenseId)로 한 건을 찾는다. 없으면 404. */
  const find = <K extends string, T extends Record<K, number>>(rows: T[], idKey: K, id: number): T => {
    const row = rows.find((x) => x[idKey] === id);
    if (!row) throw new ApiError(404, '기록이 없어요');
    return row;
  };
  const addLog = (empId: number, recordKind: RecordChangeView['recordKind'], changeKind: RecordChangeView['changeKind'], recordId: number | null, detail: string) => {
    log.push({ empId, logId: ++logId, recordKind, changeKind, recordId, changedAt: `${seoulToday()}T12:00:00`, changedBy: 'demo-hr', detail });
  };
  return {
    listFamily: async (empId) => structuredClone(family.filter((f) => f.empId === empId)),
    createFamily: async (empId, i) => {
      const v: FamilyView = { familyId: Math.max(0, ...family.map((f) => f.familyId)) + 1, empId, relationCode: i.relationCode, relationName: null, name: i.name, birthDate: i.birthDate, live: i.live, support: i.support, note: i.note };
      family.push(v);
      addLog(empId, 'FAMILY', 'CREATE', v.familyId, `가족 추가: ${v.name}`);
      return structuredClone(v);
    },
    updateFamily: async (id, i) => {
      const f = find(family, 'familyId', id);
      Object.assign(f, { relationCode: i.relationCode, name: i.name, birthDate: i.birthDate, live: i.live, support: i.support, note: i.note });
      addLog(f.empId, 'FAMILY', 'UPDATE', f.familyId, `가족 수정: ${f.name}`);
      return structuredClone(f);
    },
    removeFamily: async (id) => {
      const f = find(family, 'familyId', id);
      family = family.filter((x) => x !== f);
      addLog(f.empId, 'FAMILY', 'DELETE', id, `가족 삭제: ${f.name}`);
    },
    listEducation: async (empId) => structuredClone(education.filter((e) => e.empId === empId)),
    createEducation: async (empId, i) => {
      const v: EducationView = { educationId: Math.max(0, ...education.map((e) => e.educationId)) + 1, empId, schoolTypeCode: i.schoolTypeCode, schoolTypeName: null, schoolName: i.schoolName, major: i.major, enterYm: i.enterYm, gradYm: i.gradYm, graduateTypeCode: i.graduateTypeCode, graduateTypeName: null, note: i.note };
      education.push(v);
      addLog(empId, 'EDUCATION', 'CREATE', v.educationId, `학력 추가: ${v.schoolName}`);
      return structuredClone(v);
    },
    updateEducation: async (id, i) => {
      const e = find(education, 'educationId', id);
      Object.assign(e, { schoolTypeCode: i.schoolTypeCode, schoolName: i.schoolName, major: i.major, enterYm: i.enterYm, gradYm: i.gradYm, graduateTypeCode: i.graduateTypeCode, note: i.note });
      addLog(e.empId, 'EDUCATION', 'UPDATE', e.educationId, `학력 수정: ${e.schoolName}`);
      return structuredClone(e);
    },
    removeEducation: async (id) => {
      const e = find(education, 'educationId', id);
      education = education.filter((x) => x !== e);
      addLog(e.empId, 'EDUCATION', 'DELETE', id, `학력 삭제: ${e.schoolName}`);
    },
    listLicense: async (empId) => structuredClone(license.filter((l) => l.empId === empId)),
    createLicense: async (empId, i) => {
      const v: LicenseView = { licenseId: Math.max(0, ...license.map((l) => l.licenseId)) + 1, empId, licenseTypeCode: i.licenseTypeCode, licenseTypeName: null, licenseName: i.licenseName, issuer: i.issuer, acquiredDate: i.acquiredDate, expiryDate: i.expiryDate, licenseNo: i.licenseNo };
      license.push(v);
      addLog(empId, 'LICENSE', 'CREATE', v.licenseId, `자격 추가: ${v.licenseName}`);
      return structuredClone(v);
    },
    updateLicense: async (id, i) => {
      const l = find(license, 'licenseId', id);
      Object.assign(l, { licenseTypeCode: i.licenseTypeCode, licenseName: i.licenseName, issuer: i.issuer, acquiredDate: i.acquiredDate, expiryDate: i.expiryDate, licenseNo: i.licenseNo });
      addLog(l.empId, 'LICENSE', 'UPDATE', l.licenseId, `자격 수정: ${l.licenseName}`);
      return structuredClone(l);
    },
    removeLicense: async (id) => {
      const l = find(license, 'licenseId', id);
      license = license.filter((x) => x !== l);
      addLog(l.empId, 'LICENSE', 'DELETE', id, `자격 삭제: ${l.licenseName}`);
    },
    listChanges: async (empId) => log.flatMap(({ empId: owner, ...change }) =>
      owner === empId ? [change] : []).reverse(),
    expiringLicenses: async (days) => license
      .filter((l) => l.expiryDate !== null && l.expiryDate <= shiftDays(days))
      .map((l) => ({
        licenseId: l.licenseId, empId: l.empId, empNo: `S01-EXAMPLE-${String(l.empId).padStart(3, '0')}`, empName: demoName(l.empId),
        licenseTypeCode: l.licenseTypeCode, licenseTypeName: l.licenseTypeName, licenseName: l.licenseName, expiryDate: l.expiryDate as string,
        daysLeft: Math.round((new Date(`${l.expiryDate}T00:00:00Z`).getTime() - new Date(`${seoulToday()}T00:00:00Z`).getTime()) / 86400000),
      }))
      .sort((a, b) => a.daysLeft - b.daysLeft),
  };
}

export const hrRecordApi: HrRecordApi = import.meta.env.VITE_API === 'mock' ? createMockHrRecordApi() : httpHrRecordApi;