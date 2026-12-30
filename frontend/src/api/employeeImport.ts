/**
 * 사원 엑셀(CSV) 일괄 등록·목록 내려받기 (#20), 가져오기 묶음 되돌리기 (#206). 백엔드: EmployeeImportController, EmployeeController.export.
 * 서버가 권한을 다시 검사하고(등록 = 관리자·인사, 내려받기 = 관리자·인사·급여), 내려받을 때 사원마다 다운로드 로그를 남긴다.
 */
import { csrfHeader, notifyIfUnauthorized } from './http';
import { ApiError } from './types';

/** 행 확인용 값은 서버가 정한 열(shownColumns)만 온다. 주민등록번호·주소 등은 오지 않는다. */
/** warnings: 확정은 막지 않지만 담당자가 봐야 하는 내용(예: 외부 근태 가져오기의 휴가 잔여 부족 경고). */
export interface ImportRow { rowNo: number; values: Record<string, string | null>; errors: string[]; warnings?: string[] }
/** summary: 대상이 따로 알리는 요약(예: 일괄 발령의 '신규 사원 N명 생성', #447). */
export interface ImportPreview {
  totalRows: number; errorRows: number; confirmable: boolean; fileErrors: string[]; shownColumns: string[]; rows: ImportRow[];
  summary?: string[];
}
/** labels: 등록한 사번(파일 행 순서). batchId: 되돌리기에 쓰는 가져오기 묶음 번호. */
export interface ImportConfirmed { batchId: number; created: number; labels: string[] }
/** 가져오기 묶음(#206). status: APPLIED(적용) | UNDONE(되돌림). */
export interface ImportBatch {
  batchId: number; target: string; fileName: string | null; rowCount: number; status: 'APPLIED' | 'UNDONE';
  createdBy: string; createdAt: string; undoneBy: string | null; undoneAt: string | null;
}

/** 확정 거부(422). 서버가 다시 검사한 행별 오류를 함께 준다. */
export class ImportRejected extends Error {
  constructor(message: string, readonly preview: ImportPreview) { super(message); }
}

export interface DownloadedFile { blob: Blob; filename: string }

/** 가져오기 한 대상(사원·발령 이력·근로계약)의 양식·미리보기·확정·묶음·되돌리기. */
export interface ImportApi {
  template(): Promise<DownloadedFile>;
  preview(file: File): Promise<ImportPreview>;
  confirm(file: File, selectedRows?: number[]): Promise<ImportConfirmed>;
  batches(): Promise<ImportBatch[]>;
  undo(batchId: number): Promise<ImportBatch>;
}

export interface EmployeeImportApi extends ImportApi {
  exportList(includeRetired: boolean): Promise<DownloadedFile>;
}

/** 발령 이력·근로계약 가져오기 (#207). 백엔드: DataImportController /api/imports/{kind}. */
export type RecordImportKind = 'appointments' | 'contracts';

/** 사원 화면 "가져온 기록" (#207). target: EMPLOYEE | APPOINTMENT | CONTRACT. 되돌린 묶음은 오지 않는다. */
export interface ImportedRecord {
  target: string; batchId: number; refId: number; refLabel: string; fileName: string | null; createdBy: string; createdAt: string;
}

const headers = csrfHeader;

async function fail(res: Response): Promise<never> {
  notifyIfUnauthorized(res.status, '/employees');
  let msg = `요청에 실패했어요 (${res.status})`;
  let body: { error?: string; preview?: ImportPreview } | null = null;
  try { body = (await res.json()) as { error?: string; preview?: ImportPreview }; } catch { /* not JSON */ }
  if (body?.error) msg = body.error;
  if (res.status === 422 && body?.preview) throw new ImportRejected(msg, body.preview);
  throw new ApiError(res.status, msg);
}

