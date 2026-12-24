import { useCallback, useEffect, useRef, useState } from 'react';
import { LuImage } from 'react-icons/lu';
import { Actions, Card, CardHead, Modal, Segmented, Working, cx } from './ui';
import { sizeText } from '../api/enterImages';
import type {
  BackgroundApi, CompanyPhotoKind, CompanyPhotoView, MyPhotoView, PhotoFocus, PhotoLimits, PhotoRef, PhotoStyle,
} from '../api/display';
import { FOCUS_OPTIONS, checkPhotoType, focusPosition, shrinkPhoto } from '../lib/backgroundPhoto';

/**
 * 배경 사진(#391) 화면 부품: 적용 전 미리보기(휴대폰·PC 모양에 카드가 얹힌 모습, 초점·어둡게 하기 조절),
 * 설정 > 배경 장면의 '내 사진' 칸, 회사 설정의 '배경 사진' 카드.
 * 이미지 검사·다시 인코딩·EXIF 회전·메타데이터 제거는 서버(BackgroundPhotoProcessor)가 한다.
 */

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const focusLabel = (f: PhotoFocus) => FOCUS_OPTIONS.find((o) => o.id === f)?.label ?? '가운데';
const focusOf = (label: string): PhotoFocus => FOCUS_OPTIONS.find((o) => o.label === label)?.id ?? 'center';
const objectUrl = (b: Blob) => (typeof URL.createObjectURL === 'function' ? URL.createObjectURL(b) : '');
const revoke = (u: string) => { if (u.startsWith('blob:') && typeof URL.revokeObjectURL === 'function') URL.revokeObjectURL(u); };

/** 고른 파일을 확인하고 긴 변 상한까지 줄인다. 실패하면 안내 문장. */
async function preparePhoto(file: File, limits: PhotoLimits): Promise<Blob | string> {
  const bad = checkPhotoType(file);
  if (bad) return bad;
  let blob: Blob;
  try {
    blob = await shrinkPhoto(file, limits.maxLongSide);
  } catch {
    return '사진을 읽지 못했어요. 다른 사진을 골라 주세요';
  }
  if (blob.size > limits.maxBytes) return `배경 사진은 ${sizeText(limits.maxBytes)} 이하만 올릴 수 있어요`;
  return blob;
}

/** 미리보기 대상: 새로 고른 파일(blob) 또는 이미 올린 사진의 초점·어둡게 하기만 바꾸기(blob=null). */
interface Draft { blob: Blob | null; src: string; style: PhotoStyle }

export function PhotoPreviewModal({ draft, limits, title, busy, onApply, onCancel }: {
  draft: Draft | null; limits: PhotoLimits; title: string; busy: boolean;
  onApply: (style: PhotoStyle) => void; onCancel: () => void;
}) {
  const [style, setStyle] = useState<PhotoStyle>({ focus: 'center', dim: limits.minDim });
  useEffect(() => {
    if (draft) setStyle({ focus: draft.style.focus, dim: Math.max(limits.minDim, Math.min(limits.maxDim, draft.style.dim)) });
  }, [draft, limits]);
  const device = (kind: 'phone' | 'pc', label: string) => (
    <figure className={`photo-preview__device photo-preview__device--${kind}`}>
      <div className="photo-preview__screen">
        {draft?.src && <img src={draft.src} alt="" style={{ objectPosition: focusPosition(style.focus) }} />}
        <div className="photo-preview__dim" style={{ opacity: style.dim / 100 }} />
        <div className="photo-preview__card">
          <strong>오늘 할 일</strong>
          <span>결재 2건이 기다리고 있어요</span>
        </div>
      </div>
      <figcaption className="muted sm">{label}</figcaption>
    </figure>
  );
  return (
    <Modal open={draft !== null} onClose={onCancel} locked={busy} title={title}>
      <div className="photo-preview" aria-label="배경 사진 미리보기">
        {device('phone', '휴대폰')}
        {device('pc', 'PC')}
      </div>
      <div className="form photo-preview__controls">
        <div className="field">
          <span className="field__label">초점 위치</span>
          <Segmented small label="초점 위치" options={FOCUS_OPTIONS.map((o) => o.label)} value={focusLabel(style.focus)}
            onChange={(v) => setStyle((s) => ({ ...s, focus: focusOf(v) }))} />
        </div>
        <label className="field">
          <span className="field__label">어둡게 하기 {style.dim}%</span>
          <input type="range" aria-label="어둡게 하기" min={limits.minDim} max={limits.maxDim} step={5} value={style.dim}
            onChange={(e) => setStyle((s) => ({ ...s, dim: Math.max(limits.minDim, Number(e.target.value)) }))} />
          <span className="muted sm">글자가 잘 보이도록 {limits.minDim}%보다 밝게는 할 수 없어요</span>
        </label>
      </div>
      <Actions className="form__actions" label="미리보기 동작"
        primary={<button className="btn btn--primary" disabled={busy} onClick={() => onApply(style)}>{busy ? <Working text="적용 중" /> : '적용'}</button>}>
        <button className="btn btn--ghost" disabled={busy} onClick={onCancel}>취소</button>
      </Actions>
    </Modal>
  );
}

