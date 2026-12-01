import { fetchMe } from './auth';
import { navigatorFixture, homePageFixture } from './fixtures/navigator';

/** `GET /api/v1/ui/navigator`의 `result` 형식 (P-09 §4, snake_case). 서버가 Role 필터링·order 정렬을 마친 트리. */
export type ModuleLinkType = 'LIST' | 'NEW' | 'HOMEPAGE' | 'URL' | 'SEPARATOR';

export interface NavModule {
  sys_id: string;
  title: string;
  link_type: ModuleLinkType;
  table: string | null;
  filter: string;
  view: string;
  /** 서버가 link_type 규칙으로 계산한 경로. SEPARATOR는 null. 클라이언트에서 toSafeLink로 재검증. */
  url: string | null;
  target: 'self' | 'blank';
  hint: string | null;
}

export interface NavApplication {
  sys_id: string;
  title: string;
  hint: string | null;
  modules: NavModule[];
}

export interface NavigatorTree {
  applications: NavApplication[];
}

export interface CurrentUser {
  user_name: string;
  name: string;
  roles: string[];
  /** 가장 중이면 실제 사용자 user_name */
  impersonator: string | null;
}

export interface HomePageSetting {
  /** sys_user_preference `vulnops.ui.home_page` */
  user_preference: string | null;
  /** sys_properties `vulnops.ui.home_page` */
  system_property: string | null;
}

// 메뉴·홈 설정은 M5까지 fixture (P-09). 현재 사용자는 M2부터 `/api/v1/auth/me` (P-04 §6).

export async function fetchNavigator(): Promise<NavigatorTree> {
  return structuredClone(navigatorFixture);
}

export async function fetchCurrentUser(): Promise<CurrentUser> {
  const { user, roles, impersonator } = await fetchMe();
  return {
    user_name: user.user_name,
    name: user.name ?? user.user_name,
    roles,
    impersonator: impersonator?.user_name ?? null,
  };
}

export async function fetchHomePage(): Promise<HomePageSetting> {
  return structuredClone(homePageFixture);
}
