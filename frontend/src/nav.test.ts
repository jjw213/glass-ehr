import { describe, expect, it } from 'vitest';
import { MODULES, MODULE_OPTIONS, NAV, canScreen, moduleEnabled, navById, navFor, navGroupsFor, moduleOf, optionEnabled } from './nav';
import { PAGE_IDS } from './state/store';
import type { Role } from './api/types';

describe('canScreen (#249 화면 권한)', () => {
  it('서버 screens 의 화면별 동작으로 판단하고, screens 가 없으면(데모·이전 서버) 막지 않는다', () => {
    const screens = { holidays: ['VIEW', 'WRITE'], workPatterns: ['VIEW'] };
    expect(canScreen(screens, 'holidays', 'WRITE')).toBe(true);
    expect(canScreen(screens, 'holidays', 'DELETE')).toBe(false);
    expect(canScreen(screens, 'workPatterns', 'WRITE')).toBe(false);
    expect(canScreen(screens, 'agreements', 'VIEW')).toBe(false);
    expect(canScreen(undefined, 'agreements', 'DELETE')).toBe(true);
  });
});

const ROLES: Role[] = ['EMPLOYEE', 'HR', 'ADMIN'];

describe('모듈 하위 옵션 (#283)', () => {
  it('옵션 키는 부모 모듈.옵션 형식이고 부모 모듈은 MODULES 에 있다', () => {
    for (const o of MODULE_OPTIONS) {
      expect(o.key.startsWith(`${o.module}.`)).toBe(true);
      expect(MODULES.map((m) => m.id)).toContain(o.module);
    }
  });

  it('켜진 옵션만 보이고 부모 모듈이 꺼지면 숨긴다', () => {
    expect(optionEnabled('attendance.demo_option', ['attendance.demo_option'], ['home', 'attendance'])).toBe(true);
    expect(optionEnabled('attendance.demo_option', [], ['home', 'attendance'])).toBe(false);
    expect(optionEnabled('attendance.demo_option', ['attendance.demo_option'], ['home'])).toBe(false);
    // 데모·이전 서버(목록 없음)는 부모 모듈만 본다
    expect(optionEnabled('attendance.demo_option')).toBe(true);
  });
});

describe('NAV', () => {
  it('메뉴 id가 겹치지 않는다', () => {
    const ids = NAV.map((n) => n.id);
    expect(new Set(ids).size).toBe(ids.length);
  });

  it('navById로 각 메뉴를 찾을 수 있다', () => {
    for (const item of NAV) expect(navById(item.id)).toBe(item);
  });

  it('모든 화면이 메뉴에 있고, 모든 메뉴가 있는 대메뉴에 속한다', () => {
    expect(NAV.map((n) => n.id).sort()).toEqual([...PAGE_IDS].sort());
    const modules = new Set(MODULES.map((m) => m.id));
    for (const n of NAV) expect(modules.has(n.module)).toBe(true);
  });
});

describe('대메뉴 → 중메뉴', () => {
  it.each(['HR', 'ADMIN'] as const)('%s는 쓰기 권한 없이도 조회가 허용된 메뉴를 볼 수 있다', (role) => {
    const screens = { codes: ['VIEW'], workPatterns: ['VIEW'], attendanceCodes: ['WRITE'] };
    const groups = navGroupsFor(role, [], undefined, null, screens);
    expect(groups.flatMap((g) => g.items.map((n) => n.id)).sort()).toEqual(['codes', 'workPatterns']);
  });

  it('같은 모듈끼리 묶는다 (예: 육아휴직과 오늘 근무는 근태관리)', () => {
    expect(moduleOf('familyLeaves')).toBe('attendance');
    expect(moduleOf('attendance')).toBe('attendance');
    expect(moduleOf('appointments')).toBe('hr');
    expect(moduleOf('approvals')).toBe('approval');
  });

  it('중메뉴마다 역할 권한을 적용한다', () => {
    for (const role of ROLES) {
      const inGroups = navGroupsFor(role).flatMap((g) => g.items.map((n) => n.id));
      expect(inGroups.sort()).toEqual(navFor(role).map((n) => n.id).sort());
    }
    const hrAttendance = navGroupsFor('HR').find((g) => g.module.id === 'attendance')!;
    expect(hrAttendance.items.map((n) => n.id)).toContain('familyLeaves');
    const empAttendance = navGroupsFor('EMPLOYEE').find((g) => g.module.id === 'attendance')!;
    expect(empAttendance.items.map((n) => n.id)).not.toContain('familyLeaves');
  });

  it('볼 수 있는 중메뉴가 없는 대메뉴는 숨긴다', () => {
    expect(navGroupsFor('EMPLOYEE').map((g) => g.module.id)).not.toContain('system');
    const hrSystem = navGroupsFor('HR').find((g) => g.module.id === 'system')!;
    expect(hrSystem.items.map((n) => n.id)).toEqual(['codes', 'enterSettings']);
    const adminSystem = navGroupsFor('ADMIN').find((g) => g.module.id === 'system')!;
    expect(adminSystem.items.map((n) => n.id)).toEqual(['codes', 'enterSettings', 'privacyLogs']);
  });

  it('고객사가 끈 대메뉴는 숨기고, 목록이 없으면 모두 보인다(#154)', () => {
    const on = ['home', 'hr', 'payroll', 'approval', 'messages', 'system', 'settings'];
    const ids = navGroupsFor('HR', [], on).map((g) => g.module.id);
    expect(ids).not.toContain('attendance');
    expect(ids).toContain('hr');
    expect(navGroupsFor('HR').map((g) => g.module.id)).toContain('attendance');
    expect(moduleEnabled('attendance', on)).toBe(false);
    expect(moduleEnabled('attendance', undefined)).toBe(true);
  });

  it('급여를 구독하지 않은 고객사는 급여 대메뉴(급여명세서 포함)가 안 보인다(#421)', () => {
    const off = ['home', 'hr', 'attendance', 'approval', 'messages', 'system', 'settings'];
    const groups = navGroupsFor('ADMIN', ['PAYROLL_CLOSE'], off);
    expect(groups.map((g) => g.module.id)).not.toContain('payroll');
    expect(groups.flatMap((g) => g.items.map((n) => n.id))).not.toContain('payroll');
    expect(navGroupsFor('ADMIN', ['PAYROLL_CLOSE']).map((g) => g.module.id)).toContain('payroll');
  });

  it('대메뉴 순서는 MODULES 순서를 따른다', () => {
    const order = MODULES.map((m) => m.id);
    const ids = navGroupsFor('ADMIN').map((g) => g.module.id);
    expect(ids).toEqual(order.filter((id) => ids.includes(id)));
  });
});
