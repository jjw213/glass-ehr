import { useEffect, useState } from 'react';
import { Actions, Card, CardHead } from './ui';
import { contractDeliveryApi as defaultApi, type ContractDeliveryApi } from '../api/contractDeliveries';

/**
 * 홈 알림: 확인하지 않은 근로계약서(#296). 전자 교부된 계약서가 확인 대기면 '증명서 발급 > 내 근로계약서'로 안내한다.
 * 확인할 것이 없거나 불러오지 못하면 숨긴다(홈 전체를 깨지 않게).
 */
export function ContractDeliveryNotice({ api = defaultApi, i = 0, onOpen }: {
  api?: ContractDeliveryApi; i?: number; onOpen: () => void;
}) {
  const [count, setCount] = useState(0);

  useEffect(() => {
    let alive = true;
    api.mine().then(
      (l) => { if (alive) setCount(l.filter((c) => c.status === 'PENDING').length); },
      () => { if (alive) setCount(0); },
    );
    return () => { alive = false; };
  }, [api]);

  if (count === 0) return null;
  return (
    <Card i={i} className="span-2">
      <CardHead title="확인할 근로계약서" sub={`회사가 보낸 근로계약서 ${count}건을 아직 확인하지 않았어요`} />
      <Actions primary={<button className="btn btn--primary" type="button" onClick={onOpen}>근로계약서 확인하기</button>} />
    </Card>
  );
}