/** 파일 고르기 → 줄이기 → 미리보기 → 적용 흐름을 묶는다. */
function usePhotoDraft(toast: (t: string) => void) {
  const [draft, setDraft] = useState<Draft | null>(null);
  const [busy, setBusy] = useState(false);
  const close = useCallback(() => setDraft(null), []);
  // 미리보기를 닫거나 바꾸면 앞 미리보기의 blob 주소를 놓아 준다.
  useEffect(() => () => { if (draft) revoke(draft.src); }, [draft]);
  const pickFile = useCallback(async (file: File, limits: PhotoLimits, style: PhotoStyle) => {
    const r = await preparePhoto(file, limits);
    if (typeof r === 'string') { toast(r); return; }
    setDraft({ blob: r, src: objectUrl(r), style });
  }, [toast]);
  const adjust = useCallback((photo: PhotoRef) => setDraft({ blob: null, src: photo.smallUrl, style: { focus: photo.focus, dim: photo.dim } }), []);
  const run = useCallback(async (work: () => Promise<void>) => {
    setBusy(true);
    try { await work(); } finally { setBusy(false); }
  }, []);
  return { draft, busy, close, pickFile, adjust, run };
}

function FileInput({ label, inputRef, onFile }: { label: string; inputRef: (el: HTMLInputElement | null) => void; onFile: (f: File) => void }) {
  return (
    <input type="file" accept="image/png,image/jpeg" hidden aria-label={label} ref={inputRef}
      onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ''; if (f) onFile(f); }} />
  );
}

export interface SceneOption { id: string; name: string; active: boolean; onPick: () => void }

/**
 * 설정 > 배경 장면. 장면(노을·새벽·밤)과 '내 사진'을 나란히 고른다.
 * 회사가 고정했거나(locked) 장면 선택만 허용이면(allowed=false) '내 사진' 칸과 올리기 버튼을 숨긴다.
 */
