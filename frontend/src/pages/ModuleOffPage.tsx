import { LuInfo } from 'react-icons/lu';
import { Card, PageHead } from '../components/ui';
import { MODULES, type ModuleId } from '../nav';

/**
 * 고객사가 구독하지 않은 모듈(대메뉴)의 화면에 주소로 들어왔을 때의 안내(#154, docs/saas-design.md 2.4).
 * 메뉴에서는 숨기고, 서버도 그 모듈 API 를 403 으로 막는다.
 */
export function ModuleOffPage({ module }: { module: ModuleId }) {
  const label = MODULES.find((m) => m.id === module)?.label ?? module;
  return (
    <>
      <PageHead title={label} sub="구독하지 않은 기능이에요" />
      <Card i={1} className="note-card">
        <LuInfo />
        <p className="sm">우리 회사는 {label} 기능을 구독하지 않았어요. 필요하면 회사 관리자에게 문의해 주세요.</p>
      </Card>
    </>
  );
}
