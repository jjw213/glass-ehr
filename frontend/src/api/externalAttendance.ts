/**
 * 외부 근태 가져오기 1 (#356). 백엔드: ExternalAttendanceController.
 * - `/imports/external-attendance/{template,preview,confirm,batches,batches/{id}/undo}`: 일별 근태(사원 × 날짜) 파일 가져오기.
 *   공통 가져오기 부품(#206)을 그대로 쓰고, 되돌리면 그 묶음으로 가져온 출퇴근 기록만 지운다.
 * - `/attendance/external-import/emp-maps`: 외부 사번 → Glass HR 사원(법인별). 매핑이 없으면 서버가 같은 사번으로 찾는다.
 * - `/attendance/external-import/code-maps`: 외부 근무구분·휴가종류·근태구분 → Glass HR 코드(법인별).
 * 법인은 세션의 현재 법인(요청에 넣지 않는다). 조회 EMP_READ_ALL, 저장·삭제·가져오기 EMP_WRITE(서버가 다시 막는다).
 */
import { call } from './http';
import { download, upload, type ImportApi, type ImportBatch, type ImportConfirmed, type ImportPreview } from './employeeImport';

export interface ExtEmpMap { extEmpNo: string; empId: number; empNo: string; name: string; updatedBy: string; updatedAt: string }
/** kind: WORK_TYPE 근무구분 | LEAVE_TYPE 휴가종류 | ATTENDANCE_TYPE 근태구분 */
export type ExtCodeKind = 'WORK_TYPE' | 'LEAVE_TYPE' | 'ATTENDANCE_TYPE';
export interface ExtCodeMap { kind: ExtCodeKind; extValue: string; targetValue: string; updatedBy: string; updatedAt: string }

export const EXT_CODE_KIND_TEXT: Record<ExtCodeKind, string> = { WORK_TYPE: '근무구분', LEAVE_TYPE: '휴가종류', ATTENDANCE_TYPE: '근태구분' };
/** 근무구분 매핑 대상(서버 WORK_TYPE_TARGETS, V113 ck_att_import_code_map_work). 이 이슈에서는 출근·휴일근무 행만 저장한다. */
export const WORK_TYPE_TARGET_TEXT: Record<string, string> = {
  WORK: '출근', HOLIDAY_WORK: '휴일근무', LEAVE: '휴가', ABSENT: '결근', OFF: '휴무',
};

export interface ExternalAttendanceApi {
  importApi: ImportApi;
  empMaps(): Promise<ExtEmpMap[]>;
  saveEmpMap(extEmpNo: string, empNo: string): Promise<ExtEmpMap[]>;
  deleteEmpMap(extEmpNo: string): Promise<ExtEmpMap[]>;
  codeMaps(): Promise<ExtCodeMap[]>;
  saveCodeMap(kind: ExtCodeKind, extValue: string, targetValue: string): Promise<ExtCodeMap[]>;
  deleteCodeMap(kind: ExtCodeKind, extValue: string): Promise<ExtCodeMap[]>;
}

const IMPORT_BASE = '/imports/external-attendance';
const MAP_BASE = '/attendance/external-import';

export const httpExternalAttendanceApi: ExternalAttendanceApi = {
  importApi: {
    template: () => download(`${IMPORT_BASE}/template`, 'external-attendance-template.csv'),
    preview: (file) => upload<ImportPreview>(`${IMPORT_BASE}/preview`, file),
    confirm: (file) => upload<ImportConfirmed>(`${IMPORT_BASE}/confirm`, file),
    batches: () => call<ImportBatch[]>('GET', `${IMPORT_BASE}/batches`),
    undo: (batchId) => call<ImportBatch>('POST', `${IMPORT_BASE}/batches/${batchId}/undo`),
  },
  empMaps: () => call<ExtEmpMap[]>('GET', `${MAP_BASE}/emp-maps`),
  saveEmpMap: (extEmpNo, empNo) => call<ExtEmpMap[]>('PUT', `${MAP_BASE}/emp-maps`, { extEmpNo, empNo }),
  deleteEmpMap: (extEmpNo) => call<ExtEmpMap[]>('DELETE', `${MAP_BASE}/emp-maps?${new URLSearchParams({ extEmpNo })}`),
  codeMaps: () => call<ExtCodeMap[]>('GET', `${MAP_BASE}/code-maps`),
  saveCodeMap: (kind, extValue, targetValue) => call<ExtCodeMap[]>('PUT', `${MAP_BASE}/code-maps`, { kind, extValue, targetValue }),
  deleteCodeMap: (kind, extValue) => call<ExtCodeMap[]>('DELETE', `${MAP_BASE}/code-maps?${new URLSearchParams({ kind, extValue })}`),
};