export function ScenePicker({ api, scenes, editable, locked, refresh, toast }: {
  api: BackgroundApi; scenes: SceneOption[]; editable: boolean; locked: boolean;
  refresh: () => Promise<void>; toast: (t: string) => void;
}) {
  const [view, setView] = useState<MyPhotoView | null>(null);
  const [removing, setRemoving] = useState(false);
  const input = useRef<HTMLInputElement | null>(null);
  const { draft, busy, close, pickFile, adjust, run } = usePhotoDraft(toast);

  useEffect(() => {
    let alive = true;
    api.my().then((v) => { if (alive) setView(v); }, () => { /* 사진 칸만 못 보인다 */ });
    return () => { alive = false; };
  }, [api]);

  const showPhoto = !!view && view.allowed && !locked;
  const usingMine = showPhoto && view.use && !!view.photo;
  const done = async (v: MyPhotoView, msg: string) => { setView(v); toast(msg); await refresh(); };
  const fail = (e: unknown, fb: string) => toast(errText(e, fb));

  const pickScene = (s: SceneOption) => {
    if (!usingMine) { s.onPick(); return; }
    void run(async () => {
      try { setView(await api.useMine(false)); s.onPick(); await refresh(); } catch (e) { fail(e, '장면으로 바꾸지 못했어요'); }
    });
  };
  const pickMine = () => {
    if (!view?.photo) { input.current?.click(); return; }
    if (usingMine) return;
    void run(async () => { try { await done(await api.useMine(true), '내 사진을 배경으로 써요'); } catch (e) { fail(e, '내 사진으로 바꾸지 못했어요'); } });
  };
  const apply = (style: PhotoStyle) => {
    if (!draft) return;
    const isNew = draft.blob !== null;
    void run(async () => {
      try {
        await done(await api.saveMine(draft.blob, style), isNew ? '내 사진을 배경으로 올렸어요' : '배경 사진을 조절했어요');
        close();
      } catch (e) { fail(e, '사진을 올리지 못했어요'); }
    });
  };
  const remove = () => void run(async () => {
    try { await done(await api.removeMine(), '내 사진을 지웠어요'); setRemoving(false); } catch (e) { fail(e, '사진을 지우지 못했어요'); }
  });

  return (
    <>
      <div className="scenes">
        {scenes.map((s) => (
          <button key={s.id} disabled={!editable || busy} className={cx('scene-thumb', `thumb--${s.id}`, s.active && !usingMine && 'active')} onClick={() => pickScene(s)}>
            <span className="scene-thumb__img" />
            <span>{s.name}</span>
          </button>
        ))}
        {showPhoto && (
          <button disabled={!editable || busy} className={cx('scene-thumb', 'thumb--photo', usingMine && 'active')} onClick={pickMine}>
            <span className="scene-thumb__img">
              {view.photo ? <img src={view.photo.smallUrl} alt="" style={{ objectPosition: focusPosition(view.photo.focus) }} /> : <LuImage aria-hidden />}
            </span>
            <span>내 사진</span>
          </button>
        )}
      </div>
      {showPhoto && (
        <>
          <p className="muted sm display-note">PNG·JPG 사진을 올리면 긴 변 {view.limits.maxLongSide}px 이하로 줄여 보내요. 사진의 위치 정보는 지워서 저장해요</p>
          <FileInput label="내 배경 사진 파일" inputRef={(el) => { input.current = el; }}onFile={(f) => void pickFile(f, view.limits, view.photo ?? { focus: 'center', dim: view.limits.minDim })} />
          <Actions label="내 사진 동작"
            primary={<button className="btn btn--primary" disabled={!editable || busy} onClick={() => input.current?.click()}>{view.photo ? '사진 바꾸기' : '사진 올리기'}</button>}>
            {view.photo && <button className="btn btn--ghost" disabled={!editable || busy} onClick={() => setRemoving(true)}>지우기</button>}
            {view.photo && <button className="btn btn--ghost" disabled={!editable || busy} onClick={() => adjust(view.photo!)}>조절</button>}
          </Actions>
          <PhotoPreviewModal draft={draft} limits={view.limits} title="내 배경 사진 미리보기" busy={busy} onApply={apply} onCancel={close} />
          <Modal open={removing} onClose={() => setRemoving(false)} title="내 사진 지우기">
            <p>올린 내 사진을 지우고 고른 장면으로 돌아가요.</p>
            <Actions className="form__actions" primary={<button className="btn btn--primary" disabled={busy} onClick={remove}>지우기</button>}>
              <button className="btn btn--ghost" onClick={() => setRemoving(false)}>취소</button>
            </Actions>
          </Modal>
        </>
      )}
    </>
  );
}

const KINDS: { kind: CompanyPhotoKind; label: string; note: string }[] = [
  { kind: 'APP', label: '앱 배경', note: '모든 사용자의 화면 뒤에 깔려요. 개인 사진을 허용하면 사용자가 자기 사진으로 바꿀 수 있어요' },
  { kind: 'LOGIN', label: '로그인 배경', note: '비워 두면 앱 배경을 흐리게 깔아요' },
];

