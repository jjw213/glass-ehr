import { useEffect, useState } from 'react';
import { Actions } from './ui';
import type { RefusalApi, RefusalNotice } from '../api/leavePromotion';
import { seoulTime } from '../api/punches';

/**
 * 연차 사용 시기 지정일 노무수령 거부 통지 (#291, 근로기준법 제61조). 지정일에 출근 타각하면 서버가 통지를 남기고,
 * 출퇴근 위젯이 오늘 내 통지를 읽어 문구와 확인 버튼을 띄운다. 확인 시각은 한 번만 남고 통지는 고칠 수 없다.
 * reloadKey 가 바뀌면(출근 기록 직후 등) 다시 읽는다. 읽기 실패는 위젯을 막지 않도록 조용히 넘긴다.
 */
export function LeavePromoRefusalNotice({ api, reloadKey = 0 }: {
  api: Pick<RefusalApi, 'refusalMine' | 'ackRefusal'>; reloadKey?: number;
}) {
  const [notice, setNotice] = useState<RefusalNotice | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  useEffect(() => {
    let alive = true;
    api.refusalMine().then((r) => { if (alive) setNotice(r.notice); }).catch(() => { /* 통지 조회 실패는 위젯을 막지 않는다 */ });
    return () => { alive = false; };
  }, [api, reloadKey]);

  if (!notice) return null;

  const ack = async () => {
    setBusy(true);
    setError(null);
    try {
      setNotice(await api.ackRefusal(notice.refusalId));
    } catch (e) {
      setError(e instanceof Error ? e.message : '확인을 저장하지 못했어요');
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="punch-widget__consent" role="alertdialog" aria-label="연차 사용 시기 지정일 통지">
      <p className="sm"><strong>연차 사용 시기 지정일 안내</strong></p>
      <p className="sm" style={{ whiteSpace: 'pre-line' }}>{notice.noticeText}</p>
      {error && <p className="muted sm" role="alert">{error}</p>}
      {notice.acknowledgedAt
        ? <p className="muted sm" aria-label="통지 확인 시각">{seoulTime(notice.acknowledgedAt)}에 확인했어요</p>
        : <Actions primary={<button className="btn btn--primary" type="button" disabled={busy} onClick={() => void ack()}>확인했어요</button>} />}
    </div>
  );
}
