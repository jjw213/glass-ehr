import { createContext, useContext } from 'react';
import type { ModuleId } from '../nav';
import { MODULES, navById } from '../nav';
import type { PageId } from './store';
import { trialDaysLeft } from '../api/trial';
import { seoulToday } from '../lib/orgTree';
import type { ModuleEnding } from '../api/types';

/**
 * 읽기 전용 모듈(#428, 해지 뒤 정책 기간). 화면이 이 모듈에 속하면 AppShell 이 값을 넣고, 공통 버튼 묶음(Actions)은
 * 저장·추가 같은 주요 버튼(primary)을 그리지 않는다. 실제 차단은 서버(403 "구독이 끝나 읽기 전용이에요…")가 한다.
 */
export interface ReadOnlyInfo { module: ModuleId; until: string }

export const ReadOnlyCtx = createContext<ReadOnlyInfo | null>(null);

/** 지금 화면이 읽기 전용인가(없으면 null). */
export const useReadOnly = () => useContext(ReadOnlyCtx);

/** 화면이 속한 모듈(또는 화면이 부르는 다른 모듈 needs)이 읽기 전용이면 그 모듈과 마지막 날. */
export function readOnlyOf(page: PageId, readOnlyModules?: Readonly<Record<string, string>>): ReadOnlyInfo | null {
  if (!readOnlyModules) return null;
  const n = navById(page);
  for (const m of [n.module, n.needs]) {
    if (m && readOnlyModules[m]) return { module: m, until: readOnlyModules[m] };
  }
  return null;
}

/** 남은 날(오늘 포함). 마지막 날이 오늘이면 1. */
export const readOnlyDaysLeft = (until: string, today = seoulToday()) => trialDaysLeft(until, today) + 1;

/** '읽기 전용 · 3일 남음'(마지막 날이면 '오늘까지'). */
export const readOnlyLabel = (until: string, today = seoulToday()) => {
  const left = readOnlyDaysLeft(until, today);
  return `읽기 전용 · ${left <= 1 ? '오늘까지' : `${left}일 남음`}`;
};

/** 메뉴의 대메뉴 옆 표시. 읽기 전용이 아니면 아무것도 그리지 않는다. */
export function ReadOnlyTag({ module, readOnlyModules }: { module: string; readOnlyModules?: Readonly<Record<string, string>> }) {
  const until = readOnlyModules?.[module];
  if (!until) return null;
  return <em className="readonly-tag" title={`${until}까지 조회만 할 수 있어요`}>{readOnlyLabel(until)}</em>;
}

/**
 * 모듈 해지 예약 안내 띠(#429). 고객사 관리자에게만 서버가 값을 준다. 종료 예정일, 그 뒤 조회만 되는 기간,
 * 종료 전에 끝낼 일(마감 안 된 근태 월·확정 안 된 급여 차수·결재 중 문서)의 건수를 알린다.
 */
export function ModuleEndingBanner({ endings }: { endings?: readonly ModuleEnding[] }) {
  if (!endings || endings.length === 0) return null;
  return (
    <div className="badge badge--amber" role="alert" aria-label="모듈 해지 예정 안내">
      {endings.map((e) => {
        const label = MODULES.find((x) => x.id === e.moduleId)?.label ?? e.moduleId;
        const todo = e.pending.filter((p) => p.count > 0);
        return (
          <p key={e.moduleId}>
            {label} 해지 예정: {e.endsAt}까지 쓸 수 있어요.
            {' '}{e.readOnlyUntil ? `그 뒤 ${e.readOnlyUntil}까지는 조회만 할 수 있어요.` : '그 다음 날부터 메뉴가 꺼져요.'}
            {todo.length > 0 && <>{' '}남은 할 일: {todo.map((p) => `${p.label} ${p.count}건`).join(', ')}.</>}
          </p>
        );
      })}
    </div>
  );
}

/**
 * 민감정보 삭제 안내 띠(#432). 고객사 관리자에게만 서버가 값을 준다. 지우는 날 전에 다시 구독하거나
 * 운영자가 정책을 '유지'로 바꾸면 지우지 않는다(서버가 실행 직전에 다시 확인).
 */
export function SensitivePurgeBanner({ purges }: { purges?: Readonly<Record<string, string>> }) {
  const items = Object.entries(purges ?? {});
  if (items.length === 0) return null;
  return (
    <p className="badge badge--red" role="alert" aria-label="민감정보 삭제 안내">
      {items.map(([m, on]) => `${MODULES.find((x) => x.id === m)?.label ?? m} ${on}`).join(', ')}에
      {' '}지급 계좌 같은 민감정보를 지워요. 급여대장·명세서 금액은 남아요.
      {' '}지우지 않으려면 그 전에 다시 구독하거나 운영자에게 문의해 주세요.
    </p>
  );
}

/** 화면 위 안내. 저장·추가 버튼이 없는 이유와 끝나는 날을 알린다. */
export function ReadOnlyBanner({ info }: { info: ReadOnlyInfo | null }) {
  if (!info) return null;
  const label = MODULES.find((m) => m.id === info.module)?.label ?? info.module;
  return (
    <p className="badge readonly-banner" role="status" aria-label="읽기 전용 안내">
      {label} 구독이 끝나 {info.until}까지 조회·내려받기만 할 수 있어요({readOnlyLabel(info.until)}).
      {' '}다시 구독하면 데이터 그대로 이어서 쓸 수 있어요.
    </p>
  );
}
