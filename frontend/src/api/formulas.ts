/**
 * 계산식 편집기 API (#215). 백엔드: FormulaController (설계 docs/common-parts-design.md 2.2·2.4).
 * 식 계산은 서버의 파서·평가기만 한다(화면에서 식을 실행하지 않는다 — 설계 2.5).
 * 오류는 ApiError(400, "메시지 (n줄 m칸)", code).
 */
import { call } from './http';

export type FormulaUnit = 'WON' | 'MINUTE' | 'DAY' | 'MONTH' | 'YEAR' | 'ITEM';
export interface FormulaVariableInfo { name: string; unit: FormulaUnit; unitLabel: string }
export interface FormulaVariables { variables: FormulaVariableInfo[]; dynamicPrefixes: string[] }
export interface FormulaStep { expression: string; value: string }
/** 값은 자릿수를 잃지 않게 문자열(예: "15000", "1.5"). */
export interface FormulaEvaluation { value: string; variables: Record<string, string>; steps: FormulaStep[] }
export interface FormulaTestRequest { formula: string; unit: FormulaUnit; sample?: Record<string, string> }
/** variables: 식이 쓰는 변수(나온 순서). result: sample 을 안 보내면 null(검증만). */
export interface FormulaTestResult { variables: FormulaVariableInfo[]; result: FormulaEvaluation | null }

export interface FormulaApi {
  variables(): Promise<FormulaVariables>;
  test(req: FormulaTestRequest): Promise<FormulaTestResult>;
}

export const httpFormulaApi: FormulaApi = {
  variables: () => call('GET', '/formulas/variables'),
  test: (req) => call('POST', '/formulas/test', req),
};
