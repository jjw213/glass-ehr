import { useEffect, useState } from 'react';
import { Badge, Card, CardHead } from './ui';
import { ApiError } from '../api/types';
import { hrRecordApi as defaultApi, type ExpiringLicenseView, type HrRecordApi } from '../api/hrRecords';

/** 남은 일수 배지. 이미 지났으면 빨강, 7일 이내면 노랑, 그 밖은 파랑. 인사기록카드 자격 탭도 같이 쓴다(#292). */
export const expiryTone = (daysLeft: number): 'red' | 'amber' | 'blue' =>
  daysLeft < 0 ? 'red' : daysLeft <= 7 ? 'amber' : 'blue';
/** 남은 일수 문구. 인사기록카드 자격 탭도 같이 쓴다(#292). */
export const expiryLabel = (daysLeft: number) =>
  daysLeft < 0 ? `${-daysLeft}일 지남` : daysLeft === 0 ? '오늘 만료' : `D-${daysLeft}`;

/**
 * 대시보드 자격 만료 위젯 (#292). 30일 안에 만료되는(지난 만료 포함) 자격을 만료일 빠른 순으로 보여 준다.
 * `/api/licenses/expiring` 은 인사 권한만 쓰므로 403 이면 위젯을 통째로 숨긴다(서버 권한이 기준).
 */
export function LicenseExpiryWidget({ api = defaultApi, days = 30, i = 0, refreshKey = 0 }: {
  api?: HrRecordApi; days?: number; i?: number; refreshKey?: number;
}) {
  const [rows, setRows] = useState<ExpiringLicenseView[] | null>(null);

  useEffect(() => {
    let alive = true;
    api.expiringLicenses(days).then(
      (r) => { if (alive) setRows(r); },
      (e: unknown) => {
        // 권한 없음(403)은 위젯 숨김, 그 밖의 실패는 빈 목록으로 둔다(대시보드 전체를 깨지 않게).
        if (alive) setRows(e instanceof ApiError && e.status === 403 ? null : []);
      },
    );
    return () => { alive = false; };
  }, [api, days, refreshKey]);

  if (rows === null) return null;
  return (
    <Card i={i} className="span-2 license-expiry">
      <CardHead
        title="만료 앞 자격"
        sub={`${days}일 안에 만료되는 자격 ${rows.length}건`}
      />
      <ul className="list" aria-label={`${days}일 안에 만료되는 자격`}>
        {rows.slice(0, 5).map((r) => (
          <li key={r.licenseId} className="list__row">
            <div className="grow">
              <strong>{r.empName} · {r.licenseName}</strong>
              <span className="muted sm">{r.empNo} · {r.licenseTypeName ?? r.licenseTypeCode} · 만료 {r.expiryDate}</span>
            </div>
            <Badge tone={expiryTone(r.daysLeft)}>{expiryLabel(r.daysLeft)}</Badge>
          </li>
        ))}
        {rows.length === 0 && <li className="muted">{days}일 안에 만료되는 자격이 없어요 🎉</li>}
        {rows.length > 5 && <li className="muted sm">그 밖 {rows.length - 5}건은 인사기록카드 자격 탭에서 볼 수 있어요</li>}
      </ul>
    </Card>
  );
}