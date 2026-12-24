import { useCallback, useEffect, useRef, useState } from 'react';
import { LuImage } from 'react-icons/lu';
import { Actions, Badge, Card, CardHead, Modal, Working } from '../components/ui';
import {
  ACTION_LABEL, checkImageFile, sizeText, type EnterImage, type EnterImageApi, type EnterImageOverview, type ImageKind,
} from '../api/enterImages';

const errText = (e: unknown, fallback: string) => (e instanceof Error ? e.message : fallback);
const at = (iso: string) => iso.replace('T', ' ').slice(0, 16);

/**
 * 회사 설정 > 회사 이미지(#370). 증명서·인사기록카드에 넣을 회사 로고와 직인을 법인마다 한 장씩 둔다.
 * 미리보기·올리기·바꾸기·지우기와 기록(누가·언제). 관리 권한만 보인다(서버가 다시 막는다).
 */
export function EnterImageCard({ api, toast }: { api: EnterImageApi; toast: (text: string) => void }) {
  const [data, setData] = useState<EnterImageOverview | null>(null);
  const [reload, setReload] = useState(0);
  const [previews, setPreviews] = useState<Partial<Record<ImageKind, string>>>({});
  const [busy, setBusy] = useState<ImageKind | null>(null);
  const [deleting, setDeleting] = useState<EnterImage | null>(null);
  const inputs = useRef<Partial<Record<ImageKind, HTMLInputElement | null>>>({});

  useEffect(() => {
    let alive = true;
    const urls: string[] = [];
    api.overview().then(async (d) => {
      if (!alive) return;
      setData(d);
      const next: Partial<Record<ImageKind, string>> = {};
      for (const img of d.images.filter((i) => i.present)) {
        try {
          const blob = await api.preview(img.kind);
          // jsdom 등 createObjectURL 이 없는 환경에서는 미리보기를 건너뛴다.
          if (typeof URL.createObjectURL === 'function') {
            const url = URL.createObjectURL(blob);
            urls.push(url);
            next[img.kind] = url;
          }
        } catch { /* 미리보기만 못 그린다 */ }
      }
      if (alive) setPreviews(next);
    }, (e: unknown) => toast(errText(e, '회사 이미지를 불러오지 못했어요')));
    return () => {
      alive = false;
      if (typeof URL.revokeObjectURL === 'function') urls.forEach((u) => URL.revokeObjectURL(u));
    };
  }, [api, reload, toast]);

  const send = useCallback(async (img: EnterImage, file: File) => {
    if (!data) return;
    const err = checkImageFile(file, img.label, data.maxBytes);
    if (err) { toast(err); return; }
    setBusy(img.kind);
    try {
      await api.upload(img.kind, file);
      toast(`${img.label} 이미지를 ${img.present ? '바꿨어요' : '올렸어요'}`);
      setReload((n) => n + 1);
    } catch (e) {
      toast(errText(e, '이미지를 올리지 못했어요'));
    } finally {
      setBusy(null);
    }
  }, [api, data, toast]);

  const remove = async () => {
    if (!deleting) return;
    const img = deleting;
    setBusy(img.kind);
    try {
      await api.remove(img.kind);
      toast(`${img.label} 이미지를 지웠어요`);
      setDeleting(null);
      setReload((n) => n + 1);
    } catch (e) {
      toast(errText(e, '이미지를 지우지 못했어요'));
    } finally {
      setBusy(null);
    }
  };

  return (
    <Card i={2}>
      <CardHead title="회사 이미지"
        sub={data ? `증명서에 넣을 로고·직인이에요. PNG·JPG, ${sizeText(data.maxBytes)} 이하, 가로 ${data.maxWidth}px·세로 ${data.maxHeight}px 이하만 올릴 수 있어요`
          : '증명서에 넣을 로고·직인이에요'} />
      {data === null ? (
        <p className="muted code-empty">불러오는 중…</p>
      ) : (
        <div className="enter-image-grid">
          {data.images.map((img) => (
            <section className="enter-image" key={img.kind} aria-label={`${img.label} 이미지`}>
              <h3 className="enter-image__title">{img.label} {img.kind === 'SEAL' && <Badge tone="amber">변경 기록</Badge>}</h3>
              <div className="enter-image__preview">
                {img.present && previews[img.kind]
                  ? <img src={previews[img.kind]} alt={`${img.label} 미리보기`} />
                  : img.present ? <LuImage className="muted" aria-hidden /> : <span className="muted sm">등록된 이미지가 없어요</span>}
              </div>
              {img.present && (
                <p className="muted sm">
                  {img.width !== null && `${img.width}×${img.height}px · `}{img.byteSize !== null && sizeText(img.byteSize)}
                  {img.uploadedAt && ` · ${at(img.uploadedAt)} ${img.uploadedBy ?? ''}`}
                </p>
              )}
              <input type="file" accept="image/png,image/jpeg" hidden aria-label={`${img.label} 파일`}
                ref={(el) => { inputs.current[img.kind] = el; }}
                onChange={(e) => {
                  const file = e.target.files?.[0];
                  e.target.value = '';
                  if (file) void send(img, file);
                }} />
              <Actions label={`${img.label} 이미지 동작`}
                primary={
                  <button className="btn btn--primary" disabled={busy !== null} onClick={() => inputs.current[img.kind]?.click()}>
                    {busy === img.kind ? <Working text="올리는 중" /> : img.present ? '바꾸기' : '올리기'}
                  </button>
                }>
                {img.present && (
                  <button className="btn btn--ghost" disabled={busy !== null} onClick={() => setDeleting(img)}>지우기</button>
                )}
              </Actions>
            </section>
          ))}
        </div>
      )}
      {data && data.history.length > 0 && (
        <div className="table-wrap enter-image-log">
          <table className="code-table table--cards" aria-label="회사 이미지 기록">
            <thead><tr><th>시각</th><th>이미지</th><th>동작</th><th className="hide-sm">한 사람</th></tr></thead>
            <tbody>
              {data.history.map((l) => (
                <tr key={l.logId}>
                  <td className="sm nowrap" data-label="시각">{at(l.actedAt)}</td>
                  <td className="table__main">{l.label}</td>
                  <td data-label="동작">{ACTION_LABEL[l.action]}{l.byteSize !== null && ` (${sizeText(l.byteSize)})`}</td>
                  <td className="hide-sm" data-label="한 사람">{l.actedBy}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <Modal open={deleting !== null} onClose={() => setDeleting(null)} title={deleting ? `${deleting.label} 이미지 지우기` : '이미지 지우기'}>
        <p>지우면 증명서에 {deleting?.label} 이미지가 들어가지 않아요. 지운 기록은 남아요.</p>
        <div className="form__actions">
          <button type="button" className="btn btn--ghost" onClick={() => setDeleting(null)}>취소</button>
          <button type="button" className="btn btn--primary" disabled={busy !== null} onClick={() => void remove()}>지우기</button>
        </div>
      </Modal>
    </Card>
  );
}
