// UI 페이지 스크립트 API (Monaco 자동완성 전용, docs/specs/platform/P-20-ui-page.md §5와 함께 갱신)
// 격리된 프레임 안에서 실행 — 프레임의 DOM은 모두 쓸 수 있고 네트워크·쿠키·저장소·플랫폼 화면은 쓸 수 없다. 앱 타입 검사(tsconfig)에서는 제외된다.
// HTML의 <script>와 onclick 속성은 실행되지 않는다: addEventListener로 붙인다. <form>의 submit 이벤트도 일어나지 않으므로 버튼의 click을 쓴다.

interface PageUser {
  sys_id: string;
  user_name: string;
  name: string;
}

/** callInclude 실패: 서버가 거부했거나 호출 제한을 넘었다 */
interface PageCallError extends Error {
  /** HTTP 상태. 429 = 동시 4건·분당 60건 초과 */
  status: number;
  code: string;
}

interface PageApi {
  /** 주소의 쿼리 값: `/p/my_page?id=1` → `page.params.id === '1'` */
  readonly params: { readonly [name: string]: string | undefined };
  /** 현재 사용자. 공개 페이지는 항상 null */
  getUser(): PageUser | null;
  /** 화면 표시용 — 권한 판단은 서버가 한다. admin은 항상 true */
  hasRole(role: string): boolean;
  /** 페이지의 Messages 필드에 적은 키의 사용자 언어 문구. `{0}` 자리는 args로 바꾼다. 없는 키는 그대로 */
  getMessage(key: string, args?: unknown): string;
  /** client_callable Script Include 호출. apiName은 `{스코프}.{이름}` (예: `global.VulnStats`) (사용자 권한, execute ACL). 실패하면 PageCallError. 공개 페이지에서는 쓸 수 없다 */
  callInclude(apiName: string, method: string, params?: { [key: string]: unknown }): Promise<unknown>;
  /** `/app/`, `/p/`로 시작하는 내부 경로로 이동. 그 밖의 값은 무시된다 */
  navigate(path: string): void;
}

declare const page: PageApi;
