import { describe, expect, it } from 'vitest';
import { appPaths, isAppPath, isSysId, isTableName, resolveHomePage, toSafeLink } from './url';

describe('toSafeLink', () => {
  it('/app/ 내부 경로는 셸 안에서 이동한다', () => {
    expect(toSafeLink('/app/sys_user/list?query=active%3Dtrue')).toEqual({
      kind: 'internal',
      to: '/app/sys_user/list?query=active%3Dtrue',
    });
  });

  it('http/https는 외부 링크로 허용한다', () => {
    expect(toSafeLink('https://example.com/a')).toEqual({ kind: 'external', href: 'https://example.com/a' });
    expect(toSafeLink('http://example.com/')).toEqual({ kind: 'external', href: 'http://example.com/' });
  });

  it.each([
    'javascript:alert(1)',
    'JAVASCRIPT:alert(1)',
    'data:text/html,<script>alert(1)</script>',
    'vbscript:msgbox',
    '//evil.example.com',
    '/other/path',
    '/app\\..\\evil',
    '/app/ x',
    'relative/path',
    '',
    null,
  ])('허용하지 않는 URL은 null: %s', (url) => {
    expect(toSafeLink(url)).toBeNull();
  });
});

describe('resolveHomePage', () => {
  it('사용자 설정 → 시스템 속성 → 기본값 순서', () => {
    expect(resolveHomePage('/app/sys_user/list', '/app/sys_scope/list')).toBe('/app/sys_user/list');
    expect(resolveHomePage(null, '/app/sys_scope/list')).toBe('/app/sys_scope/list');
    expect(resolveHomePage(null, null)).toBe('/app/home');
    expect(resolveHomePage('/portal', null)).toBe('/portal');
  });

  it('Role이 없는 사용자는 설정과 상관없이 포털로 보낸다 (P-15 §B.3)', () => {
    expect(resolveHomePage('/app/sys_user/list', '/app/sys_scope/list', [])).toBe('/portal');
    expect(resolveHomePage('/app/sys_user/list', null, ['itil'])).toBe('/app/sys_user/list');
    expect(resolveHomePage(null, null, null)).toBe('/app/home');
  });

  it('내부 경로가 아닌 값은 무시한다', () => {
    expect(resolveHomePage('https://evil.example.com', '/app/sys_scope/list')).toBe('/app/sys_scope/list');
    expect(resolveHomePage('javascript:alert(1)', 'nope')).toBe('/app/home');
  });
});

describe('appPaths', () => {
  it('빈 파라미터는 생략하고 값은 인코딩한다', () => {
    expect(appPaths.list('sys_user')).toBe('/app/sys_user/list');
    expect(appPaths.list('sys_user', 'active=true^name=a b', 'admin')).toBe(
      '/app/sys_user/list?query=active%3Dtrue%5Ename%3Da+b&view=admin',
    );
    expect(appPaths.newRecord('sys_user')).toBe('/app/sys_user/new');
    expect(appPaths.record('sys_user', 'abc')).toBe('/app/sys_user/abc');
    expect(appPaths.search('a&b')).toBe('/app/search?q=a%26b');
  });

  it('isAppPath / isTableName / isSysId', () => {
    expect(isAppPath('/app/home')).toBe(true);
    expect(isAppPath('/apps/home')).toBe(false);
    expect(isAppPath('/portal')).toBe(true);
    expect(isAppPath('/portal/requests?state=open')).toBe(true);
    expect(isAppPath('/portalx')).toBe(false);
    expect(isAppPath('/portal//evil.example')).toBe(false);
    expect(isAppPath('/p/notice?id=1')).toBe(true);
    for (const bad of ['/p', '/page/x', '/p//evil.example.com', '//p/x', '/p/a b', '/p/a\\b', '/login', '/api/v1/ui/page/x']) {
      expect(isAppPath(bad), bad).toBe(false);
    }
    expect(isAppPath('/app//evil.example.com')).toBe(false);
    expect(isTableName('x_vuln_finding')).toBe(true);
    expect(isTableName('Bad-Name')).toBe(false);
    expect(isSysId('0190a6b2-1c3d-7e4f-8a9b-0c1d2e3f4a5b')).toBe(true);
    expect(isSysId('list')).toBe(false);
  });
});
