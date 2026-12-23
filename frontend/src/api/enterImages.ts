/**
 * 법인 이미지(회사 로고·직인) API (#370). 백엔드: backend/ EnterImageController. 법인은 세션의 현재 법인(요청에 넣지 않는다).
 * 모두 관리 권한(회사 설정과 같음)만 쓴다. 증명서 출력은 서버 안에서 이미지를 꺼내 쓰고 이 API 를 거치지 않는다.
 * 받는 형식은 PNG·JPEG 뿐이다(SVG 거부). 서버가 파일 머리로 다시 확인하고, 메타데이터를 없애 다시 저장한다.
 */
import { download, upload } from './employeeImport';
import { call } from './http';
import { ApiError } from './types';

export type ImageKind = 'LOGO' | 'SEAL';
/** present=false 면 나머지 값은 null. */
export interface EnterImage {
  kind: ImageKind; label: string; present: boolean; mimeType: string | null; width: number | null; height: number | null;
  byteSize: number | null; uploadedBy: string | null; uploadedAt: string | null;
}
export interface EnterImageLog {
  logId: number; kind: ImageKind; label: string; action: 'UPLOAD' | 'REPLACE' | 'DELETE'; byteSize: number | null;
  actedBy: string; actedAt: string;
}
export interface EnterImageOverview {
  images: EnterImage[]; history: EnterImageLog[]; maxBytes: number; maxWidth: number; maxHeight: number;
}

export interface EnterImageApi {
  overview(): Promise<EnterImageOverview>;
  preview(kind: ImageKind): Promise<Blob>;
  upload(kind: ImageKind, file: File): Promise<EnterImage>;
  remove(kind: ImageKind): Promise<void>;
}

export const httpEnterImageApi: EnterImageApi = {
  overview: () => call('GET', '/enter-images'),
  preview: async (kind) => (await download(`/enter-images/${kind}`, kind)).blob,
  upload: (kind, file) => upload(`/enter-images/${kind}`, file),
  remove: (kind) => call('DELETE', `/enter-images/${kind}`),
};

export const ACTION_LABEL: Record<EnterImageLog['action'], string> = { UPLOAD: '올리기', REPLACE: '바꾸기', DELETE: '지우기' };

export function sizeText(bytes: number): string {
  return bytes >= 1024 * 1024 ? `${(bytes / (1024 * 1024)).toFixed(1).replace(/\.0$/, '')}MB` : `${Math.ceil(bytes / 1024)}KB`;
}

/**
 * 보내기 전 확인(빠른 안내용). 서버가 파일 머리·가로세로·크기를 다시 검사한다.
 * 브라우저가 알려 주는 형식(type)만 보므로 이것만으로 막지 않는다.
 */
export function checkImageFile(file: File, label: string, maxBytes: number): string | null {
  if (file.type !== 'image/png' && file.type !== 'image/jpeg') return `${label} 이미지는 PNG·JPG 파일만 올릴 수 있어요`;
  if (file.size === 0) return '빈 파일은 올릴 수 없어요';
  if (file.size > maxBytes) return `${label} 이미지는 ${sizeText(maxBytes)} 이하만 올릴 수 있어요`;
  return null;
}

const LABEL: Record<ImageKind, string> = { LOGO: '로고', SEAL: '직인' };

/** 데모 모드·테스트용 메모리 구현. 가로세로는 확인하지 않는다(서버만). */
export function createMockEnterImageApi(maxBytes = 1024 * 1024): EnterImageApi {
  const files = new Map<ImageKind, { file: File; at: string }>();
  const history: EnterImageLog[] = [];
  let seq = 0;
  const view = (kind: ImageKind): EnterImage => {
    const f = files.get(kind);
    return {
      kind, label: LABEL[kind], present: !!f, mimeType: f?.file.type ?? null, width: null, height: null,
      byteSize: f?.file.size ?? null, uploadedBy: f ? 'demo' : null, uploadedAt: f?.at ?? null,
    };
  };
  return {
    overview: async () => ({ images: (['LOGO', 'SEAL'] as const).map(view), history: [...history], maxBytes, maxWidth: 2000, maxHeight: 2000 }),
    preview: async (kind) => {
      const f = files.get(kind);
      if (!f) throw new ApiError(404, `등록된 ${LABEL[kind]} 이미지가 없어요`);
      return f.file;
    },
    upload: async (kind, file) => {
      const err = checkImageFile(file, LABEL[kind], maxBytes);
      if (err) throw new ApiError(file.size > maxBytes ? 413 : 415, err);
      const at = new Date().toISOString();
      history.unshift({ logId: ++seq, kind, label: LABEL[kind], action: files.has(kind) ? 'REPLACE' : 'UPLOAD',
        byteSize: file.size, actedBy: 'demo', actedAt: at });
      files.set(kind, { file, at });
      return view(kind);
    },
    remove: async (kind) => {
      if (!files.delete(kind)) throw new ApiError(404, `등록된 ${LABEL[kind]} 이미지가 없어요`);
      history.unshift({ logId: ++seq, kind, label: LABEL[kind], action: 'DELETE', byteSize: null, actedBy: 'demo',
        actedAt: new Date().toISOString() });
    },
  };
}

export const enterImageApi = import.meta.env.VITE_API === 'mock' ? createMockEnterImageApi() : httpEnterImageApi;