/** 회사 설정 > 배경 사진(#391). 회사 설정 권한만 보인다(서버가 다시 막는다). 바꾸면 모든 사용자에게 바로 적용된다. */
export function BackgroundPhotoCard({ api, toast, onChanged }: { api: BackgroundApi; toast: (t: string) => void; onChanged?: () => void }) {
  const [data, setData] = useState<CompanyPhotoView | null>(null);
  const [kind, setKind] = useState<CompanyPhotoKind>('APP');
  const [deleting, setDeleting] = useState<CompanyPhotoKind | null>(null);
  const inputs = useRef<Partial<Record<CompanyPhotoKind, HTMLInputElement | null>>>({});
  const { draft, busy, close, pickFile, adjust, run } = usePhotoDraft(toast);

  useEffect(() => {
    let alive = true;
    api.company().then((d) => { if (alive) setData(d); }, (e: unknown) => toast(errText(e, '배경 사진을 불러오지 못했어요')));
    return () => { alive = false; };
  }, [api, toast]);

  const label = (k: CompanyPhotoKind) => KINDS.find((x) => x.kind === k)!.label;
  const apply = (style: PhotoStyle) => {
    if (!draft) return;
    void run(async () => {
      try {
        setData(await api.saveCompany(kind, draft.blob, style));
        toast(`${label(kind)}을 적용했어요`);
        close();
        onChanged?.();
      } catch (e) { toast(errText(e, '사진을 올리지 못했어요')); }
    });
  };
  const remove = () => {
    if (!deleting) return;
    const k = deleting;
    void run(async () => {
      try { setData(await api.removeCompany(k)); toast(`${label(k)}을 지웠어요`); setDeleting(null); onChanged?.(); } catch (e) { toast(errText(e, '사진을 지우지 못했어요')); }
    });
  };

  return (
    <Card i={2}>
      <CardHead title="배경 사진"
        sub={data ? `회사 전체에 깔 배경이에요. PNG·JPG, 긴 변 ${data.limits.maxLongSide}px·${sizeText(data.limits.maxBytes)} 이하로 줄여 올려요. 위치 정보는 지워서 저장해요` : '회사 전체에 깔 배경이에요'} />
      {data === null ? (
        <p className="muted code-empty">불러오는 중…</p>
      ) : (
        <div className="enter-image-grid">
          {KINDS.map((k) => {
            const p = k.kind === 'APP' ? data.app : data.login;
            return (
              <section className="enter-image" key={k.kind} aria-label={k.label}>
                <h3 className="enter-image__title">{k.label}</h3>
                <div className="enter-image__preview enter-image__preview--photo">
                  {p ? <img src={p.smallUrl} alt={`${k.label} 미리보기`} style={{ objectPosition: focusPosition(p.focus) }} />
                    : <span className="muted sm">{k.kind === 'LOGIN' && data.app ? '앱 배경을 흐리게 깔아요' : '등록된 사진이 없어요'}</span>}
                </div>
                <p className="muted sm">{p ? `초점 ${focusLabel(p.focus)} · 어둡게 ${p.dim}%` : k.note}</p>
                <FileInput label={`${k.label} 파일`} inputRef={(el) => { inputs.current[k.kind] = el; }}
                  onFile={(f) => { setKind(k.kind); void pickFile(f, data.limits, p ?? { focus: 'center', dim: data.limits.minDim }); }} />
                <Actions label={`${k.label} 동작`}
                  primary={<button className="btn btn--primary" disabled={busy} onClick={() => inputs.current[k.kind]?.click()}>{p ? '바꾸기' : '올리기'}</button>}>
                  {p && <button className="btn btn--ghost" disabled={busy} onClick={() => setDeleting(k.kind)}>지우기</button>}
                  {p && <button className="btn btn--ghost" disabled={busy} onClick={() => { setKind(k.kind); adjust(p); }}>조절</button>}
                </Actions>
              </section>
            );
          })}
        </div>
      )}
      {data && <PhotoPreviewModal draft={draft} limits={data.limits} title={`${label(kind)} 미리보기`} busy={busy} onApply={apply} onCancel={close} />}
      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title="배경 사진 지우기">
        <p>{deleting && label(deleting)}을 지우면 사용자 화면이 고른 장면으로 돌아가요.</p>
        <Actions className="form__actions" primary={<button className="btn btn--primary" disabled={busy} onClick={remove}>지우기</button>}>
          <button className="btn btn--ghost" onClick={() => setDeleting(null)}>취소</button>
        </Actions>
      </Modal>
    </Card>
  );
}

/** 서비스 기본 로그인 배경 한 장(#412). photo=null 이면 등록 안 됨. */
export interface ServicePhotoView { photo: PhotoRef | null; limits: PhotoLimits }

