import { describe, expect, it } from 'vitest';
import type { NavApplication, NavModule } from '../../api/navigation';
import { filterApplications, findModuleByUrl, searchModules, splitMatches, visibleApplications } from './navigatorModel';

const mod = (sys_id: string, title: string, fields: Partial<NavModule> = {}): NavModule => ({
  sys_id,
  title,
  link_type: 'LIST',
  table: null,
  filter: '',
  view: '',
  url: `/app/t_${sys_id}/list`,
  target: 'self',
  hint: null,
  ...fields,
});
const app = (sys_id: string, title: string, modules: NavModule[]): NavApplication => ({ sys_id, title, hint: null, modules });

const apps = [
  app('a1', 'Alpha Admin', [mod('m1', 'Users'), mod('m2', 'Groups')]),
  app('a2', 'Beta', [mod('s1', 'User section', { link_type: 'SEPARATOR', url: null }), mod('m3', 'User roles')]),
];

describe('visibleApplications', () => {
  it('안전하지 않은 링크와 이동 가능한 모듈이 없는 애플리케이션을 제외한다', () => {
    const result = visibleApplications([
      ...apps,
      app('a3', 'Danger', [mod('x1', 'Bad', { link_type: 'URL', url: 'javascript:alert(1)' })]),
      app('a4', 'Only separator', [mod('x2', 'Sep', { link_type: 'SEPARATOR', url: null })]),
    ]);
    expect(result.map((a) => a.sys_id)).toEqual(['a1', 'a2']);
  });
});

describe('filterApplications', () => {
  it('빈 필터는 그대로 반환한다', () => {
    expect(filterApplications(apps, '  ')).toBe(apps);
  });

  it('모듈 제목이 일치하는 모듈만 남기고 구분선은 숨긴다 (대소문자 무시)', () => {
    const result = filterApplications(apps, 'user');
    expect(result.map((a) => [a.sys_id, a.modules.map((m) => m.sys_id)])).toEqual([
      ['a1', ['m1']],
      ['a2', ['m3']],
    ]);
  });

  it('애플리케이션 제목이 일치하면 하위 모듈 전체를 남긴다', () => {
    const result = filterApplications(apps, 'admin');
    expect(result).toHaveLength(1);
    expect(result[0]?.modules.map((m) => m.sys_id)).toEqual(['m1', 'm2']);
  });

  it('일치가 없으면 빈 배열', () => {
    expect(filterApplications(apps, 'zzz')).toEqual([]);
  });
});

describe('searchModules / findModuleByUrl', () => {
  it('모듈을 애플리케이션과 함께 찾고 개수를 제한한다', () => {
    expect(searchModules(apps, 'user').map((m) => [m.application.sys_id, m.module.sys_id])).toEqual([
      ['a1', 'm1'],
      ['a2', 'm3'],
    ]);
    expect(searchModules(apps, 'user', 1)).toHaveLength(1);
    expect(searchModules(apps, '')).toEqual([]);
  });

  it('URL로 모듈을 찾는다', () => {
    expect(findModuleByUrl(apps, '/app/t_m2/list')?.title).toBe('Groups');
    expect(findModuleByUrl(undefined, '/app/t_m2/list')).toBeUndefined();
  });
});

describe('splitMatches', () => {
  it('일치 조각을 표시한다', () => {
    expect(splitMatches('User roles user', 'user')).toEqual([
      { text: 'User', match: true },
      { text: ' roles ', match: false },
      { text: 'user', match: true },
    ]);
    expect(splitMatches('Groups', '')).toEqual([{ text: 'Groups', match: false }]);
  });
});
