/**
 * 사업장 좌표·반경 API (#73). 백엔드: MobileGpsController(/api/attendance/geofences).
 * 휴대폰 GPS 출퇴근의 반경 판정에 쓰는 사업장 기준점(사업장당 1개)을 적용 시작일과 함께 관리한다.
 * 기본 반경 200m·좌표 보관 30일·동의 이력 퇴직 후 3년은 회사 운영 설정값이다(법정 기준값 아님, 2026-12-12 결정).
 */
import { call } from './http';

export interface Site { siteCode: string; siteName: string }
export interface Geofence {
  geofenceId: number; siteCode: string; latitude: number; longitude: number; radiusM: number;
  validFrom: string; validTo: string | null; createdBy: string; createdAt: string;
}
export interface Retention { coordRetentionDays: number; consentRetentionYears: number; saved: boolean }
export interface GeofenceList { today: string; defaultRadiusM: number; sites: Site[]; geofences: Geofence[]; retention: Retention }
export interface GeofenceRequest { siteCode: string; latitude: number; longitude: number; radiusM: number; validFrom: string }

export interface GeofenceApi {
  list(): Promise<GeofenceList>;
  save(req: GeofenceRequest): Promise<GeofenceList>;
  saveRetention(r: { coordRetentionDays: number; consentRetentionYears: number }): Promise<GeofenceList>;
}

export const httpGeofenceApi: GeofenceApi = {
  list: () => call('GET', '/attendance/geofences'),
  save: (req) => call('POST', '/attendance/geofences', req),
  saveRetention: (r) => call('PUT', '/attendance/geofences/retention', r),
};

/** 화면 입력 검사(서버도 같은 범위로 다시 검사한다). null = 통과. */
export function validateGeofence(r: GeofenceRequest, today: string): string | null {
  if (!r.siteCode) return '사업장을 골라 주세요';
  if (!Number.isFinite(r.latitude) || r.latitude < -90 || r.latitude > 90) return '위도는 -90~90 사이로 넣어 주세요';
  if (!Number.isFinite(r.longitude) || r.longitude < -180 || r.longitude > 180) return '경도는 -180~180 사이로 넣어 주세요';
  if (!Number.isInteger(r.radiusM) || r.radiusM < 10 || r.radiusM > 10000) return '반경은 10~10000m 로 넣어 주세요';
  if (!/^\d{4}-\d{2}-\d{2}$/.test(r.validFrom) || r.validFrom < today) return '적용 시작일은 오늘 이후로 넣어 주세요';
  return null;
}

/** 그날 적용되는 기준점. */
export const geofenceOn = (list: Geofence[], siteCode: string, date: string) =>
  list.find((g) => g.siteCode === siteCode && g.validFrom <= date && (!g.validTo || g.validTo > date)) ?? null;

/** 브라우저 안의 가짜 백엔드(VITE_API=mock). 좌표는 가짜 값. */
export function createMockGeofenceApi(today: () => string = () => new Date().toISOString().slice(0, 10)): GeofenceApi {
  const sites: Site[] = [{ siteCode: 'S01', siteName: '본사 사업장(예시)' }];
  let rows: Geofence[] = [];
  let retention: Retention = { coordRetentionDays: 30, consentRetentionYears: 3, saved: false };
  let seq = 0;
  const view = (): GeofenceList => ({ today: today(), defaultRadiusM: 200, sites: [...sites], geofences: structuredClone(rows), retention: { ...retention } });
  return {
    async list() { return view(); },
    async save(req) {
      const err = validateGeofence(req, today());
      if (err) throw new Error(err);
      const mine = rows.filter((g) => g.siteCode === req.siteCode);
      const last = mine.map((g) => g.validFrom).sort().pop();
      if (last && last > req.validFrom) throw new Error(`이 사업장에는 ${last} 부터 적용할 기준점이 이미 있어요. 그 날짜 이후로 넣어 주세요`);
      if (last === req.validFrom) {
        rows = rows.map((g) => (g.siteCode === req.siteCode && g.validFrom === last ? { ...g, ...req } : g));
      } else {
        rows = rows.map((g) => (g.siteCode === req.siteCode && !g.validTo ? { ...g, validTo: req.validFrom } : g));
        rows.unshift({ geofenceId: ++seq, ...req, validTo: null, createdBy: 'demo', createdAt: new Date().toISOString() });
      }
      return view();
    },
    async saveRetention(r) {
      if (r.coordRetentionDays < 1 || r.coordRetentionDays > 3650 || r.consentRetentionYears < 1 || r.consentRetentionYears > 20) {
        throw new Error('좌표 보관은 1~3650일, 동의 이력 보관은 1~20년으로 넣어 주세요');
      }
      retention = { ...r, saved: true };
      return view();
    },
  };
}

export const geofenceApi: GeofenceApi = import.meta.env.VITE_API === 'mock' ? createMockGeofenceApi() : httpGeofenceApi;
