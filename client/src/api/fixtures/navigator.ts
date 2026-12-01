import { appPaths, DEFAULT_HOME } from '../../shared/url';
import type { CurrentUser, HomePageSetting, NavApplication, NavModule, NavigatorTree } from '../navigation';

// M1.5 개발용 메뉴. 코어 테이블만 사용 (앱 x_* 메뉴는 앱 패키지가 추가한다).
// sys_id는 고정 UUID 형식의 가짜 값.
let seq = 0;
const nextId = () => `00000000-0000-7000-8000-${String(++seq).padStart(12, '0')}`;

function module(title: string, fields: Partial<NavModule> & Pick<NavModule, 'link_type'>): NavModule {
  return { sys_id: nextId(), title, table: null, filter: '', view: '', url: null, target: 'self', hint: null, ...fields };
}
const list = (title: string, table: string, filter = '') =>
  module(title, { link_type: 'LIST', table, filter, url: appPaths.list(table, filter) });
const newRecord = (title: string, table: string) =>
  module(title, { link_type: 'NEW', table, url: appPaths.newRecord(table) });
const separator = (title: string) => module(title, { link_type: 'SEPARATOR' });
const application = (title: string, modules: NavModule[]): NavApplication => ({
  sys_id: nextId(),
  title,
  hint: null,
  modules,
});

export const navigatorFixture: NavigatorTree = {
  applications: [
    application('홈', [module('홈', { link_type: 'HOMEPAGE', url: DEFAULT_HOME })]),
    application('시스템 정의', [
      list('테이블', 'sys_db_object'),
      list('딕셔너리', 'sys_dictionary'),
      list('선택 목록', 'sys_choice'),
      list('필드 타입', 'sys_glide_object'),
      list('번호 규칙', 'sys_number'),
      list('애플리케이션 스코프', 'sys_scope'),
    ]),
    application('시스템 보안', [
      separator('사용자 관리'),
      list('사용자', 'sys_user'),
      list('잠긴 사용자', 'sys_user', 'locked_out=true'),
      list('그룹', 'sys_user_group'),
      list('역할', 'sys_user_role'),
      separator('접근 제어'),
      list('접근 제어(ACL)', 'sys_security_acl'),
    ]),
    application('시스템 속성', [list('모든 속성', 'sys_properties'), newRecord('새 속성', 'sys_properties')]),
    application('시스템 업데이트 세트', [
      list('로컬 업데이트 세트', 'sys_update_set'),
      list('가져온 업데이트 세트', 'sys_remote_update_set'),
      list('패키지 적용 이력', 'sys_package_history'),
    ]),
  ],
};

export const currentUserFixture: CurrentUser = { user_name: 'admin', name: '시스템 관리자' };

export const homePageFixture: HomePageSetting = { user_preference: null, system_property: DEFAULT_HOME };
