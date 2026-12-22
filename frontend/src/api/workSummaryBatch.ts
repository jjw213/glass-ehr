/**
 * 근무 집계 자동 배치 설정 API (#313). 백엔드: WorkSummaryBatchController. 법인은 세션의 현재 법인.
 * 각 시각(서울)마다 전날 하루를 재직 사원 전체로 다시 집계한다(마감된 근태 월은 건너뜀). 법령 수치 없음.
 */
import { call } from './http';
import { ApiError } from './types';

export interface BatchSetting { enabled: boolean; times: string[]; updatedBy: string | null; updatedAt: string | null }
/** status RUNNING 실행 중 / DONE 끝남(failed = 실패 인원) / FAILED 실행 전체 실패. */
export interface BatchRun {
  runId: number; targetDate: string; slot: string; startedAt: string; finishedAt: string | null;
  targets: number; processed: number; failed: number; skipped: number; status: 'RUNNING' | 'DONE' | 'FAILED'; message: string | null;
}
export interface BatchView { setting: BatchSetting; runs: BatchRun[] }

export interface WorkSummaryBatchApi {
  get(): Promise<BatchView>;
  save(enabled: boolean, times: string[]): Promise<BatchView>;
}

export const BATCH_MAX_TIMES = 6;
export const BATCH_STATUS_LABEL: Record<BatchRun['status'], string> = { RUNNING: '실행 중', DONE: '완료', FAILED: '실패' };
const HHMM = /^([01]\d|2[0-3]):[0-5]\d$/;

/** 입력 검사. 백엔드 WorkSummaryBatchService.normalize 와 같은 규칙(서버도 다시 검사한다). */
export function validateTimes(times: string[]): string | null {
  if (times.length === 0 || times.length > BATCH_MAX_TIMES) return `실행 시각은 1~${BATCH_MAX_TIMES}개로 정해 주세요`;
  const bad = times.find((t) => !HHMM.test(t));
  if (bad !== undefined) return `실행 시각은 00:00~23:59 형식으로 적어 주세요: ${bad}`;
  if (new Set(times).size !== times.length) return '같은 실행 시각을 두 번 넣을 수 없어요';
  return null;
}

export const httpWorkSummaryBatchApi: WorkSummaryBatchApi = {
  get: () => call('GET', '/attendance/work-summary-batch'),
  save: (enabled, times) => call('PUT', '/attendance/work-summary-batch', { enabled, times }),
};

/** 데모 모드·테스트용 메모리 구현. 기본값은 켜짐·03:00. */
export function createMockWorkSummaryBatchApi(): WorkSummaryBatchApi {
  let setting: BatchSetting = { enabled: true, times: ['03:00'], updatedBy: null, updatedAt: null };
  const runs: BatchRun[] = [];
  return {
    get: async () => ({ setting: { ...setting, times: [...setting.times] }, runs: [...runs] }),
    save: async (enabled, times) => {
      const err = validateTimes(times);
      if (err) throw new ApiError(400, err);
      setting = { enabled, times: [...times].sort(), updatedBy: 'demo', updatedAt: new Date().toISOString() };
      return { setting: { ...setting, times: [...setting.times] }, runs: [...runs] };
    },
  };
}

export const workSummaryBatchApi = import.meta.env.VITE_API === 'mock' ? createMockWorkSummaryBatchApi() : httpWorkSummaryBatchApi;