/** 데모·테스트용. 사원 매핑은 사번 목록(empNo → 이름)에 있는 사번만 받는다. 가져오기는 파일을 검사하지 않는다. */
export function createMemoryExternalAttendanceApi(employees: Record<string, string> = {}): ExternalAttendanceApi {
  let emps: ExtEmpMap[] = [];
  let codes: ExtCodeMap[] = [];
  const now = () => new Date().toISOString().slice(0, 19);
  const ext = (v: string, label: string) => {
    const s = v.trim();
    if (!s) throw new Error(`${label}을(를) 써 주세요`);
    return s;
  };
  return {
    importApi: {
      template: async () => ({ blob: new Blob(['﻿외부사번*,날짜*,근무구분*,출근시각,퇴근시각\r\n'], { type: 'text/csv' }), filename: 'external-attendance-template.csv' }),
      preview: async () => ({ totalRows: 0, errorRows: 0, confirmable: false, fileErrors: ['데모에서는 파일을 검사하지 않아요'], shownColumns: [], rows: [] }),
      confirm: async () => ({ batchId: 0, created: 0, labels: [] }),
      batches: async () => [],
      undo: async () => { throw new Error('되돌릴 묶음이 없어요'); },
    },
    empMaps: async () => emps,
    saveEmpMap: async (extEmpNo, empNo) => {
      const key = ext(extEmpNo, '외부사번');
      const name = employees[empNo.trim()];
      if (!name) throw new Error(`없는 사번이에요: ${empNo.trim()}`);
      emps = [...emps.filter((m) => m.extEmpNo !== key), { extEmpNo: key, empId: 0, empNo: empNo.trim(), name, updatedBy: 'demo', updatedAt: now() }]
        .sort((a, b) => a.extEmpNo.localeCompare(b.extEmpNo));
      return emps;
    },
    deleteEmpMap: async (extEmpNo) => {
      if (!emps.some((m) => m.extEmpNo === extEmpNo)) throw new Error('매핑이 없어요');
      emps = emps.filter((m) => m.extEmpNo !== extEmpNo);
      return emps;
    },
    codeMaps: async () => codes,
    saveCodeMap: async (kind, extValue, targetValue) => {
      const key = ext(extValue, '외부 코드');
      if (!targetValue.trim()) throw new Error('Glass HR 코드를 골라 주세요');
      if (kind === 'WORK_TYPE' && !(targetValue in WORK_TYPE_TARGET_TEXT)) throw new Error(`없는 Glass HR 코드예요: ${targetValue}`);
      codes = [...codes.filter((m) => !(m.kind === kind && m.extValue === key)), { kind, extValue: key, targetValue: targetValue.trim(), updatedBy: 'demo', updatedAt: now() }]
        .sort((a, b) => a.kind.localeCompare(b.kind) || a.extValue.localeCompare(b.extValue));
      return codes;
    },
    deleteCodeMap: async (kind, extValue) => {
      if (!codes.some((m) => m.kind === kind && m.extValue === extValue)) throw new Error('매핑이 없어요');
      codes = codes.filter((m) => !(m.kind === kind && m.extValue === extValue));
      return codes;
    },
  };
}

export const externalAttendanceApi: ExternalAttendanceApi = import.meta.env.VITE_API === 'mock' ? createMemoryExternalAttendanceApi() : httpExternalAttendanceApi;