/**
 * 운영자 콘솔 > 기본 로그인 배경(#412). 회사 코드 입력 전 첫 로그인 화면과 고객사 배경이 없는 로그인 화면에 깔린다.
 * 서비스 운영자만 쓴다(서버가 운영자 세션·TOTP 를 다시 확인한다). 미리보기·초점·어둡게 하기는 회사 배경과 같은 부품을 쓴다.
 */
export function DefaultLoginBackgroundCard({ load, save, remove, onFail, toast }: {
  load: () => Promise<ServicePhotoView>;
  save: (file: Blob | null, style: PhotoStyle) => Promise<ServicePhotoView>;
  remove: () => Promise<ServicePhotoView>;
  onFail: (e: unknown) => void;
  toast: (t: string) => void;
}) {
  const [data, setData] = useState<ServicePhotoView | null>(null);
  const [deleting, setDeleting] = useState(false);
  const input = useRef<HTMLInputElement | null>(null);
  const { draft, busy, close, pickFile, adjust, run } = usePhotoDraft(toast);

  useEffect(() => {
    let alive = true;
    load().then((d) => { if (alive) setData(d); }, onFail);
    return () => { alive = false; };
  }, [load, onFail]);

  const apply = (style: PhotoStyle) => {
    if (!draft) return;
    void run(async () => {
      try { setData(await save(draft.blob, style)); toast('기본 로그인 배경을 적용했어요'); close(); } catch (e) { onFail(e); }
    });
  };
  const confirmRemove = () => void run(async () => {
    try { setData(await remove()); toast('기본 로그인 배경을 지웠어요'); setDeleting(false); } catch (e) { onFail(e); }
  });
  const p = data?.photo ?? null;

  return (
    <section className="enter-image" aria-label="기본 로그인 배경">
      <h2 className="enter-image__title">기본 로그인 배경</h2>
      <p className="muted sm">
        회사 코드를 넣기 전 첫 로그인 화면과, 로그인 배경을 정하지 않은 고객사의 로그인 화면에 깔려요. 비워 두면 노을 장면이에요.
        {data && ` PNG·JPG, 긴 변 ${data.limits.maxLongSide}px·${sizeText(data.limits.maxBytes)} 이하로 줄여 올려요. 위치 정보는 지워서 저장해요`}
      </p>
      {data === null ? <p className="muted" role="status">불러오는 중…</p> : (
        <>
          <div className="enter-image__preview enter-image__preview--photo">
            {p ? <img src={p.smallUrl} alt="기본 로그인 배경 미리보기" style={{ objectPosition: focusPosition(p.focus) }} />
              : <span className="muted sm">등록된 사진이 없어요 (노을 장면)</span>}
          </div>
          {p && <p className="muted sm">초점 {focusLabel(p.focus)} · 어둡게 {p.dim}%</p>}
          <FileInput label="기본 로그인 배경 파일" inputRef={(el) => { input.current = el; }}
            onFile={(f) => void pickFile(f, data.limits, p ?? { focus: 'center', dim: data.limits.minDim })} />
          <Actions label="기본 로그인 배경 동작"
            primary={<button className="btn btn--primary" disabled={busy} onClick={() => input.current?.click()}>{p ? '바꾸기' : '올리기'}</button>}>
            {p && <button className="btn btn--ghost" disabled={busy} onClick={() => setDeleting(true)}>지우기</button>}
            {p && <button className="btn btn--ghost" disabled={busy} onClick={() => adjust(p)}>조절</button>}
          </Actions>
          <PhotoPreviewModal draft={draft} limits={data.limits} title="기본 로그인 배경 미리보기" busy={busy} onApply={apply} onCancel={close} />
        </>
      )}
      <Modal open={deleting} onClose={() => setDeleting(false)} locked={busy} title="기본 로그인 배경 지우기">
        <p>지우면 회사 코드 입력 전 로그인 화면과 배경이 없는 고객사 로그인 화면이 노을 장면으로 돌아가요.</p>
        <Actions className="form__actions" primary={<button className="btn btn--primary" disabled={busy} onClick={confirmRemove}>{busy ? <Working text="지우는 중" /> : '지우기'}</button>}>
          <button className="btn btn--ghost" disabled={busy} onClick={() => setDeleting(false)}>취소</button>
        </Actions>
      </Modal>
    </section>
  );
}