async function send(path: string, init: RequestInit): Promise<Response> {
  try {
    return await fetch('/api' + path, { credentials: 'same-origin', ...init, headers: { ...headers(), ...(init.headers as Record<string, string> | undefined) } });
  } catch {
    throw new ApiError(0, '서버에 연결할 수 없어요. 서버가 켜져 있는지 확인해 주세요');
  }
}

/** Content-Disposition 의 filename 을 꺼낸다. 없으면 fallback. */
export function filenameOf(disposition: string | null, fallback: string) {
  const m = disposition ? /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(disposition) : null;
  return m ? decodeURIComponent(m[1]) : fallback;
}

export async function downloadArchive(path: string) {
  const res = await send(path, { method: 'GET' });
  if (!res.ok) return fail(res);
  const password = res.headers.get('X-Archive-Password');
  if (!password) throw new Error('압축 암호를 받지 못했어요. 다시 시도해 주세요');
  const blob = await res.blob();
  return { password, blob, filename: filenameOf(res.headers.get('Content-Disposition'), 'payroll.zip') };
}

export async function download(path: string, fallback: string): Promise<DownloadedFile> {
  const res = await send(path, { method: 'GET' });
  if (!res.ok) return fail(res);
  return { blob: await res.blob(), filename: filenameOf(res.headers.get('Content-Disposition'), fallback) };
}

/** JSON 본문을 POST 하고 파일을 받는다(인사기록카드 일괄 출력 #295). */
export async function downloadPost(path: string, body: unknown, fallback: string): Promise<DownloadedFile> {
  const res = await send(path, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) });
  if (!res.ok) return fail(res);
  return { blob: await res.blob(), filename: filenameOf(res.headers.get('Content-Disposition'), fallback) };
}

/** multipart 로 file(없으면 빼고)과 fields(배경 사진 초점·어둡게 하기 등, #391)를 보낸다. */
export async function upload<T>(path: string, file: Blob | null, fields: Record<string, string> = {}): Promise<T> {
  const form = new FormData();
  if (file) form.append('file', file, file instanceof File ? file.name : 'photo.jpg');
  Object.entries(fields).forEach(([k, v]) => form.append(k, v));
  const res = await send(path, { method: 'POST', body: form });
  if (!res.ok) return fail(res);
  return res.json() as Promise<T>;
}

async function json<T>(path: string, method: 'GET' | 'POST'): Promise<T> {
  const res = await send(path, { method });
  if (!res.ok) return fail(res);
  return res.json() as Promise<T>;
}

/** base 아래 template·preview·confirm·batches 주소를 쓰는 가져오기 API. */
export function importApiAt(base: string, templateName: string): ImportApi {
  return {
    template: () => download(`${base}/template`, templateName),
    preview: (file) => upload(`${base}/preview`, file),
    confirm: (file, selectedRows) => upload(`${base}/confirm`, file,
      selectedRows ? { selectedRows: selectedRows.join(',') } : {}),
    batches: () => json<ImportBatch[]>(`${base}/batches`, 'GET'),
    undo: (batchId) => json<ImportBatch>(`${base}/batches/${batchId}/undo`, 'POST'),
  };
}

export const httpEmployeeImportApi: EmployeeImportApi = {
  ...importApiAt('/employees/import', 'employee-import-template.csv'),
  exportList: (includeRetired) => download(`/employees/export?includeRetired=${includeRetired}`, 'employees.csv'),
};

export const httpRecordImportApis: Record<RecordImportKind, ImportApi> = {
  appointments: importApiAt('/imports/appointments', 'appointment-import-template.csv'),
  contracts: importApiAt('/imports/contracts', 'contract-import-template.csv'),
};

export const fetchImportedRecords = (empId: number) => json<ImportedRecord[]>(`/employees/${empId}/imported-records`, 'GET');

/** 브라우저에서 파일 저장. 테스트에서는 바꿔 끼운다. */
export function saveFile(f: DownloadedFile) {
  const url = URL.createObjectURL(f.blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = f.filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
}
